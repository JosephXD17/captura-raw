package pe.camarahibrida.captura

/**
 * Convierte mapas, listas, arreglos, textos, números y nulos en texto JSON.
 * No usa org.json, que no existe en las pruebas locales. NaN e infinito salen como null.
 */
fun aJson(valor: Any?): String = StringBuilder().also { escribir(it, valor, "") }.toString()

private fun escribir(s: StringBuilder, valor: Any?, sangria: String) {
    when (valor) {
        null -> s.append("null")
        is Boolean, is Int, is Long, is Short, is Byte -> s.append(valor.toString())
        is Float -> s.append(if (valor.isFinite()) valor.toString() else "null")
        is Double -> s.append(if (valor.isFinite()) valor.toString() else "null")
        is String -> cadena(s, valor)
        is Map<*, *> -> bloque(s, '{', '}', valor.entries, sangria) { (clave, v), dentro ->
            cadena(s, clave.toString())
            s.append(": ")
            escribir(s, v, dentro)
        }
        is Iterable<*> -> bloque(s, '[', ']', valor.toList(), sangria) { v, dentro -> escribir(s, v, dentro) }
        is Array<*> -> escribir(s, valor.asList(), sangria)
        is IntArray -> escribir(s, valor.asList(), sangria)
        is LongArray -> escribir(s, valor.asList(), sangria)
        is FloatArray -> escribir(s, valor.asList(), sangria)
        is DoubleArray -> escribir(s, valor.asList(), sangria)
        else -> throw IllegalArgumentException("No se puede escribir en JSON: ${valor.javaClass.name}")
    }
}

private fun <T> bloque(
    s: StringBuilder,
    abre: Char,
    cierra: Char,
    elementos: Collection<T>,
    sangria: String,
    escribirUno: (T, String) -> Unit,
) {
    s.append(abre)
    val dentro = "$sangria  "
    elementos.forEachIndexed { i, e ->
        if (i > 0) s.append(',')
        s.append('\n').append(dentro)
        escribirUno(e, dentro)
    }
    if (elementos.isNotEmpty()) s.append('\n').append(sangria)
    s.append(cierra)
}

private fun cadena(s: StringBuilder, texto: String) {
    s.append('"')
    for (c in texto) {
        when (c) {
            '"' -> s.append("\\\"")
            '\\' -> s.append("\\\\")
            '\n' -> s.append("\\n")
            '\r' -> s.append("\\r")
            '\t' -> s.append("\\t")
            else -> if (c < ' ') s.append("\\u%04x".format(c.code)) else s.append(c)
        }
    }
    s.append('"')
}
