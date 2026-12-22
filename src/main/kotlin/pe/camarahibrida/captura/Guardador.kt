package pe.camarahibrida.captura

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.net.Uri
import java.util.concurrent.Executors

/** Un solo hilo para escribir archivos. Vive con el proceso: sigue aunque se salga de la pantalla. */
object HiloArchivos {
    val ejecutor = Executors.newSingleThreadExecutor()

    /** Trabajos de guardado sin terminar. */
    @Volatile
    var pendientes = 0
        private set

    fun lanzar(trabajo: () -> Unit, alTerminar: () -> Unit) {
        synchronized(this) { pendientes++ }
        ejecutor.execute {
            try {
                trabajo()
            } finally {
                synchronized(this) { pendientes-- }
                alTerminar()
            }
        }
    }
}

/** Lo que se sabe de una ráfaga cuando termina la captura. */
class DatosRafaga(
    val carpeta: String,
    val pedidas: Int,
    val pares: List<Par<Image, TotalCaptureResult>>,
    val perdidas: Int,
    val caracteristicas: CameraCharacteristics,
    val giroSensor: Int,
    val exposicion: Exposicion,
    val cabecera: Map<String, Any?>,
    val avisos: List<String>,
)

class ResultadoGuardado(val texto: String, val avisos: List<String>)

/** Escribe los DNG y rafaga.json. Cierra siempre todas las imágenes. Se llama fuera del hilo principal. */
fun guardarRafaga(almacen: Almacen, datos: DatosRafaga): ResultadoGuardado {
    val avisos = datos.avisos.toMutableList()
    val fotos = ArrayList<Map<String, Any?>>()
    var guardadas = 0
    var indice: Uri? = null
    var faltanDatos = false
    val marcas = datos.pares.map { it.marcaNs }

    fun escribirIndice(completa: Boolean, extra: String?) {
        val json = LinkedHashMap(datos.cabecera).apply {
            put("completa", completa)
            put("avisos", if (extra == null) avisos else avisos + extra)
            put("pedidas", datos.pedidas)
            put("guardadas", guardadas)
            put("perdidas", datos.pedidas - datos.pares.size)
            put("intervalos_ms", intervalosMs(marcas))
            put("fotos", fotos)
        }
        val bytes = aJson(json).toByteArray()
        fun escribir(existente: Uri?) =
            almacen.escribir(datos.carpeta, "rafaga.json", "application/json", existente) { it.write(bytes) }
        indice = try {
            escribir(indice)
        } catch (e: Exception) {
            // Si falló al reescribir, la entrada anterior ya se borró: se intenta una vez con archivo nuevo.
            indice = null
            escribir(null)
        }
    }

    try {
        // Índice provisional: si el proceso muere a medias, lo guardado queda marcado como incompleto.
        try {
            escribirIndice(false, "El guardado no terminó")
        } catch (e: Exception) {
            avisos.add("No se pudo escribir rafaga.json: ${e.message}")
        }

        datos.pares.forEachIndexed { i, par ->
            // Con dos cifras, el orden alfabético que usa camfusion es el de captura.
            val nombre = "foto_%02d.dng".format(java.util.Locale.ROOT, i + 1)
            val ficha = LinkedHashMap<String, Any?>()
            ficha["archivo"] = nombre
            ficha["guardada"] = false
            try {
                ficha.putAll(fichaFoto(par, datos.caracteristicas))
                // Antes de writeImage, que puede dejar la imagen consumida.
                ficha["porcentaje_quemado"] = quemado(par, datos.caracteristicas)
            } catch (e: Exception) {
                faltanDatos = true
                avisos.add("No se pudieron leer los datos de $nombre: ${e.message}")
            }
            if (par.metadatos.get(CaptureResult.SENSOR_SENSITIVITY) == null ||
                par.metadatos.get(CaptureResult.SENSOR_EXPOSURE_TIME) == null
            ) {
                faltanDatos = true
                avisos.add("$nombre no trae el ISO o el tiempo de exposición real")
            }
            try {
                DngCreator(datos.caracteristicas, par.metadatos).use { dng ->
                    dng.setOrientation(orientacionExif(datos.giroSensor))
                    almacen.escribir(datos.carpeta, nombre, "image/x-adobe-dng") { dng.writeImage(it, par.imagen) }
                }
                ficha["guardada"] = true
                guardadas++
            } catch (e: Throwable) {
                avisos.add("No se pudo guardar $nombre: ${e.message}")
            } finally {
                par.imagen.close()
            }
            fotos.add(ficha)
        }

        revisar(datos, avisos)
        val completa = guardadas == datos.pedidas && datos.perdidas == 0 && !faltanDatos
        if (!completa) avisos.add(0, "Ráfaga incompleta: $guardadas de ${datos.pedidas}")
        try {
            escribirIndice(completa, null)
        } catch (e: Exception) {
            avisos.add("No se pudo escribir rafaga.json: ${e.message}")
        }
    } finally {
        datos.pares.forEach { runCatching { it.imagen.close() } }
    }

    val texto = resumen(guardadas, datos.pedidas, marcas, datos.exposicion.iso, datos.exposicion.tiempoNs)
    return ResultadoGuardado(texto, avisos)
}

