package com.example.capabilities.avatars

/**
 * Parche de compatibilidad gltfio (Fase VRM / Avaturn):
 * 1) Algunos exportadores (UniGLTF y derivados) escriben los mimeType del GLB
 *    con la barra invertida escapada (`"image\/png"`). gltfio busca el
 *    proveedor de texturas con la cadena LITERAL y la textura se pierde
 *    ("Missing texture provider for image\/png").
 * 2) Algunos exportadores (Avaturn / Blender) dejan atributos `JOINTS_1`,
 *    `WEIGHTS_1`, etc. (>4 influencias óseas por vértice). Filament gltfio solo
 *    admite hasta 4 pesos (`JOINTS_0` / `WEIGHTS_0`) y emite errores
 *    "Too many joints in <mesh>" / "Too many bone weights in <mesh>".
 *
 * Ambos parches operan únicamente sobre el chunk JSON y rellenan con espacios
 * hasta la longitud original — el contenedor sigue siendo válido y no se tocan
 * la cabecera ni el chunk BIN. Puro y testeable.
 */
object GlbMimePatcher {

    private const val GLB_MAGIC = 0x46546C67 // "glTF" little-endian
    private const val CHUNK_TYPE_JSON = 0x4E4F534A // "JSON"
    private const val BACKSLASH: Byte = 0x5C
    private const val SLASH: Byte = 0x2F
    private const val SPACE: Byte = 0x20

    private val EXTRA_SKIN_ATTR_LEADING_COMMA = Regex(""",\s*"(?:JOINTS|WEIGHTS)_[1-9]\d*"\s*:\s*\d+""")
    private val EXTRA_SKIN_ATTR_TRAILING_COMMA = Regex(""""(?:JOINTS|WEIGHTS)_[1-9]\d*"\s*:\s*\d+\s*,\s*""")

    private val JOINTS_PREFIX = "JOINTS_".toByteArray(Charsets.US_ASCII)
    private val WEIGHTS_PREFIX = "WEIGHTS_".toByteArray(Charsets.US_ASCII)

    /** Devuelve los bytes con los `\/` y `JOINTS_1+`/`WEIGHTS_1+` del chunk JSON limpiados (mismo largo). */
    fun apply(bytes: ByteArray): ByteArray {
        if (bytes.size < 20) return bytes
        if (leInt(bytes, 0) != GLB_MAGIC) return bytes
        if (leInt(bytes, 16) != CHUNK_TYPE_JSON) return bytes
        val chunkLength = leInt(bytes, 12)
        if (chunkLength <= 0 || 20 + chunkLength > bytes.size) return bytes
        val jsonEnd = 20 + chunkLength

        val hasEscape = hasEscapedSlash(bytes, 20, jsonEnd)
        val hasExtraSkin = hasExtraSkinAttribute(bytes, 20, jsonEnd)
        if (!hasEscape && !hasExtraSkin) return bytes

        val out = bytes.copyOf()
        var effectiveEnd = jsonEnd

        if (hasEscape) {
            var write = 20
            var read = 20
            while (read < jsonEnd) {
                if (read < jsonEnd - 1 && bytes[read] == BACKSLASH && bytes[read + 1] == SLASH) {
                    out[write] = SLASH
                    write++
                    read += 2
                } else {
                    out[write] = bytes[read]
                    write++
                    read++
                }
            }
            effectiveEnd = write
        }

        if (hasExtraSkin) {
            val jsonText = String(out, 20, effectiveEnd - 20, Charsets.UTF_8)
            var stripped = EXTRA_SKIN_ATTR_LEADING_COMMA.replace(jsonText, "")
            stripped = EXTRA_SKIN_ATTR_TRAILING_COMMA.replace(stripped, "")
            if (stripped.length != jsonText.length) {
                val strippedBytes = stripped.toByteArray(Charsets.UTF_8)
                if (strippedBytes.size <= chunkLength) {
                    System.arraycopy(strippedBytes, 0, out, 20, strippedBytes.size)
                    effectiveEnd = 20 + strippedBytes.size
                }
            }
        }

        // El JSON encogió: completar el chunk con espacios (JSON los tolera).
        while (effectiveEnd < jsonEnd) {
            out[effectiveEnd] = SPACE
            effectiveEnd++
        }
        return out
    }

    private fun hasEscapedSlash(bytes: ByteArray, start: Int, end: Int): Boolean {
        var scan = start
        while (scan < end - 1) {
            if (bytes[scan] == BACKSLASH && bytes[scan + 1] == SLASH) return true
            scan++
        }
        return false
    }

    private fun hasExtraSkinAttribute(bytes: ByteArray, start: Int, end: Int): Boolean =
        containsAttrWithNonZeroIndex(bytes, start, end, JOINTS_PREFIX) ||
            containsAttrWithNonZeroIndex(bytes, start, end, WEIGHTS_PREFIX)

    private fun containsAttrWithNonZeroIndex(bytes: ByteArray, start: Int, end: Int, prefix: ByteArray): Boolean {
        val lastStart = end - prefix.size - 1
        var i = start
        while (i <= lastStart) {
            var matched = true
            for (j in prefix.indices) {
                if (bytes[i + j] != prefix[j]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                val digit = bytes[i + prefix.size]
                if (digit in '1'.code.toByte()..'9'.code.toByte()) return true
            }
            i++
        }
        return false
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}