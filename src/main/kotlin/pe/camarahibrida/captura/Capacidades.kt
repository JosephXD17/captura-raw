package pe.camarahibrida.captura

import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.BlackLevelPattern
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import android.util.Range
import android.util.Rational
import android.util.Size
import android.util.SizeF

/** Datos del móvil y del sistema, para saber con qué versión se tomó cada cosa. */
fun infoSistema(): Map<String, Any?> = linkedMapOf(
    "fabricante" to Build.MANUFACTURER,
    "modelo" to Build.MODEL,
    "dispositivo" to Build.DEVICE,
    "android" to Build.VERSION.RELEASE,
    "sdk" to Build.VERSION.SDK_INT,
    "version_sistema" to Build.DISPLAY,
    "version_incremental" to Build.VERSION.INCREMENTAL,
)

/** Una entrada por cámara, incluidas las físicas de las cámaras lógicas. Lo no declarado queda en null. */
fun leerCapacidades(manager: CameraManager): Map<String, Any?> {
    val abribles = manager.cameraIdList.toList()
    val fisicas = LinkedHashMap<String, MutableList<String>>()
    for (id in abribles) {
        val ids = runCatching { manager.getCameraCharacteristics(id).physicalCameraIds }.getOrNull().orEmpty()
        for (fisica in ids) fisicas.getOrPut(fisica) { mutableListOf() }.add(id)
    }
    val camaras = (abribles + fisicas.keys).distinct().map { id ->
        val base = linkedMapOf<String, Any?>(
            "id" to id,
            "abrible_directamente" to (id in abribles),
            "parte_de_logica" to fisicas[id],
        )
        try {
            base.putAll(leerCamara(manager.getCameraCharacteristics(id)))
        } catch (e: Exception) {
            base["error"] = e.toString()
        }
        base
    }
    return linkedMapOf(
        "sistema" to infoSistema(),
        "combinaciones_simultaneas" to runCatching {
            manager.concurrentCameraIds.map { it.sorted() }
        }.getOrNull(),
        "camaras" to camaras,
    )
}

private val NIVELES = mapOf(0 to "LIMITED", 1 to "FULL", 2 to "LEGACY", 3 to "LEVEL_3", 4 to "EXTERNAL")
private val FACHADAS = mapOf(0 to "frontal", 1 to "trasera", 2 to "externa")
private val CAPACIDADES = listOf(
    "BACKWARD_COMPATIBLE", "MANUAL_SENSOR", "MANUAL_POST_PROCESSING", "RAW", "PRIVATE_REPROCESSING",
    "READ_SENSOR_SETTINGS", "BURST_CAPTURE", "YUV_REPROCESSING", "DEPTH_OUTPUT",
    "CONSTRAINED_HIGH_SPEED_VIDEO", "MOTION_TRACKING", "LOGICAL_MULTI_CAMERA", "MONOCHROME",
    "SECURE_IMAGE_DATA", "SYSTEM_CAMERA", "OFFLINE_PROCESSING", "ULTRA_HIGH_RESOLUTION_SENSOR",
    "REMOSAIC_REPROCESSING", "DYNAMIC_RANGE_TEN_BIT", "STREAM_USE_CASE", "COLOR_SPACE_PROFILES",
)
private val PATRONES = mapOf(0 to "RGGB", 1 to "GRBG", 2 to "GBRG", 3 to "BGGR", 4 to "RGB", 5 to "MONO", 6 to "NIR")
private val FUENTES_TIEMPO = mapOf(0 to "UNKNOWN", 1 to "REALTIME")

