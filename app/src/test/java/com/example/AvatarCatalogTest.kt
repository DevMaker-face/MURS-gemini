package com.example

import com.example.capabilities.avatars.ShapeweldCatalog
import com.example.capabilities.avatars.normalizeAvatarBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pruebas del catálogo libre de avatares (shapeweld.com): parsers de HTML REAL
 * del sitio (tiles de colección y ficha de modelo con JSON-LD), mapeo de
 * colecciones y desencajetado de ZIP (Rocketbox/VTubeMe).
 */
class AvatarCatalogTest {

    // HTML real (troceado) de una página de colección de shapeweld.com.
    private val listingHtml = """
        <ul class="vrm-grid">
        <li><a class="vrm-tile" href="/es/free-vrm-models/vroid-sendagaya-shibu"><img src="/media/vrm/vroid-sendagaya-shibu/thumb.webp" alt="Sendagaya Shibu, free VRM avatar" width="320" height="320" loading="lazy" decoding="async"/><h3>Sendagaya Shibu</h3><p>34.395 triángulos<!-- --> · Sincronización labial</p></a></li>
        <li><a class="vrm-tile" href="/es/free-vrm-models/vroid-sendagaya-shino"><img src="/media/vrm/vroid-sendagaya-shino/thumb.webp" alt="Sendagaya Shino, free VRM avatar" width="320" height="320" loading="lazy" decoding="async"/><h3>Sendagaya Shino</h3><p>31.211 triángulos<!-- --> · Sincronización labial</p></a></li>
        <li><a class="vrm-tile" href="/es/free-vrm-models/cool-pineapple"><img src="/media/vrm/cool-pineapple/thumb.webp" alt="Cool Pineapple, free VRM avatar" width="320" height="320" loading="lazy" decoding="async"/><h3>Cool Pineapple</h3><p>7.676 triángulos<!-- --> · Sincronización labial y las cuatro emociones</p></a></li>
        <li><a class="vrm-tile" href="/es/free-vrm-models/crimsom"><img src="/media/vrm/crimsom/thumb.webp" alt="Crimsom, free VRM avatar" width="320" height="320" loading="lazy" decoding="async"/><h3>Crimsom</h3><p>3.776 triángulos</p></a></li>
        </ul>
    """.trimIndent()

    // HTML real (troceado) de la ficha del modelo vroid-sendagaya-shino.
    private val modelHtml = """
        <html><head>
        <link rel="canonical" href="https://shapeweld.com/es/free-vrm-models/vroid-sendagaya-shino"/>
        <script type="application/ld+json">{"@context":"https://schema.org","@graph":[{"@type":"3DModel","name":"Sendagaya Shino","url":"https://shapeweld.com/es/free-vrm-models/vroid-sendagaya-shino","license":"https://creativecommons.org/publicdomain/zero/1.0/","author":{"@type":"Organization","name":"pixiv"},"encoding":{"@type":"MediaObject","contentUrl":"https://shapeweld.com/media/vrm/vroid-sendagaya-shino/vroid-sendagaya-shino.vrm","encodingFormat":"model/gltf-binary","contentSize":"14.18 MB"},"isPartOf":{"@type":"Collection","name":"Avatares de muestra de VRoid","url":"https://shapeweld.com/es/free-vrm-models/vroid-samples"}},{"@type":"BreadcrumbList","itemListElement":[]}]}</script>
        </head><body>
        <h1 class="text-4xl font-bold tracking-tight">Sendagaya Shino</h1>
        <a href="/media/vrm/vroid-sendagaya-shino/vroid-sendagaya-shino.vrm?dl=1" download="" class="inline-flex">Descargar .vrm (14.18 MB)</a>
        <a class="inline-flex" href="/es/tools/vrm-viewer?src=%2Fmedia%2Fvrm%2Fvroid-sendagaya-shino%2Fvroid-sendagaya-shino.vrm">Abrir en el visor de VRM</a>
        <h2 class="mt-8">En el archivo</h2>
        <dl class="mt-3"><div class="flex"><dt class="text-gray-500">Colección</dt><dd class="text-right text-gray-200">Avatares de muestra de VRoid, número 3</dd></div>
        <div class="flex"><dt class="text-gray-500">Formato</dt><dd class="text-right text-gray-200">VRM 0.x</dd></div>
        <div class="flex"><dt class="text-gray-500">Triángulos</dt><dd class="text-right text-gray-200">31.211</dd></div>
        <div class="flex"><dt class="text-gray-500">Huesos</dt><dd class="text-right text-gray-200">54</dd></div>
        <div class="flex"><dt class="text-gray-500">Tamaño del archivo</dt><dd class="text-right text-gray-200">14.18 MB</dd></div>
        <div class="flex"><dt class="text-gray-500">Expresiones</dt><dd class="text-right text-gray-200">sincronización labial (a, i, u, e, o) · parpadeo · joy, angry, sorrow, fun</dd></div></dl>
        </body></html>
    """.trimIndent()

