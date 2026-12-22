package pe.camarahibrida.captura

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Medio ciclo de la red de 60 Hz: exponer un múltiplo evita las franjas de los focos. */
private fun periodoParpadeoNs(redHz: Int) = 1_000_000_000L / (2 * redHz)

/** [falta] son los pasos de luz que no se alcanzan ni con el ISO y el tiempo máximos. */
data class Exposicion(val iso: Int, val tiempoNs: Long, val falta: Double)

/**
 * ISO que ve la imagen procesada. La exposición automática puede amplificar después del RAW
 * ([amplificacion], 100 = nada), y el RAW solo recibe el ISO del sensor.
 */
fun isoEfectivo(iso: Int, amplificacion: Int?): Int = (iso.toLong() * (amplificacion ?: 100) / 100).toInt()

/**
 * Exposición fija de la ráfaga a partir de lo que midió la exposición automática.
 * Usa el ISO más bajo sin pasar de [topeNs]; solo alarga hasta [topeOscuroNs] si el ISO pasaría de [isoAlto].
 */
fun calcularExposicion(
    iso: Int,
    tiempoNs: Long,
    ev: Int,
    rangoIso: IntRange,
    rangoTiempoNs: LongRange,
    topeNs: Long = 16_666_667,
    topeOscuroNs: Long = 33_333_333,
    isoAlto: Int = 3200,
    redHz: Int = 60,
): Exposicion {
    val luz = iso.toDouble() * tiempoNs * 2.0.pow(ev)
    val tope = topeNs.coerceIn(rangoTiempoNs.first, rangoTiempoNs.last)
    val topeOscuro = topeOscuroNs.coerceIn(rangoTiempoNs.first, rangoTiempoNs.last)
    val limiteIso = minOf(isoAlto, rangoIso.last)

    var tiempo = tope
    if (luz / tiempo > limiteIso) {
        tiempo = (luz / limiteIso).roundToLong().coerceIn(tope, topeOscuro)
    } else if (luz / tiempo < rangoIso.first) {
        tiempo = (luz / rangoIso.first).roundToLong().coerceIn(rangoTiempoNs.first, tope)
    }

    val periodo = periodoParpadeoNs(redHz)
    if (tiempo >= periodo) {
        val abajo = tiempo / periodo * periodo
        val arriba = abajo + periodo
        // Si el múltiplo de abajo dejaría la foto oscura por falta de ISO, se usa el de arriba.
        tiempo = if (luz / abajo > rangoIso.last && arriba <= topeOscuro) arriba else abajo
    }

    val isoIdeal = luz / tiempo
    val isoFinal = isoIdeal.coerceIn(rangoIso.first.toDouble(), rangoIso.last.toDouble()).roundToInt()
    val pasos = ln(isoIdeal / rangoIso.last) / ln(2.0)
    return Exposicion(isoFinal, tiempo, if (pasos > 0.01) pasos else 0.0)
}

fun intervalosMs(marcasNs: List<Long>): List<Double> =
    marcasNs.sorted().zipWithNext { a, b -> (b - a) / 1e6 }
