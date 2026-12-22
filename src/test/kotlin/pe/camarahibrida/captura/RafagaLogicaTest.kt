package pe.camarahibrida.captura

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RafagaLogicaTest {
    private fun camara(id: String, trasera: Boolean = true, raw: Boolean = true, focal: Float = 5.59f, area: Double = 30.0) =
        CamaraCandidata(id, trasera, raw, listOf(focal), area)

    @Test
    fun eligeLaFocalDeLaPrincipal() {
        val c = listOf(camara("2", focal = 2.0f, area = 90.0), camara("0", focal = 5.59f))
        assertEquals("0", elegirCamara(c)?.id)
    }

    @Test
    fun sinEsaFocalEligeElSensorMasGrandeConRaw() {
        val c = listOf(
            camara("1", trasera = false, area = 99.0),
            camara("2", focal = 2f, area = 10.0),
            camara("3", raw = false, area = 80.0),
            camara("4", focal = 4f, area = 40.0),
        )
        assertEquals("4", elegirCamara(c)?.id)
        assertNull(elegirCamara(listOf(camara("1", raw = false))))
    }

    @Test
    fun vistaPreviaCuatroTercios() {
        val t = listOf(1920 to 1080, 4000 to 3000, 1440 to 1080, 640 to 480)
        assertEquals(1440 to 1080, elegirVista(t))
        assertEquals(1280 to 720, elegirVista(listOf(1280 to 720)))
    }

    @Test
    fun porcentajeQuemadoRespetaElAnchoDeFila() {
        // 2x2 píxeles y 2 bytes de relleno por fila, que no cuentan. Leer sin contarlos daría 50 %.
        val b = ByteBuffer.allocate(10).order(ByteOrder.nativeOrder())
        b.putShort(1023).putShort(100).putShort(64)
        b.putShort(1023).putShort(1023)
        b.flip()
        assertEquals(75.0, porcentajeQuemado(b, 2, 2, 6, 1023), 1e-9)
        assertEquals(0, b.position())
    }

    @Test
    fun exposicionDistintaDeLaPedida() {
        assertFalse(difiereExposicion(400, 1_000_000, 410, 1_020_000))
        assertTrue(difiereExposicion(400, 1_000_000, 430, 1_000_000))
        assertTrue(difiereExposicion(400, 1_000_000, 400, 900_000))
        // Que se compensen entre sí no basta: se miran por separado.
        assertTrue(difiereExposicion(400, 1_000_000, 440, 900_000))
    }

    @Test
    fun enfoqueCambiado() {
        assertFalse(cambioEnfoque(listOf(2.0f, 2.0f, null)))
        assertTrue(cambioEnfoque(listOf(2.0f, 2.1f)))
    }

    @Test
    fun estadosDeExposicionBalanceYEnfoque() {
        assertTrue(aeEstable(2))
        assertTrue(aeEstable(4))
        assertFalse(aeEstable(1))
        assertTrue(awbEstable(2))
        assertFalse(awbEstable(1))
        assertTrue(afTerminado(4))
        assertTrue(afTerminado(5))
        assertFalse(afTerminado(1))
        assertFalse(afTerminado(null))
    }

    @Test
    fun resumenEnEspanol() {
        assertEquals("8 de 8 · 0,31 s · ISO 400 · 1/30", resumen(8, 8, listOf(0L, 310_000_000L), 400, 33_333_332))
        assertEquals("0 de 8 · 0,00 s · ISO 50 · 1,5 s", resumen(0, 8, emptyList(), 50, 1_500_000_000))
    }

    @Test
    fun orientacionExif() {
        assertEquals(listOf(1, 6, 3, 8), listOf(0, 90, 180, 270).map { orientacionExif(it) })
    }

    // 0 = OFF, 1 = AUTO, 4 = CONTINUOUS_PICTURE (constantes de CameraMetadata).
    @Test
    fun enfoqueContinuoAunqueNoSeSepaLaDistanciaMinima() {
        // Sin permiso, Android oculta la distancia mínima: no saberla no es una lente fija.
        assertEquals(4, elegirEnfoque(null, listOf(0, 1, 2, 3, 4)))
        assertEquals(4, elegirEnfoque(10f, listOf(0, 1, 2, 3, 4)))
        assertEquals(1, elegirEnfoque(10f, listOf(0, 1)))
    }

    @Test
    fun enfoqueApagadoSoloEnLenteFija() {
        assertEquals(0, elegirEnfoque(0f, listOf(0, 1, 4)))
        assertEquals(0, elegirEnfoque(null, listOf(0)))
    }
}
