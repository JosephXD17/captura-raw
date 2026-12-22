# Captura RAW

App de Android que toma **ráfagas de fotos RAW (DNG)** con la misma exposición, el mismo enfoque y el mismo balance de blancos. Es una herramienta de pruebas: esas ráfagas se combinan después en un PC para obtener una foto con menos ruido.

> **Versión de prueba.** Compila y pasa sus pruebas automáticas, pero todavía se está probando en un móvil real. El primer móvil es un Xiaomi 12 Lite.

## Descargar

El APK está en [Releases](../../releases). Necesita Android 12 o superior y una cámara trasera con RAW y control manual.

Al instalarlo, Android avisará de que viene de una fuente desconocida, porque no está en Google Play.

## Qué hace

- **Ráfaga:** guarda 8 fotos DNG (también 4 o 12) y un `rafaga.json` con los datos de cada una.
- **Exportar capacidades:** guarda en `capacidades.json` lo que permite cada cámara del móvil.
- **Temporizador de 3 s,** para no mover el móvil al disparar.
- **Compensación de exposición:** 0, −1 o −2.

Si falta alguna foto o algún dato, la ráfaga se marca como incompleta. Nunca se rellena.

Los archivos quedan en `Download/CamaraHibrida`. Una ráfaga de 8 fotos puede ocupar unos 200 MB.

## Privacidad

El único permiso es la **cámara**. La app no usa internet, ubicación ni micrófono, y no envía nada a ningún sitio.

## Compilar

Con Android Studio, o con el SDK (plataforma 37 y build-tools 36.0.0) y Java 17 o superior:

```
./gradlew testDebugUnitTest assembleDebug
```

Está escrita en Kotlin con Camera2, sin librerías externas.

## Licencia

Por ahora no tiene licencia de código abierto: el código se puede ver, pero no reutilizar sin permiso.
