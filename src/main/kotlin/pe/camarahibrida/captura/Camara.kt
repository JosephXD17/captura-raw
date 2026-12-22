package pe.camarahibrida.captura

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.StatFs
import android.util.Size
import android.view.Surface
import android.view.SurfaceHolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Estado { CERRADA, ABRIENDO, VISTA_PREVIA, PREPARANDO, DISPARANDO, GUARDANDO }

private const val MAXIMO_FOTOS = 12
private const val ESPERA_ESTABLE_MS = 3_000L
private const val ESPERA_FOTOS_MS = 10_000L
private const val ESPACIO_MINIMO = 500L * 1024 * 1024

/**
 * Cámara, vista previa y ráfaga. Todo el estado vive en un hilo propio;
 * las funciones públicas solo encolan trabajo en él. [ui] se llama desde ese hilo.
 */
class Camara(context: Context, private val ui: Pantalla) {
    interface Pantalla {
        /** Tamaño que debe tener la superficie y giro del sensor. */
        fun vistaElegida(tamano: Size, giroSensor: Int)
        fun estado(estado: Estado)
        fun mensaje(texto: String)
        /** Fallo que deja la cámara sin abrir; no lo borran los demás mensajes. Null lo quita. */
        fun errorCamara(texto: String?)
    }

    private val contexto = context.applicationContext
    private val manager = contexto.getSystemService(CameraManager::class.java)
    private val almacen = Almacen(contexto)
    private val hilo = HandlerThread("camara").apply { start() }
    private val handler = Handler(hilo.looper)

    private class Elegida(
        val id: String,
        val c: CameraCharacteristics,
        val tamanoRaw: Size,
        val tamanoVista: Size,
        val motivo: String,
        val focal: Float?,
        val duracionMinimaRawNs: Long,
        val rangoIso: IntRange,
        val rangoTiempoNs: LongRange,
        val balanceManual: Boolean,
        val amplificacionFijable: Boolean,
        val modoAf: Int,
        val giro: Int,
    )

    private var elegida: Elegida? = null
    private var activa = false
    private var superficie: Surface? = null
    private var dispositivo: CameraDevice? = null
    private var sesion: CameraCaptureSession? = null
    private var lector: LectorRaw? = null
    private var generacion = 0
    private var estado = Estado.CERRADA
    private var ultimo: TotalCaptureResult? = null
    private var preparacion: Preparacion? = null
    private var rafaga: Rafaga? = null
    private var avisadoEspacio = false
    private var exportando = false

    /** Sin permiso, Android oculta datos de la cámara (calibración de color, distancia de enfoque). */
    private var leidaConPermiso = false

    fun iniciar() {
        handler.post {
            try {
                leidaConPermiso = hayPermiso()
                elegida = null
                val e = elegir()
                if (e == null) {
                    ui.errorCamara("Este móvil no tiene una cámara trasera con RAW y control manual.")
                } else {
                    elegida = e
                    ui.vistaElegida(e.tamanoVista, e.giro)
                }
            } catch (e: Exception) {
                ui.errorCamara("No se pudo leer la cámara: ${e.message}")
            }
            ui.estado(estado)
        }
    }

    fun activar() {
        handler.post {
            activa = true
            abrirSiSePuede()
        }
    }

    fun pausar() {
        handler.post {
            activa = false
            cerrar("se salió de la app")
        }
    }

    fun superficie(nueva: Surface?) {
        handler.post {
            if (nueva == null) {
                superficie = null
                cerrar("se perdió la vista previa")
            } else if (superficie != nueva) {
                superficie = nueva
                abrirSiSePuede()
            }
        }
    }

    fun destruir() {
        handler.post {
            cerrar("se cerró la app")
            hilo.quitSafely()
        }
    }

    // ---- Apertura y cierre ----

    private fun elegir(): Elegida? {
        val candidatas = manager.cameraIdList.mapNotNull { id ->
            runCatching {
                val c = manager.getCameraCharacteristics(id)
                val capacidades = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)!!
                val tamano = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                CamaraCandidata(
                    id = id,
                    trasera = c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK,
                    raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capacidades &&
                        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capacidades,
                    focales = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
                    areaSensorMm2 = tamano?.let { (it.width * it.height).toDouble() } ?: 0.0,
                )
            }.getOrNull()
        }
        val camara = elegirCamara(candidatas) ?: return null
        val c = manager.getCameraCharacteristics(camara.id)
        val mapa = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null