    // --- Parsers ---

    @Test
    fun `listing tiles parse name slug triangles and face features`() {
        val tiles = ShapeweldCatalog.parseTiles(listingHtml)
        assertEquals(4, tiles.size)

        val shino = tiles.first { it.slug == "vroid-sendagaya-shino" }
        assertEquals("Sendagaya Shino", shino.name)
        assertEquals(31211, shino.triangles)
        assertTrue(shino.lipsync)
        assertFalse(shino.blink)

        val pineapple = tiles.first { it.slug == "cool-pineapple" }
        assertTrue(pineapple.lipsync)
        assertTrue(pineapple.emotions)

        val crimsom = tiles.first { it.slug == "crimsom" }
        assertEquals(3776, crimsom.triangles)
        assertFalse(crimsom.lipsync)
        assertFalse(crimsom.emotions)
    }

    @Test
    fun `model page parses ld+json download viewer and specs`() {
        val model = ShapeweldCatalog.parseModelPage(modelHtml)
        assertTrue(model != null)
        model!!
        assertEquals("Sendagaya Shino", model.name)
        assertEquals("vroid-sendagaya-shino", model.slug)
        assertEquals(
            "https://shapeweld.com/media/vrm/vroid-sendagaya-shino/vroid-sendagaya-shino.vrm?dl=1",
            model.downloadUrl,
        )
        assertTrue(model.viewerUrl?.startsWith("https://shapeweld.com/es/tools/vrm-viewer?src=") == true)
        assertEquals("CC0", model.license)
        assertEquals(31211, model.triangles)
        assertEquals(54, model.bones)
        assertEquals(14.18, model.sizeMb ?: 0.0, 0.001)
        assertTrue(model.expressions?.contains("sincronización labial") == true)
        assertEquals("VRM 0.x", model.format)
        assertEquals("Avatares de muestra de VRoid", model.collection)
    }

    @Test
    fun `unrelated html yields no tiles and no model`() {
        assertTrue(ShapeweldCatalog.parseTiles("<html><body><p>hola</p></body></html>").isEmpty())
        assertNull(ShapeweldCatalog.parseModelPage("<html><body>sin ficha</body></html>"))
    }

    // --- Colecciones ---

    @Test
    fun `collection keywords map to collection pages`() {
        assertEquals("https://shapeweld.com/es/free-vrm-models/vroid-samples", ShapeweldCatalog.collectionUrlFor("vroid"))
        assertEquals("https://shapeweld.com/es/free-vrm-models/rocketbox", ShapeweldCatalog.collectionUrlFor("avatares rocketbox realistas"))
        assertEquals("https://shapeweld.com/es/free-vrm-models/grifters-squaddies", ShapeweldCatalog.collectionUrlFor("grifter"))
        assertNull(ShapeweldCatalog.collectionUrlFor(""))
        assertNull(ShapeweldCatalog.collectionUrlFor("sendagaya shino"))
    }

    // --- ZIP (Rocketbox / VTubeMe) ---

    @Test
    fun `zip downloads are unwrapped to the model inside`() {
        val fakeGlb = byteArrayOf(0x67, 0x6C, 0x54, 0x46, 0x02, 0x00, 0x00, 0x00)
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("LICENSE.md"))
                zip.write("MIT License".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("rocketbox-female-adult-07.vrm"))
                zip.write(fakeGlb)
                zip.closeEntry()
            }
        }.toByteArray()

        assertArrayEquals(fakeGlb, normalizeAvatarBytes(zipBytes))
        // Un GLB normal pasa intacto.
        assertArrayEquals(fakeGlb, normalizeAvatarBytes(fakeGlb))
        // Basura: pasa tal cual (el inspector la rechazará con mensaje legible).
        val garbage = "no soy nada".toByteArray()
        assertArrayEquals(garbage, normalizeAvatarBytes(garbage))
    }
}