private fun leerCamara(c: CameraCharacteristics): Map<String, Any?> {
    // Cada clave se lee por separado: un fallo del fabricante no tumba la exportación.
    fun <T> leer(clave: CameraCharacteristics.Key<T>): T? = runCatching { c.get(clave) }.getOrNull()

    val mapa = leer(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val patron = leer(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
    val nivel = leer(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
    val fuente = leer(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)

    return linkedMapOf(
        "fachada" to leer(CameraCharacteristics.LENS_FACING)?.let { FACHADAS[it] ?: it },
        "nivel" to nivel?.let { NIVELES[it] ?: it.toString() },
        "capacidades" to leer(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.map { CAPACIDADES.getOrNull(it) ?: it.toString() },
        "tamanos" to mapa?.let {
            linkedMapOf(
                "RAW10" to tamanos(it, ImageFormat.RAW10),
                "RAW12" to tamanos(it, ImageFormat.RAW12),
                "RAW_SENSOR" to tamanos(it, ImageFormat.RAW_SENSOR),
                "YUV_420_888" to tamanos(it, ImageFormat.YUV_420_888),
            )
        },
        "rango_iso" to plano(leer(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)),
        "iso_analogico_maximo" to leer(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY),
        "rango_exposicion_ns" to plano(leer(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)),
        "duracion_fotograma_maxima_ns" to leer(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION),
        "patron_color" to patron?.let { PATRONES[it] ?: it.toString() },
        "nivel_negro" to plano(leer(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)),
        "nivel_blanco" to leer(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
        "matriz_color_1" to plano(leer(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)),
        "matriz_color_2" to plano(leer(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)),
        "matriz_directa_1" to plano(leer(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)),
        "matriz_directa_2" to plano(leer(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)),
        "calibracion_1" to plano(leer(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)),
        "calibracion_2" to plano(leer(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)),
        "iluminante_1" to leer(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1),
        "iluminante_2" to leer(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.let { it.toInt() and 0xFF },
        "distancias_focales_mm" to leer(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS),
        "aperturas" to leer(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES),
        "modos_ois" to leer(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
        "modos_enfoque" to leer(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),
        "modos_balance" to leer(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES),
        "rango_amplificacion_posterior" to plano(leer(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)),
        "latencia_maxima_sincronizacion" to leer(CameraCharacteristics.SYNC_MAX_LATENCY),
        "distancia_minima_enfoque_dioptrias" to leer(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
        "distancia_hiperfocal_dioptrias" to leer(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE),
        "tamano_sensor_mm" to plano(leer(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)),
        "matriz_pixeles" to plano(leer(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)),
        "area_activa" to plano(leer(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)),
        "area_activa_sin_correccion" to plano(leer(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)),
        "orientacion_sensor" to leer(CameraCharacteristics.SENSOR_ORIENTATION),
        // El SDK no publica esta clave; si el móvil no la entrega, queda en null.
        "tamano_mapa_sombreado" to runCatching {
            plano(c.get(CameraCharacteristics.Key<Size>("android.lens.info.shadingMapSize", Size::class.java)))
        }.getOrNull(),
        "origen_marcas_tiempo" to fuente?.let { FUENTES_TIEMPO[it] ?: it.toString() },
    )
}

private fun tamanos(mapa: StreamConfigurationMap, formato: Int): List<Map<String, Any?>>? = runCatching {
    val normales = mapa.getOutputSizes(formato)?.toList().orEmpty()
    val lentos = mapa.getHighResolutionOutputSizes(formato)?.toList().orEmpty()
    val todos = normales + lentos
    if (todos.isEmpty()) return@runCatching null
    todos.map { t ->
        linkedMapOf<String, Any?>(
            "ancho" to t.width,
            "alto" to t.height,
            "duracion_minima_ns" to runCatching { mapa.getOutputMinFrameDuration(formato, t) }.getOrNull(),
            "stall_ns" to runCatching { mapa.getOutputStallDuration(formato, t) }.getOrNull(),
            "alta_resolucion" to (t in lentos),
        )
    }
}.getOrNull()

/** Convierte los tipos de Android a listas y mapas que se puedan escribir en JSON. */
fun plano(valor: Any?): Any? = when (valor) {
    null -> null
    is Range<*> -> listOf(valor.lower, valor.upper)
    is Size -> listOf(valor.width, valor.height)
    is SizeF -> listOf(valor.width, valor.height)
    is Rect -> linkedMapOf("izquierda" to valor.left, "arriba" to valor.top, "derecha" to valor.right, "abajo" to valor.bottom)
    is Rational -> valor.toDouble()
    is BlackLevelPattern -> IntArray(4).also { valor.copyTo(it, 0) }.toList()
    is ColorSpaceTransform -> List(3) { fila -> List(3) { col -> valor.getElement(col, fila).toDouble() } }
    else -> valor
}
