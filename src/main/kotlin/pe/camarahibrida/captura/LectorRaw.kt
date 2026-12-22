package pe.camarahibrida.captura

import android.graphics.ImageFormat
import android.media.ImageReader
import android.util.Size

/**
 * El lector RAW lo usan la sesión de cámara y el guardado. Cerrarlo invalida las imágenes abiertas,
 * así que solo se cierra cuando los dos lo han soltado.
 */
class LectorRaw(tamano: Size, maximo: Int) {
    val lector: ImageReader = ImageReader.newInstance(tamano.width, tamano.height, ImageFormat.RAW_SENSOR, maximo)
    private var usuarios = 1

    @Synchronized
    fun retener() {
        usuarios++
    }

    @Synchronized
    fun soltar() {
        if (--usuarios == 0) lector.close()
    }
}
