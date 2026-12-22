package pe.camarahibrida.captura

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

private val COMPENSACIONES = listOf(0, -1, -2)
private val CANTIDADES = listOf(8, 4, 12)

class MainActivity : Activity(), Camara.Pantalla, SurfaceHolder.Callback {
    private lateinit var camara: Camara
    private lateinit var vista: SurfaceView
    private lateinit var mensajes: TextView
    private lateinit var compensacion: Spinner
    private lateinit var cantidad: Spinner
    private lateinit var temporizador: CheckBox
    private lateinit var botonRafaga: Button
    private lateinit var botonExportar: Button
    private lateinit var botonPermiso: Button

    /** Tamaño pedido a la superficie, en la orientación del sensor. */
    private var tamanoVista: Size? = null
    private var permisoNegadoDelTodo = false
    private var texto = ""
    private var error: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(crearPantalla())
        vista.holder.addCallback(this)
        camara = Camara(this, this)
        camara.iniciar()
        if (savedInstanceState == null && !hayPermiso()) pedirPermiso()
    }

    override fun onResume() {
        super.onResume()
        if (hayPermiso() && botonPermiso.visibility == View.VISIBLE) escribir("")
        botonPermiso.visibility = if (hayPermiso()) View.GONE else View.VISIBLE
        camara.activar()
    }

    override fun onPause() {
        camara.pausar()
        super.onPause()
    }

    override fun onDestroy() {
        camara.destruir()
        super.onDestroy()
    }

    // ---- Permiso ----

    private fun hayPermiso() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun pedirPermiso() = requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)

    private fun alPulsarPermiso() {
        if (permisoNegadoDelTodo) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            pedirPermiso()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isEmpty()) return
        if (hayPermiso()) {
            botonPermiso.visibility = View.GONE
            escribir("")
            camara.activar()
        } else {
            permisoNegadoDelTodo = !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            botonPermiso.visibility = View.VISIBLE
            botonPermiso.text = if (permisoNegadoDelTodo) "Abrir ajustes" else "Permitir cámara"
            escribir(
                if (permisoNegadoDelTodo) {
                    "Sin permiso de cámara no se puede fotografiar. Actívalo en Ajustes, en Permisos."
                } else {
                    "Sin permiso de cámara no se puede fotografiar. Pulsa Permitir cámara."
                },
            )
        }
    }

    // ---- Superficie ----

    override fun surfaceCreated(holder: SurfaceHolder) {
        tamanoVista?.let { holder.setFixedSize(it.width, it.height) }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val t = tamanoVista ?: return
        if (width == t.width && height == t.height) camara.superficie(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = camara.superficie(null)

    // ---- Avisos de la cámara (llegan desde su hilo) ----

    override fun vistaElegida(tamano: Size, giroSensor: Int) = runOnUiThread {
        tamanoVista = tamano
        val girado = giroSensor % 180 != 0
        val ancho = if (girado) tamano.height else tamano.width
        val alto = if (girado) tamano.width else tamano.height
        (vista.parent as MarcoProporcion).proporcion(ancho, alto)
        if (vista.holder.surface.isValid) {
            vista.holder.setFixedSize(tamano.width, tamano.height)
            val actual = vista.holder.surfaceFrame
            if (actual.width() == tamano.width && actual.height() == tamano.height) {
                camara.superficie(vista.holder.surface)
            }
        }
    }

    override fun estado(estado: Estado) = runOnUiThread {
        val libre = estado == Estado.VISTA_PREVIA
        for (v in listOf(botonRafaga, compensacion, cantidad, temporizador)) v.isEnabled = libre
        botonExportar.isEnabled = libre || estado == Estado.CERRADA
    }

    override fun mensaje(texto: String) = runOnUiThread { escribir(texto) }

    override fun errorCamara(texto: String?) = runOnUiThread {
        error = texto
        pintar()
    }

    private fun escribir(nuevo: String) {
        texto = nuevo
        pintar()
    }

    private fun pintar() {
        mensajes.text = listOfNotNull(texto.ifEmpty { null }, error).joinToString("\n")
    }

    // ---- Pantalla ----

    private fun crearPantalla(): View {
        vista = SurfaceView(this)
        val marco = MarcoProporcion(this).apply { addView(vista) }
        mensajes = TextView(this).apply { textSize = 16f }
        val desplazable = ScrollView(this).apply { addView(mensajes) }
        compensacion = lista(COMPENSACIONES.map { if (it == 0) "0 EV" else "$it EV" })
        cantidad = lista(CANTIDADES.map { "$it fotos" })
        temporizador = CheckBox(this).apply { text = "Esperar 3 s" }
        botonRafaga = boton("Ráfaga") {
            // Se desactiva ya, sin esperar al hilo de la cámara.
            it.isEnabled = false
            camara.pedirRafaga(
                CANTIDADES[cantidad.selectedItemPosition],
                COMPENSACIONES[compensacion.selectedItemPosition],
                temporizador.isChecked,
            )
        }
        botonExportar = boton("Exportar capacidades") {
            it.isEnabled = false
            camara.exportarCapacidades()
        }
        botonPermiso = boton("Permitir cámara") { alPulsarPermiso() }
        botonPermiso.visibility = View.GONE
        for (v in listOf(botonRafaga, botonExportar)) v.isEnabled = false

        val controles = fila(compensacion, cantidad, temporizador)
        val botones = fila(botonRafaga, botonExportar, botonPermiso)
        val densidad = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(marco, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(desplazable, LinearLayout.LayoutParams(MATCH_PARENT, (110 * densidad).toInt()))
            addView(controles)
            addView(botones)
            // La ventana llega hasta los bordes: se deja sitio a las barras del sistema.
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                WindowInsets.CONSUMED
            }
        }
    }

    private fun fila(vararg vistas: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        for (v in vistas) addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun lista(opciones: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, opciones)
    }

    private fun boton(texto: String, alPulsar: (View) -> Unit) = Button(this).apply {
        text = texto
        setOnClickListener(alPulsar)
    }

    /** Centra a su único hijo con la mayor medida posible sin deformar la proporción. */
    private class MarcoProporcion(activity: Activity) : FrameLayout(activity) {
        private var ancho = 3
        private var alto = 4

        fun proporcion(nuevoAncho: Int, nuevoAlto: Int) {
            ancho = nuevoAncho
            alto = nuevoAlto
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val hijo = getChildAt(0) ?: return
            val anchoHijo = minOf(w, h * ancho / alto)
            (hijo.layoutParams as LayoutParams).gravity = Gravity.CENTER
            hijo.measure(
                MeasureSpec.makeMeasureSpec(anchoHijo, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(anchoHijo * alto / ancho, MeasureSpec.EXACTLY),
            )
        }
    }
}