private fun revisar(datos: DatosRafaga, avisos: MutableList<String>) {
    val distintas = datos.pares.count {
        val iso = it.metadatos.get(CaptureResult.SENSOR_SENSITIVITY)
        val tiempo = it.metadatos.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        iso != null && tiempo != null &&
            difiereExposicion(datos.exposicion.iso, datos.exposicion.tiempoNs, iso, tiempo)
    }
    if (distintas > 0) {
        avisos.add("$distintas fotos difieren más de un 5 % de la exposición pedida: camfusion rechazará la ráfaga")
    }
    if (cambioEnfoque(datos.pares.map { it.metadatos.get(CaptureResult.LENS_FOCUS_DISTANCE) })) {
        avisos.add("La distancia de enfoque cambió durante la ráfaga")
    }
}

private fun fichaFoto(par: Par<Image, TotalCaptureResult>, c: CameraCharacteristics): Map<String, Any?> {
    val r = par.metadatos
    return linkedMapOf(
        "marca_ns" to par.marcaNs,
        "iso" to r.get(CaptureResult.SENSOR_SENSITIVITY),
        "tiempo_ns" to r.get(CaptureResult.SENSOR_EXPOSURE_TIME),
        "duracion_fotograma_ns" to r.get(CaptureResult.SENSOR_FRAME_DURATION),
        "rolling_shutter_ns" to r.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
        "amplificacion_posterior" to r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST),
        "perfil_ruido" to r.get(CaptureResult.SENSOR_NOISE_PROFILE)?.map { listOf(it.first, it.second) },
        "negro_dinamico" to r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL),
        "blanco_dinamico" to r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL),
        "negro_estatico" to plano(c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)),
        "ganancias" to ganancias(r),
        "punto_neutro" to r.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.map { it.toDouble() },
        "matriz_color" to plano(r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)),
        "distancia_enfoque_dioptrias" to r.get(CaptureResult.LENS_FOCUS_DISTANCE),
        "estado_enfoque" to r.get(CaptureResult.CONTROL_AF_STATE),
        "focal_mm" to r.get(CaptureResult.LENS_FOCAL_LENGTH),
        "camara_fisica_activa" to r.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
        "ois_modo" to r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE),
        "estado_lente" to r.get(CaptureResult.LENS_STATE),
        "mapa_sombreado" to r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
            ?.let { listOf(it.columnCount, it.rowCount) },
    )
}

/** Ganancias en el orden R, G par, G impar, B. */
fun ganancias(r: CaptureResult): List<Float>? =
    r.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) }

private fun quemado(par: Par<Image, TotalCaptureResult>, c: CameraCharacteristics): Double? {
    val blanco = par.metadatos.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
        ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)
        ?: return null
    val plano = par.imagen.planes[0]
    return porcentajeQuemado(plano.buffer, par.imagen.width, par.imagen.height, plano.rowStride, blanco)
}
