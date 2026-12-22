package pe.camarahibrida.captura

import android.hardware.camera2.CameraMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Decisiones de la ráfaga que no necesitan el móvil para probarse. */

const val FOCAL_PRINCIPAL_MM = 5.59f

data class CamaraCandidata(
    val id: String,
    val trasera: Boolean,
    val raw: Boolean,
    val focales: List<Float>,
    val areaSensorMm2: Double,
) {
    val esPrincipal get() = focales.any { abs(it - FOCAL_PRINCIPAL_MM) < 0.05f }
}

/** La trasera con RAW y focal de 5,59 mm; si no existe, la trasera con RAW de mayor sensor. */
fun elegirCamara(camaras: List<CamaraCandidata>): CamaraCandidata? {
    val utiles = camaras.filter { it.trasera && it.raw }
    return utiles.firstOrNull { it.esPrincipal } ?: utiles.maxByOrNull { it.areaSensorMm2 }
}

/** Enfoque continuo si existe. Solo se apaga en lentes fijas (0); una distancia desconocida (null) no lo es. */
fun elegirEnfoque(distanciaMinima: Float?, modos: List<Int>): Int = when {
    distanciaMinima == 0f -> CameraMetadata.CONTROL_AF_MODE_OFF
    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in modos -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    CameraMetadata.CONTROL_AF_MODE_AUTO in modos -> CameraMetadata.CONTROL_AF_MODE_AUTO
    else -> CameraMetadata.CONTROL_AF_MODE_OFF
}

/** Tamaño de vista previa: el 4:3 más grande hasta 1440×1080; si no hay, el mayor hasta 1920×1440. */
fun elegirVista(tamanos: List<Pair<Int, Int>>): Pair<Int, Int>? {
    val area = { t: Pair<Int, Int> -> t.first.toLong() * t.second }
    val cuatroTercios = tamanos.filter { it.first * 3 == it.second * 4 }
    return cuatroTercios.filter { it.first <= 1440 }.maxByOrNull(area)
        ?: cuatroTercios.minByOrNull(area)
        ?: tamanos.filter { it.first <= 1920 && it.second <= 1440 }.maxByOrNull(area)
        ?: tamanos.minByOrNull(area)
}

/** Porcentaje de píxeles RAW de 16 bits que llegan al blanco. No mueve la posición del búfer. */
fun porcentajeQuemado(bufer: ByteBuffer, ancho: Int, alto: Int, bytesPorFila: Int, blanco: Int): Double {
    val datos = bufer.duplicate().order(ByteOrder.nativeOrder())
    val inicio = datos.position()
    val fila = ShortArray(ancho)
    var quemados = 0L
    for (y in 0 until alto) {
        datos.position(inicio + y * bytesPorFila)
        datos.asShortBuffer().get(fila)
        for (v in fila) if ((v.toInt() and 0xFFFF) >= blanco) quemados++
    }
    return 100.0 * quemados / (ancho.toLong() * alto)
}

/** camfusion rechaza ráfagas con exposiciones distintas. */
fun difiereExposicion(isoPedido: Int, tiempoPedidoNs: Long, isoReal: Int, tiempoRealNs: Long): Boolean =
    abs(isoReal - isoPedido) > 0.05 * isoPedido || abs(tiempoRealNs - tiempoPedidoNs) > 0.05 * tiempoPedidoNs

/** Distancias de enfoque en dioptrías; las que no se declaran se ignoran. */
fun cambioEnfoque(distancias: List<Float?>): Boolean {
    val d = distancias.filterNotNull()
    return d.isNotEmpty() && d.max() - d.min() > 0.01f
}

// Los valores son los de CaptureResult.CONTROL_*_STATE_* de Camera2.
/** Convergida, bloqueada o pidiendo destello. */
fun aeEstable(estado: Int?) = estado == null || estado == 2 || estado == 3 || estado == 4

fun awbEstable(estado: Int?) = estado == null || estado == 2 || estado == 3

/** Enfoque bloqueado, haya enfocado o no. */
fun afTerminado(estado: Int?) = estado == 4 || estado == 5

fun textoTiempo(tiempoNs: Long): String =
    if (tiempoNs < 1_000_000_000L) "1/${(1e9 / tiempoNs).roundToLong()}"
    else String.format(Locale.forLanguageTag("es"), "%.1f s", tiempoNs / 1e9)

/** Por ejemplo "8 de 8 · 0,31 s · ISO 400 · 1/30". La duración va de la primera marca a la última. */
fun resumen(guardadas: Int, pedidas: Int, marcasNs: List<Long>, iso: Int, tiempoNs: Long): String {
    val segundos = if (marcasNs.isEmpty()) 0.0 else (marcasNs.max() - marcasNs.min()) / 1e9
    val duracion = String.format(Locale.forLanguageTag("es"), "%.2f", segundos)
    return "$guardadas de $pedidas · $duracion s · ISO $iso · ${textoTiempo(tiempoNs)}"
}

/** Giro del sensor en grados (móvil en vertical) a la constante de orientación EXIF. */
fun orientacionExif(giroSensor: Int) = when (giroSensor) {
    90 -> 6
    180 -> 3
    270 -> 8
    else -> 1
}
