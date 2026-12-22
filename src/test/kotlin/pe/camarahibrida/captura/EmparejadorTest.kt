package pe.camarahibrida.captura

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmparejadorTest {
    @Test
    fun llegadaDesordenada() {
        val e = Emparejador<String, String>(3)
        e.metadatos(20, "m20")
        e.imagen(30, "i30")
        e.imagen(10, "i10")
        e.imagen(20, "i20")
        e.metadatos(10, "m10")
        assertFalse(e.completa())
        e.metadatos(30, "m30")
        assertTrue(e.completa())
        assertEquals(listOf(10L, 20L, 30L), e.pares().map { it.marcaNs })
        assertEquals(listOf("i10", "i20", "i30"), e.pares().map { it.imagen })
        assertEquals(listOf("m10", "m20", "m30"), e.pares().map { it.metadatos })
        assertEquals(emptyList<String>(), e.sobrantes())
    }

    @Test
    fun imagenSinMetadatosNoSeMezclaConOtra() {
        val e = Emparejador<String, String>(2)
        e.imagen(10, "i10")
        e.imagen(20, "i20")
        e.metadatos(21, "m21")
        e.metadatos(10, "m10")
        assertFalse(e.completa())
        assertEquals(1, e.pares().size)
        assertEquals(listOf("i20"), e.sobrantes())
        assertEquals(listOf(20L), e.marcasSinMetadatos())
        assertEquals(listOf(21L), e.marcasSinImagen())
    }

    @Test
    fun metadatosSinImagen() {
        val e = Emparejador<String, String>(1)
        e.metadatos(10, "m10")
        assertFalse(e.completa())
        assertTrue(e.pares().isEmpty())
        assertTrue(e.sobrantes().isEmpty())
    }

    @Test
    fun marcaRepetidaQuedaEnSobrantes() {
        val e = Emparejador<String, String>(2)
        e.imagen(10, "a")
        e.imagen(10, "b")
        e.metadatos(10, "m")
        e.imagen(10, "c")
        assertEquals(listOf("a"), e.pares().map { it.imagen })
        assertEquals(listOf("b", "c"), e.sobrantes().sorted())
        assertFalse(e.completa())
    }

    @Test
    fun ochoDeOcho() {
        val e = Emparejador<Int, Int>(8)
        for (n in 8 downTo 1) e.imagen(n * 33_000_000L, n)
        for (n in 1..8) e.metadatos(n * 33_000_000L, n)
        assertTrue(e.completa())
        assertEquals((1..8).toList(), e.pares().map { it.imagen })
        assertTrue(e.sobrantes().isEmpty())
    }
}
