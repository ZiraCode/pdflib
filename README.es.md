<div align="center">

<img src="docs/logo.svg" width="112" alt="pdflib">

# pdflib

**Lectura de PDF en Android con Kotlin.**<br>
Añade enlaces, marcadores, búsqueda y selección de texto a <code>PdfRenderer</code>.

![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![Permisos](https://img.shields.io/badge/Permisos-0-0F7B5F)
[![Licencia](https://img.shields.io/badge/Licencia-Apache--2.0-0F7B5F)](LICENSE)

[English](README.md) · **Español**

</div>

---

Android dibuja las páginas. pdflib lee la estructura del documento y te indica dónde aparece cada enlace y cada coincidencia. Puedes usar el analizador por separado, añadir resaltados a tu propio lector o integrar el visor opcional.

## Buscar texto en un PDF

Ejecuta este código en segundo plano. La búsqueda obtiene los resultados a medida que los necesitas, ignora mayúsculas y tildes y puede encontrar frases repartidas en varias líneas.

```kotlin
import io.github.ziracode.pdflib.PdfDocument
import java.io.File

fun findMatches(file: File, query: String) {
    PdfDocument.open(file).use { doc ->
        for (hit in doc.search(query).take(10)) {
            println("${hit.pageIndex + 1} → ${hit.rects}")
        }
    }
}
```

Las páginas se numeran desde cero. Los rectángulos se expresan en puntos desde la esquina superior izquierda de la página visible, una vez aplicados el recorte y la rotación. Usa `doc.links(i)` para los enlaces, `doc.outline()` para el árbol de marcadores y `doc.text(i)` para las líneas con las coordenadas de cada carácter.

## Instalación

Para usar la biblioteca en local, coloca pdflib junto al proyecto de tu aplicación y añade `includeBuild("../pdflib")` al archivo `settings.gradle.kts` de la aplicación. Habilita `google()` y `mavenCentral()`. Elige los módulos que necesites en `build.gradle.kts`.

```kotlin
dependencies {
    implementation("io.github.ziracode:pdf-core:0.1.0")
    implementation("io.github.ziracode:pdf-android:0.1.0")
    implementation("io.github.ziracode:pdf-view:0.1.0")
}
```

Cuando la versión 0.1.0 esté disponible en Maven Central, quita `includeBuild` para usar los artefactos publicados.

| Módulo | Cuándo usarlo |
|---|---|
| `pdf-core` | Leer archivos, arrays de bytes o fuentes de acceso aleatorio en la JVM o Android. Solo requiere la biblioteca estándar de Kotlin. |
| `pdf-android` | Abrir descriptores de archivo y URI de contenido de Android que admitan acceso aleatorio. Incluye `pdf-core`. |
| `pdf-view` | Integrar un visor en Android. Incluye `pdf-core` y usa RecyclerView de AndroidX. |

Para abrir una URI de contenido, pasa `ParcelFileDescriptorSource.open(contentResolver, uri)` a `PdfDocument.open`. El adaptador está en `io.github.ziracode.pdflib.android`.

## Visor para Android

Amplía hasta 5× con dos dedos, toca dos veces para alternar entre 2,5× y el ancho de página o arrastra en cualquier dirección. Mantén pulsada una palabra y mueve los tiradores con ayuda de la lupa para ajustar la selección. Puedes seleccionar y copiar texto dentro de una página.

Abre el mismo archivo con `PdfRenderer` y `PdfDocument` en un ejecutor de un solo hilo. Crea allí un `PdfRendererSource(renderer, document)` y conecta el visor en el hilo de la interfaz.

```kotlin
val viewer = PdfView(this)
setContentView(viewer)
viewer.onLink = { action ->
    if (action is PdfAction.GoTo) viewer.goToDestination(action.destination)
}
viewer.bind(source, source.pageSizes, worker)
```

Llama a `viewer.unbind()` antes de cerrar ambos lectores en el mismo ejecutor. La [aplicación de ejemplo](sample/src/main/kotlin/io/github/ziracode/pdflib/sample/MainActivity.kt) muestra el ciclo de vida completo, los enlaces internos y el resaltado de resultados.

## Privacidad y límites

- Solo lectura, sin acceso a la red, permisos ni bibliotecas nativas incluidas. El analizador limita el consumo de recursos e ignora scripts y acciones de lanzamiento. Valida las URI externas en tu aplicación antes de abrirlas.
- La extracción requiere una capa de texto. Puedes buscar en texto OCR existente. Los escaneos que solo contienen imágenes necesitan reconocimiento de texto por separado.
- El analizador admite cifrado estándar RC4 y AES de 128 y 256 bits. Si recibes `PdfException.Code.ENCRYPTED`, vuelve a intentarlo con `PdfDocument.open(file, password)`. Una contraseña incorrecta devuelve `WRONG_PASSWORD`. Tu aplicación decide cómo aplicar `doc.permissions`. La visualización de documentos cifrados depende del renderizador del sistema.

## Compilar y probar

Usa JDK 17 y Android SDK 36. El wrapper de Gradle ejecuta pruebas unitarias, pruebas con entradas alteradas, lint y la comprobación de compatibilidad con la API 24.

```sh
./gradlew build
./gradlew :sample:installDebug
```

En Windows, usa `gradlew.bat`.

## Soporte y seguridad

Atendemos las incidencias según disponibilidad. Indica la versión de la biblioteca, la de Android y un ejemplo mínimo sin datos personales. Para vulnerabilidades, usa **Security → Report a vulnerability** en GitHub. Evita adjuntar PDF confidenciales en incidencias públicas. Las correcciones de seguridad se aplican a la última versión. Nuestro objetivo es responder a los informes privados en dos semanas.

## Licencia

pdflib se distribuye bajo [Apache 2.0](LICENSE). El visor incluye código adaptado de docreader con [licencia MIT](pdf-view/src/main/resources/META-INF/LICENSE-docreader.txt).

ZiraCode publica los [documentos de prueba](corpus/) y sus [fuentes](corpus/sources/) bajo [CC0](https://creativecommons.org/publicdomain/zero/1.0/). Se generaron con Chromium, LibreOffice Writer y pdfTeX con hyperref. Las variantes cifradas se crearon con LibreOffice o qpdf.

---

<div align="center">
<sub>Creado por <a href="https://ziracode.github.io">ZiraCode</a></sub>
</div>
