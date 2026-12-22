package pe.camarahibrida.captura

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream

const val CARPETA = "Download/CamaraHibrida"

/** Archivos propios en Descargas mediante MediaStore. No necesita permisos. */
class Almacen(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val coleccion = MediaStore.Downloads.EXTERNAL_CONTENT_URI

    /**
     * Crea el archivo (o reescribe [existente]) con IS_PENDING mientras se escribe.
     * Si la escritura falla, borra la entrada y lanza la excepción.
     */
    fun escribir(
        carpeta: String,
        nombre: String,
        tipo: String,
        existente: Uri? = null,
        contenido: (OutputStream) -> Unit,
    ): Uri {
        val uri = existente ?: resolver.insert(
            coleccion,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nombre)
                put(MediaStore.MediaColumns.MIME_TYPE, tipo)
                put(MediaStore.MediaColumns.RELATIVE_PATH, carpeta)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            },
        ) ?: throw IOException("No se pudo crear $nombre")
        try {
            if (existente != null) pendiente(uri, 1)
            (resolver.openOutputStream(uri, "wt") ?: throw IOException("No se pudo abrir $nombre")).use(contenido)
            pendiente(uri, 0)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    fun buscar(carpeta: String, nombre: String): Uri? {
        resolver.query(
            coleccion,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(nombre, "$carpeta/"),
            null,
        )?.use { if (it.moveToFirst()) return ContentUris.withAppendedId(coleccion, it.getLong(0)) }
        return null
    }

    private fun pendiente(uri: Uri, valor: Int) {
        val valores = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, valor) }
        if (resolver.update(uri, valores, null, null) != 1) throw IOException("No se pudo cerrar el archivo")
    }
}
