import java.util.Properties

plugins {
    id("com.android.application") version "9.5.3"
}

// Opcional: "salida.dir" en local.properties saca la compilación de esta carpeta.
val propiedadesLocales = Properties().apply {
    val archivo = file("local.properties")
    if (archivo.exists()) archivo.inputStream().use { load(it) }
}
propiedadesLocales.getProperty("salida.dir")?.let { layout.buildDirectory.set(file(it)) }

android {
    namespace = "pe.camarahibrida.captura"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "pe.camarahibrida.captura"
        minSdk = 31
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
