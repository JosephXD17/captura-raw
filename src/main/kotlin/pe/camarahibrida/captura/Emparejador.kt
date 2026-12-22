package pe.camarahibrida.captura

data class Par<I, M>(val marcaNs: Long, val imagen: I, val metadatos: M)

/**
 * Junta cada imagen con sus metadatos por la marca de tiempo exacta.
 * No es seguro entre hilos: se usa solo desde el hilo de la cámara.
 */
class Emparejador<I : Any, M : Any>(private val esperadas: Int) {
    private val imagenes = HashMap<Long, I>()
    private val datos = HashMap<Long, M>()
    private val repetidas = ArrayList<I>()

    fun imagen(marcaNs: Long, imagen: I) {
        // Una repetida se guarda aparte para que quien llama pueda cerrarla.
        if (imagenes.containsKey(marcaNs)) repetidas.add(imagen) else imagenes[marcaNs] = imagen
    }

    fun metadatos(marcaNs: Long, metadatos: M) {
        datos.putIfAbsent(marcaNs, metadatos)
    }

    fun pares(): List<Par<I, M>> = imagenes.keys.sorted().mapNotNull { marca ->
        datos[marca]?.let { Par(marca, imagenes.getValue(marca), it) }
    }

    fun completa(): Boolean = pares().size == esperadas

    fun marcasSinMetadatos(): List<Long> = (imagenes.keys - datos.keys).sorted()

    fun marcasSinImagen(): List<Long> = (datos.keys - imagenes.keys).sorted()

    /** Imágenes que no forman par: sin metadatos o con la marca repetida. */
    fun sobrantes(): List<I> = imagenes.filterKeys { it !in datos }.values + repetidas
}
