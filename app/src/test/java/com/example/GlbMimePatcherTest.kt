package com.example

import com.example.capabilities.avatars.AvatarGlbInspector
import com.example.capabilities.avatars.GlbMimePatcher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del parche de mimeType del GLB (Fase VRM fixes): UniGLTF escribe
 * "image\/png" y gltfio no encuentra el proveedor de texturas; el parche
 * normaliza los escapes sin romper el contenedor.
 */
class GlbMimePatcherTest {

    private fun leInt(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun buildGlb(json: String): ByteArray {
        val raw = json.toByteArray(Charsets.UTF_8)
        val pad = (4 - raw.size % 4) % 4
        val chunk = raw + ByteArray(pad) { 0x20 }
        val total = 12 + 8 + chunk.size
        return leInt(0x46546C67) + leInt(2) + leInt(total) + leInt(chunk.size) + leInt(0x4E4F534A) + chunk
    }

    @Test
    fun `escaped mime types are normalized keeping the chunk length`() {
        // JSON con el escape tal como lo escribe UniGLTF (\\/ en el fuente = \/ en el bytes).
        val json = """{"asset":{"generator":"UniGLTF"},"images":[{"mimeType":"image\/png","uri":"data:image\/png;base64,AAA"}],"buffers":[{"uri":"data:application/octet-stream;base64,BBB"}]}"""
        val original = buildGlb(json)
        val patched = GlbMimePatcher.apply(original)

        val text = String(patched, Charsets.UTF_8)
        assertFalse("El escape debería haberse normalizado", text.contains("image\\/png"))
        assertTrue(text.contains("image/png"))
        // El contenedor sigue siendo un GLB válido y parseable.
        val info = AvatarGlbInspector.inspect(patched)
        assertTrue(info.ok)
        // Mismo tamaño total: la cabecera y los chunks no se movieron.
        assertEquals(original.size, patched.size)
        assertArrayEquals(original.copyOfRange(0, 20), patched.copyOfRange(0, 20))
    }

    @Test
    fun `clean glb passes through untouched`() {
        val json = """{"asset":{"generator":"ok"},"images":[{"mimeType":"image/jpeg"}]}"""
        val original = buildGlb(json)
        assertArrayEquals(original, GlbMimePatcher.apply(original))
    }

    @Test
    fun `non glb and tiny inputs pass through`() {
        val garbage = "no soy un glb".toByteArray()
        assertArrayEquals(garbage, GlbMimePatcher.apply(garbage))
        val tiny = byteArrayOf(1, 2, 3)
        assertArrayEquals(tiny, GlbMimePatcher.apply(tiny))
    }

    @Test
    fun `patched glb still inspects as vrm when it has the vrm extension`() {
        val json = """{"asset":{"generator":"UniGLTF"},"extensionsUsed":["VRM"],"images":[{"mimeType":"image\/png"}],"nodes":[{"name":"Hips"}],"meshes":[]}"""
        val patched = GlbMimePatcher.apply(buildGlb(json))
        val info = AvatarGlbInspector.inspect(patched)
        assertTrue(info.ok)
        assertTrue(info.vrm)
        assertTrue(String(patched, Charsets.UTF_8).contains("\"mimeType\":\"image/png\""))
    }

    @Test
    fun `extra JOINTS_1 and WEIGHTS_1 attributes are stripped keeping valid JSON and chunk length`() {
        val json = """{"asset":{"version":"2.0"},"meshes":[{"name":"avaturn_look_0","primitives":[{"mode":4,"attributes":{"JOINTS_1":442,"POSITION":437,"JOINTS_0":440,"WEIGHTS_0":441,"WEIGHTS_1":443,"JOINTS_2":445},"indices":444}]}]}"""
        val original = buildGlb(json)
        val patched = GlbMimePatcher.apply(original)

        val text = String(patched, Charsets.UTF_8)
        assertFalse(text.contains("JOINTS_1"))
        assertFalse(text.contains("WEIGHTS_1"))
        assertFalse(text.contains("JOINTS_2"))
        assertTrue(text.contains("\"JOINTS_0\":440"))
        assertTrue(text.contains("\"WEIGHTS_0\":441"))
        assertTrue(text.contains("\"POSITION\":437"))
        assertEquals(original.size, patched.size)
        assertArrayEquals(original.copyOfRange(0, 20), patched.copyOfRange(0, 20))
        val info = AvatarGlbInspector.inspect(patched)
        assertTrue(info.ok)
    }

    @Test
    fun `bundled avaturn glb has no extra skinning attributes after patching`() {
        val file = java.io.File("src/main/assets/avatars/avaturn.glb")
            .takeIf { it.isFile }
            ?: java.io.File("app/src/main/assets/avatars/avaturn.glb")
        assertTrue("Expected avaturn.glb asset to exist", file.isFile)
        val original = file.readBytes()
        val patched = GlbMimePatcher.apply(original)
        assertEquals(original.size, patched.size)

        val jsonLen = (patched[12].toInt() and 0xFF) or
            ((patched[13].toInt() and 0xFF) shl 8) or
            ((patched[14].toInt() and 0xFF) shl 16) or
            ((patched[15].toInt() and 0xFF) shl 24)
        val jsonText = String(patched, 20, jsonLen, Charsets.UTF_8)
        assertFalse(jsonText.contains("JOINTS_1"))
        assertFalse(jsonText.contains("WEIGHTS_1"))
        assertTrue(jsonText.contains("JOINTS_0"))
        assertTrue(jsonText.contains("WEIGHTS_0"))
        assertTrue(AvatarGlbInspector.inspect(patched).ok)
        // Binary chunk bytes must remain completely untouched.
        val binStart = 20 + jsonLen
        assertArrayEquals(original.copyOfRange(binStart, original.size), patched.copyOfRange(binStart, patched.size))
    }
}