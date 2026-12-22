package pe.camarahibrida.captura

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

private const val PERIODO = 8_333_333L

class ExposicionTest {
    private val isos = 50..6400
    private val tiempos = 10_000L..1_000_000_000L

    private fun calc(iso: Int, t: Long, ev: Int = 0, rangoIso: IntRange = isos) =
        calcularExposicion(iso, t, ev, rangoIso, tiempos)

    private fun luz(iso: Int, t: Long) = iso.toDouble() * t

    @Test
    fun conservaLaLuzTotal() {
        for (iso in listOf(50, 100, 400, 1600, 3200)) {
            for (t in listOf(100_000L, 1_000_000L, 5_000_000L, 10_000_000L, 20_000_000L, 33_000_000L)) {
                for (ev in listOf(0, -1, -2)) {
                    val e = calc(iso, t, ev)
                    val pedida = luz(iso, t) * 2.0.pow(ev)
                    val enTope = e.iso == isos.first || e.iso == isos.last
                    if (!enTope) {
                        assertTrue("$iso $t $ev -> $e", abs(luz(e.iso, e.tiempoNs) / pedida - 1) <= 0.05)
                    }
                    assertTrue(e.iso in isos)
                }
            }
        }
    }

    @Test
    fun conLuzNormalNoPasaDeUnSesentavoYUsaElIsoMasBajo() {
        val e = calc(400, 33_333_333)
        assertEquals(2 * PERIODO, e.tiempoNs)
        assertEquals(800, e.iso)
        assertEquals(0.0, e.falta, 0.0)
    }

    @Test
    fun enOscuridadAlargaHastaUnTreintavo() {
        val e = calc(3200, 33_333_333)
        assertEquals(4 * PERIODO, e.tiempoNs)
        assertEquals(3200, e.iso)
        assertEquals(0.0, e.falta, 0.0)
    }

    @Test
    fun cuandoNoAlcanzaDiceCuantosPasosFaltan() {
        val e = calc(6400, 133_333_333)
        assertEquals(4 * PERIODO, e.tiempoNs)
        assertEquals(6400, e.iso)
        assertEquals(2.0, e.falta, 0.01)
    }

    @Test
    fun usaMultiplosDeUnCientoVeintavo() {
        for (t in listOf(9_000_000L, 12_000_000L, 20_000_000L, 26_000_000L, 40_000_000L)) {
            for (iso in listOf(50, 200, 1000, 3000)) {
                val e = calc(iso, t)
                if (e.tiempoNs >= PERIODO) assertEquals("$iso $t -> $e", 0L, e.tiempoNs % PERIODO)
            }
        }
    }

    @Test
    fun conTiempoCortoNoRedondea() {
        val e = calc(50, 1_000_000)
        assertEquals(50, e.iso)
        assertEquals(1_000_000L, e.tiempoNs)
    }

    @Test
    fun siRedondearHaciaAbajoNoAlcanzaElIsoSubeAlSiguienteMultiplo() {
        val e = calc(3200, 20_000_000, rangoIso = 50..3200)
        assertEquals(3 * PERIODO, e.tiempoNs)
        assertEquals(2560, e.iso)
        assertEquals(0.0, e.falta, 0.0)
    }

    @Test
    fun menosUnPasoReduceALaMitad() {
        val a = calc(800, 16_666_666)
        val b = calc(800, 16_666_666, -1)
        assertEquals(0.5, luz(b.iso, b.tiempoNs) / luz(a.iso, a.tiempoNs), 0.025)
    }

    @Test
    fun respetaElRangoDeIso() {
        assertEquals(100, calc(100, 10_000, -2, 100..1600).iso)
        val e = calc(1600, 500_000_000, rangoIso = 100..1600)
        assertEquals(1600, e.iso)
        assertTrue(e.falta > 0)
    }

    @Test
    fun laAmplificacionPosteriorSeSumaAlIso() {
        assertEquals(2000, isoEfectivo(2000, null))
        assertEquals(2000, isoEfectivo(2000, 100))
        val e = calc(isoEfectivo(2000, 200), 33_333_333)
        assertEquals(4 * PERIODO, e.tiempoNs)
        assertEquals(4000, e.iso)
        assertEquals(0.0, e.falta, 0.0)
        assertEquals(1.0, calc(isoEfectivo(6400, 200), 33_333_333).falta, 0.01)
    }

    @Test
    fun intervalosEntreMarcas() {
        assertEquals(listOf(33.0, 34.0), intervalosMs(listOf(1_000_000L, 34_000_000L, 68_000_000L)))
        assertEquals(emptyList<Double>(), intervalosMs(listOf(5L)))
    }
}
