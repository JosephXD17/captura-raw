package pe.camarahibrida.captura

import org.junit.Assert.assertEquals
import org.junit.Test

class JsonTest {
    @Test
    fun escribeTiposBasicosYNulos() {
        val texto = aJson(linkedMapOf("a" to 1, "b" to null, "c" to true, "d" to listOf(1.5, "x"), "e" to emptyMap<String, Any>()))
        assertEquals(
            "{\n  \"a\": 1,\n  \"b\": null,\n  \"c\": true,\n  \"d\": [\n    1.5,\n    \"x\"\n  ],\n  \"e\": {}\n}",
            texto,
        )
    }

    @Test
    fun escapaCadenas() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001ñ\"", aJson("a\"b\\c\nd\u0001ñ"))
    }

    @Test
    fun losNumerosNoFinitosSonNulos() {
        assertEquals("[\n  null,\n  null,\n  null\n]", aJson(listOf(Double.NaN, Float.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)))
    }

    @Test
    fun aceptaArreglos() {
        assertEquals("[\n  1,\n  2\n]", aJson(intArrayOf(1, 2)))
        assertEquals("[]", aJson(floatArrayOf()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rechazaTiposDesconocidos() {
        aJson(Any())
    }
}