        // DngCreator exige que la imagen mida como la matriz de píxeles o el área activa sin corregir.
        val matriz = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val area = c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        val raws = mapa.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
        val tamanoRaw = raws.firstOrNull { it == matriz }
            ?: raws.firstOrNull { it.width == area?.width() && it.height == area.height() }
            ?: raws.maxByOrNull { it.width.toLong() * it.height }
            ?: return null
        val vistas = mapa.getOutputSizes(SurfaceHolder::class.java)?.map { it.width to it.height }.orEmpty()
        val vista = elegirVista(vistas) ?: return null

        val rangoIso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return null
        val rangoTiempo = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return null
        val modoAf = elegirEnfoque(
            c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
            c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty(),
        )
        val capacidades = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val modosAwb = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
        return Elegida(
            id = camara.id,
            c = c,
            tamanoRaw = tamanoRaw,
            tamanoVista = Size(vista.first, vista.second),
            motivo = if (camara.esPrincipal) "focal de 5,59 mm" else "trasera con RAW de mayor sensor",
            focal = camara.focales.firstOrNull(),
            duracionMinimaRawNs = mapa.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, tamanoRaw),
            rangoIso = rangoIso.lower..rangoIso.upper,
            rangoTiempoNs = rangoTiempo.lower..rangoTiempo.upper,
            balanceManual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capacidades &&
                CameraMetadata.CONTROL_AWB_MODE_OFF in modosAwb,
            amplificacionFijable =
                c.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)?.contains(100) == true,
            modoAf = modoAf,
            giro = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
        )
    }

    private fun hayPermiso() =
        contexto.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun abrirSiSePuede() {
        if (!activa || superficie == null || estado != Estado.CERRADA || !hayPermiso()) return
        if (!leidaConPermiso) {
            // La primera lectura fue antes de dar el permiso y está incompleta. `iniciar` vuelve a
            // elegir, y al terminar se llama de nuevo aquí.
            iniciar()
            handler.post { abrirSiSePuede() }
            return
        }
        val e = elegida ?: return
        val esta = ++generacion
        cambiar(Estado.ABRIENDO)
        try {
            manager.openCamera(e.id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (esta != generacion) {
                        camera.close()
                        return
                    }
                    dispositivo = camera
                    crearSesion(camera, e, esta)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (esta != generacion) return
                    cerrar("otra app tomó la cámara")
                    ui.errorCamara("Se perdió la cámara. Sal de la app y vuelve a entrar.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (esta != generacion) return
                    cerrar("error $error de la cámara")
                    ui.errorCamara("Error $error de la cámara. Sal de la app y vuelve a entrar.")
                }
            }, handler)
        } catch (ex: Exception) {
            cerrar("no se pudo abrir")
            ui.errorCamara("No se pudo abrir la cámara: ${ex.message}")
        }
    }

    private fun crearSesion(camera: CameraDevice, e: Elegida, esta: Int) {
        val vista = superficie ?: return
        try {
            val nuevo = LectorRaw(e.tamanoRaw, MAXIMO_FOTOS + 2)
            lector = nuevo
            nuevo.lector.setOnImageAvailableListener({ recibirImagenes() }, handler)
            val salidas = listOf(OutputConfiguration(vista), OutputConfiguration(nuevo.lector.surface))
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    salidas,
                    { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (esta != generacion) return
                            sesion = session
                            try {
                                repetirVista()
                                cambiar(if (HiloArchivos.pendientes > 0) Estado.GUARDANDO else Estado.VISTA_PREVIA)
                                if (estado == Estado.GUARDANDO) esperarGuardado()
                            } catch (ex: Exception) {
                                cerrar("falló la vista previa")
                                ui.errorCamara("No se pudo mostrar la vista previa: ${ex.message}")
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            if (esta != generacion) return
                            cerrar("falló la sesión")
                            ui.errorCamara("La cámara no acepta vista previa y RAW a la vez.")
                        }
                    },
                ),
            )
        } catch (ex: Exception) {
            cerrar("falló la sesión")
            ui.errorCamara("No se pudo preparar la cámara: ${ex.message}")
        }
    }

    /** Libera la cámara. Lo que hubiera de una ráfaga se guarda como incompleto. */
    private fun cerrar(motivo: String) {
        generacion++
        if (preparacion != null) {
            cancelarPreparacion()
            ui.mensaje("Ráfaga cancelada antes de disparar: $motivo.")
        }
        terminarRafaga("Ráfaga interrumpida: $motivo")
        lector?.let {
            it.lector.setOnImageAvailableListener(null, null)
        }
        runCatching { sesion?.close() }
        runCatching { dispositivo?.close() }
        sesion = null
        dispositivo = null
        lector?.soltar()
        lector = null
        ultimo = null
        cambiar(Estado.CERRADA)
    }

    private fun cambiar(nuevo: Estado) {
        estado = nuevo
        ui.estado(nuevo)
        if (nuevo == Estado.VISTA_PREVIA) ui.errorCamara(null)
    }

    /** Si al volver a la app aún se está guardando, se espera antes de permitir otra ráfaga. */
    private fun esperarGuardado() {
        HiloArchivos.ejecutor.execute {
            handler.post {
                if (estado == Estado.GUARDANDO) {
                    if (HiloArchivos.pendientes > 0) esperarGuardado() else cambiar(Estado.VISTA_PREVIA)
                }
            }
        }
    }

    // ---- Vista previa ----

    private fun peticionVista(e: Elegida): CaptureRequest.Builder {
        val b = dispositivo!!.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        b.addTarget(superficie!!)
        b.set(CaptureRequest.CONTROL_AF_MODE, e.modoAf)
        return b
    }

    private val alVerVista = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            if (s != sesion) return
            ultimo = result
            val p = preparacion ?: return
            if (p.disparado && result.frameNumber >= p.desdeFotograma &&
                aeEstable(result.get(CaptureResult.CONTROL_AE_STATE)) &&
                awbEstable(result.get(CaptureResult.CONTROL_AWB_STATE)) &&
                (!p.conEnfoque || afTerminado(result.get(CaptureResult.CONTROL_AF_STATE)))
            ) {
                disparar(p)
            }
        }
    }

    private fun repetirVista() {
        val e = elegida ?: return
        sesion?.setRepeatingRequest(peticionVista(e).build(), alVerVista, handler)
    }

    // ---- Preparación ----

    private class Preparacion(val fotos: Int, val ev: Int, val conEnfoque: Boolean) {
        var disparado = false
        var desdeFotograma = Long.MAX_VALUE
        val avisos = ArrayList<String>()
    }

    /** Marca para quitar de la cola lo pendiente de una preparación cancelada. */
    private val marcaPreparacion = Any()

    private fun encolar(retrasoMs: Long, trabajo: () -> Unit) {
        handler.postDelayed(trabajo, marcaPreparacion, retrasoMs)
    }

    fun pedirRafaga(fotos: Int, ev: Int, temporizador: Boolean) {
        handler.post {
            // Una segunda pulsación llega con otro estado y no hace nada.
            val e = elegida
            if (estado != Estado.VISTA_PREVIA || e == null) {
                ui.estado(estado)
                return@post
            }
            val libres = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
            if (libres < ESPACIO_MINIMO && !avisadoEspacio) {
                avisadoEspacio = true
                ui.mensaje("Queda poco espacio (${libres / (1024 * 1024)} MB). Pulsa Ráfaga otra vez para disparar igual.")
                ui.estado(estado)
                return@post
            }
            avisadoEspacio = false
            val p = Preparacion(fotos.coerceIn(1, MAXIMO_FOTOS), ev, e.modoAf != CameraMetadata.CONTROL_AF_MODE_OFF)
            if (libres < ESPACIO_MINIMO) p.avisos.add("Poco espacio libre: ${libres / (1024 * 1024)} MB")
            preparacion = p
            cambiar(Estado.PREPARANDO)
            if (temporizador) contar(p, 3) else bloquear(p)
        }
    }

    private fun contar(p: Preparacion, segundos: Int) {
        if (preparacion !== p) return
        if (segundos == 0) {
            bloquear(p)
        } else {
            ui.mensaje("Disparo en $segundos…")
            encolar(1_000) { contar(p, segundos - 1) }
        }
    }

    private fun bloquear(p: Preparacion) {
        val e = elegida ?: return
        ui.mensaje("Midiendo…")
        try {
            p.disparado = true
            if (p.conEnfoque) {
                val b = peticionVista(e)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                sesion!!.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                        p.desdeFotograma = result.frameNumber + 1
                    }
                }, handler)
            } else {
                p.desdeFotograma = 0
            }
            encolar(ESPERA_ESTABLE_MS) {
                if (preparacion === p) {
                    p.avisos.add("La exposición, el balance o el enfoque no se estabilizaron en 3 s")
                    disparar(p)
                }
            }
        } catch (ex: Exception) {
            abortar("No se pudo bloquear el enfoque: ${ex.message}")
        }
    }

    private fun cancelarPreparacion() {
        preparacion = null
        handler.removeCallbacksAndMessages(marcaPreparacion)
    }

    private fun abortar(texto: String) {
        cancelarPreparacion()
        ui.mensaje(texto)
        soltarEnfoque()
        if (sesion != null) cambiar(Estado.VISTA_PREVIA)
    }

    private fun soltarEnfoque() {
        val e = elegida ?: return
        if (e.modoAf == CameraMetadata.CONTROL_AF_MODE_OFF) return
        runCatching {
            val b = peticionVista(e)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            sesion?.capture(b.build(), null, handler)
        }
    }

    // ---- Ráfaga ----

    private class Rafaga(
        val fotos: Int,
        val lector: LectorRaw,
        val carpeta: String,
        val exposicion: Exposicion,
        val cabecera: Map<String, Any?>,
        val avisos: MutableList<String>,
    ) {
        val emparejador = Emparejador<Image, TotalCaptureResult>(fotos)
        val perdidas = HashSet<Int>()

        fun terminada() = emparejador.pares().size + perdidas.size >= fotos
    }

    private fun disparar(p: Preparacion) {
        cancelarPreparacion()
        val e = elegida ?: return
        val r = ultimo
        val isoMedido = r?.get(CaptureResult.SENSOR_SENSITIVITY)
        val tiempoMedido = r?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        if (r == null || isoMedido == null || tiempoMedido == null) {
            abortar("La cámara no dio la medida de exposición. No se disparó.")
            return
        }
        try {
            // El RAW no recibe la amplificación posterior: hay que pasársela al ISO.
            val isoConAmplificacion =
                isoEfectivo(isoMedido, r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST))
            val exposicion =
                calcularExposicion(isoConAmplificacion, tiempoMedido, p.ev, e.rangoIso, e.rangoTiempoNs)
            val gananciasLeidas = r.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val matriz = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
            val duracion = maxOf(e.duracionMinimaRawNs, exposicion.tiempoNs)
            val destino = lector!!

            val b = dispositivo!!.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(destino.lector.surface)
            // CONTROL_MODE sigue en AUTO: en OFF se perdería el enfoque bloqueado.
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_MODE, e.modoAf)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, exposicion.iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposicion.tiempoNs)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, duracion)
            if (e.amplificacionFijable) b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            val balanceManual = e.balanceManual && gananciasLeidas != null && matriz != null
            if (balanceManual) {
                b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                b.set(CaptureRequest.COLOR_CORRECTION_GAINS, gananciasLeidas)
                b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, matriz)
            } else {
                b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                val causa = if (e.balanceManual) "no dio las ganancias del balance" else "no admite balance manual"
                p.avisos.add("La cámara $causa; solo se bloqueó el automático")
            }
            b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
            b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
            b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            // Cada petición es igual; la etiqueta solo sirve para contar las perdidas.
            val peticiones = List(p.fotos) { b.setTag(it); b.build() }

            if (exposicion.falta > 0) {
                p.avisos.add("Falta luz: quedará ${"%.1f".format(Locale.forLanguageTag("es"), exposicion.falta)} pasos oscura")
            }
            val fecha = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date())
            val nueva = Rafaga(
                p.fotos, destino, "$CARPETA/$fecha", exposicion,
                cabecera(e, p.ev, exposicion, r, fecha, duracion, balanceManual), p.avisos,
            )
            rafaga = nueva
            destino.retener()
            cambiar(Estado.DISPARANDO)
            ui.mensaje("Disparando, no muevas el móvil…")
            sesion!!.captureBurst(peticiones, alCapturar(nueva), handler)
            handler.postDelayed({
                if (rafaga === nueva) terminarRafaga("No llegaron todas las fotos en 10 s")
            }, ESPERA_FOTOS_MS)
        } catch (ex: Exception) {
            if (rafaga != null) {
                terminarRafaga("No se pudo disparar: ${ex.message}")
            } else {
                abortar("No se pudo disparar: ${ex.message}")
            }
        }
    }

    private fun cabecera(
        e: Elegida,
        ev: Int,
        exposicion: Exposicion,
        r: TotalCaptureResult,
        fecha: String,
        duracionNs: Long,
        balanceManual: Boolean,
    ): Map<String, Any?> = linkedMapOf(
        "fecha" to fecha,
        "app" to contexto.packageManager.getPackageInfo(contexto.packageName, 0).versionName,
        "sistema" to infoSistema(),
        "camara" to linkedMapOf(
            "id" to e.id,
            "motivo" to e.motivo,
            "focal_mm" to e.focal,
            "ancho" to e.tamanoRaw.width,
            "alto" to e.tamanoRaw.height,
            "orientacion_sensor" to e.giro,
            "nivel_blanco" to e.c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
            "patron_color" to e.c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT),
            "origen_marcas_tiempo" to e.c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),
            "latencia_maxima_sincronizacion" to e.c.get(CameraCharacteristics.SYNC_MAX_LATENCY),
        ),
        "medida" to linkedMapOf(
            "iso" to r.get(CaptureResult.SENSOR_SENSITIVITY),
            "tiempo_ns" to r.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            "amplificacion_posterior" to r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST),
            "iso_efectivo" to r.get(CaptureResult.SENSOR_SENSITIVITY)?.let {
                isoEfectivo(it, r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST))
            },
            "estado_exposicion" to r.get(CaptureResult.CONTROL_AE_STATE),
            "estado_balance" to r.get(CaptureResult.CONTROL_AWB_STATE),
            "estado_enfoque" to r.get(CaptureResult.CONTROL_AF_STATE),
        ),
        "pedida" to linkedMapOf(
            "iso" to exposicion.iso,
            "tiempo_ns" to exposicion.tiempoNs,
            "duracion_fotograma_ns" to duracionNs,
            "compensacion_ev" to ev,
            "pasos_que_faltan" to exposicion.falta,
            "balance_manual" to balanceManual,
            "ganancias" to ganancias(r),
            "matriz_color" to plano(r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)),
        ),
    )

    private fun alCapturar(r: Rafaga) = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (rafaga !== r) return
            val marca = result.get(CaptureResult.SENSOR_TIMESTAMP)
            if (marca == null) r.perdidas.add(request.tag as Int) else r.emparejador.metadatos(marca, result)
            comprobar()
        }

        override fun onCaptureFailed(s: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
            perdida(request)
        }

        override fun onCaptureBufferLost(s: CameraCaptureSession, request: CaptureRequest, target: Surface, frameNumber: Long) {
            perdida(request)
        }

        override fun onCaptureSequenceAborted(s: CameraCaptureSession, sequenceId: Int) {
            if (rafaga === r) terminarRafaga("La cámara abortó la ráfaga")
        }

        private fun perdida(request: CaptureRequest) {
            if (rafaga !== r) return
            r.perdidas.add(request.tag as Int)
            comprobar()
        }
    }

    private fun recibirImagenes() {
        val actual = lector ?: return
        while (true) {
            val imagen = try {
                actual.lector.acquireNextImage() ?: break
            } catch (ex: IllegalStateException) {
                rafaga?.avisos?.add("El lector se quedó sin sitio para imágenes")
                break
            }
            val r = rafaga
            // Una imagen que llega sin ráfaga en curso (tarde) se descarta.
            if (r == null) imagen.close() else r.emparejador.imagen(imagen.timestamp, imagen)
        }
        comprobar()
    }

    private fun comprobar() {
        if (rafaga?.terminada() == true) terminarRafaga(null)
    }

    /** Cierra la captura y pasa al hilo de archivos lo que haya llegado. */
    private fun terminarRafaga(aviso: String?) {
        val r = rafaga ?: return
        val e = elegida ?: return
        rafaga = null
        aviso?.let { r.avisos.add(it) }
        r.emparejador.sobrantes().let { sobrantes ->
            if (sobrantes.isNotEmpty()) r.avisos.add("${sobrantes.size} imágenes llegaron sin sus metadatos")
            sobrantes.forEach { it.close() }
        }
        val pares = r.emparejador.pares()
        val sinPareja = linkedMapOf(
            "marcas_imagenes_sin_metadatos" to r.emparejador.marcasSinMetadatos(),
            "marcas_metadatos_sin_imagen" to r.emparejador.marcasSinImagen(),
        )
        if (r.perdidas.isNotEmpty()) r.avisos.add("La cámara perdió ${r.perdidas.size} fotos")
        soltarEnfoque()

        val datos = DatosRafaga(
            r.carpeta, r.fotos, pares, r.perdidas.size, e.c, e.giro, r.exposicion,
            r.cabecera + ("sin_pareja" to sinPareja), r.avisos,
        )
        cambiar(Estado.GUARDANDO)
        ui.mensaje("Guardando…")
        var texto = "No se pudo guardar la ráfaga"
        HiloArchivos.lanzar(
            trabajo = {
                try {
                    val resultado = guardarRafaga(almacen, datos)
                    texto = (listOf(resultado.texto) + resultado.avisos).joinToString("\n")
                } catch (ex: Throwable) {
                    texto = "No se pudo guardar la ráfaga: ${ex.message}"
                } finally {
                    r.lector.soltar()
                }
            },
            alTerminar = {
                handler.post {
                    ui.mensaje(texto)
                    if (estado == Estado.GUARDANDO && HiloArchivos.pendientes == 0) cambiar(Estado.VISTA_PREVIA)
                }
            },
        )
    }

    // ---- Capacidades ----

    fun exportarCapacidades() {
        handler.post {
            // También con la cámara cerrada: es cuando más falta hace saber qué declara.
            if (exportando || (estado != Estado.VISTA_PREVIA && estado != Estado.CERRADA)) {
                ui.estado(estado)
                return@post
            }
            exportando = true
            if (estado == Estado.VISTA_PREVIA) cambiar(Estado.GUARDANDO)
            val permiso = contexto.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            ui.mensaje("Leyendo capacidades…")
            var texto = "No se pudieron exportar las capacidades"
            HiloArchivos.lanzar(
                trabajo = {
                    try {
                        val datos = leerCapacidades(manager) + ("permiso_camara" to permiso)
                        val json = aJson(datos).toByteArray()
                        val existente = almacen.buscar(CARPETA, "capacidades.json")
                        almacen.escribir(CARPETA, "capacidades.json", "application/json", existente) { it.write(json) }
                        texto = "Guardado en $CARPETA/capacidades.json"
                        if (!permiso) texto += "\nSin permiso de cámara pueden faltar algunos datos."
                    } catch (ex: Throwable) {
                        texto = "No se pudieron exportar las capacidades: ${ex.message}"
                    }
                },
                alTerminar = {
                    handler.post {
                        exportando = false
                        ui.mensaje(texto)
                        if (estado == Estado.GUARDANDO && HiloArchivos.pendientes == 0) {
                            cambiar(Estado.VISTA_PREVIA)
                        } else {
                            // La pulsación desactivó el botón: se vuelve a poner según el estado.
                            ui.estado(estado)
                        }
                    }
                },
            )
        }
    }
}
