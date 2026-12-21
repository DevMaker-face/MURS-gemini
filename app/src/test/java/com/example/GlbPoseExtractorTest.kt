package com.example

import com.example.capabilities.avatars.GlbPoseExtractor
import com.example.domain.BoneRotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GlbPoseExtractorTest {

    @Test
    fun extractsRotationChannelMapsBoneAndConvertsQuaternionToRadians() {
        val angleRad = (PI / 3.0).toFloat() // 60°
        val half = angleRad / 2f
        val qx = 0f
        val qy = sin(half)
        val qz = 0f
        val qw = cos(half)

        // BIN: 2 timestamps (SCALAR f32 = 8 bytes) + 2 quats (VEC4 f32 = 32 bytes) + 2 identity quats (32 bytes)
        val bin = ByteBuffer.allocate(8 + 32 + 32).order(ByteOrder.LITTLE_ENDIAN).apply {
            // sampler input (timestamps: 0.0s, 1.0s)
            putFloat(0f)
            putFloat(1f)
            // sampler 0 output (RightArm rotates 60° around Y at t=0 and t=1)
            putFloat(qx); putFloat(qy); putFloat(qz); putFloat(qw)
            putFloat(qx); putFloat(qy); putFloat(qz); putFloat(qw)
            // sampler 1 output (Head stays near identity -> filtered out)
            putFloat(0f); putFloat(0f); putFloat(0f); putFloat(1f)
            putFloat(0f); putFloat(0f); putFloat(0f); putFloat(1f)
        }.array()

        val json = """
            {
              "asset": {"version": "2.0"},
              "nodes": [
                {"name": "Bip01 R UpperArm"},
                {"name": "mixamorigHead"},
                {"name": "CustomWingBone"}
              ],
              "bufferViews": [
                {"buffer": 0, "byteOffset": 0, "byteLength": 8},
                {"buffer": 0, "byteOffset": 8, "byteLength": 32},
                {"buffer": 0, "byteOffset": 40, "byteLength": 32}
              ],
              "accessors": [
                {"bufferView": 0, "componentType": 5126, "count": 2, "type": "SCALAR"},
                {"bufferView": 1, "componentType": 5126, "count": 2, "type": "VEC4"},
                {"bufferView": 2, "componentType": 5126, "count": 2, "type": "VEC4"}
              ],
              "animations": [
                {
                  "name": "WaveClip",
                  "samplers": [
                    {"input": 0, "output": 1},
                    {"input": 0, "output": 2}
                  ],
                  "channels": [
                    {"sampler": 0, "target": {"node": 0, "path": "rotation"}},
                    {"sampler": 1, "target": {"node": 1, "path": "rotation"}},
                    {"sampler": 0, "target": {"node": 2, "path": "rotation"}}
                  ]
                }
              ]
            }
        """.trimIndent()

        val glb = buildGlbWithBin(json, bin)
        val result = GlbPoseExtractor.extractPoseFromBytes(
            rawBytes = glb,
            poseName = "Saludo Real",
            animationName = "waveclip",
            sampleRatio = 0.5f,
        )

        assertTrue(result.error, result.ok)
        assertEquals("WaveClip", result.selectedAnimation)
        assertEquals(listOf("RightArm"), result.mappedBones)
        assertEquals(listOf("CustomWingBone"), result.unmappedBones)
        assertTrue(result.warnings.isNotEmpty())

        val pose = result.pose
        assertNotNull(pose)
        assertEquals("saludo_real", pose!!.name)
        val rightArm = pose.bones["RightArm"]
        assertNotNull(rightArm)
        assertEquals(0f, rightArm!!.x, 1e-3f)
        assertEquals(angleRad, rightArm.y, 1e-3f)
        assertEquals(0f, rightArm.z, 1e-3f)
        assertFalse(pose.bones.containsKey("Head"))
    }

    @Test
    fun sanitizeBoneRotationClampsNanInfAndOutOfRangeValues() {
        val cleaned = GlbPoseExtractor.sanitizeBoneRotation(
            BoneRotation(x = Float.NaN, y = 10f, z = Float.NEGATIVE_INFINITY),
        )
        assertEquals(0f, cleaned.x, 1e-6f)
        assertEquals(2.35f, cleaned.y, 1e-6f)
        assertEquals(0f, cleaned.z, 1e-6f)

        val cleanedNeg = GlbPoseExtractor.sanitizeBoneRotation(BoneRotation(x = -9.9f, y = Float.POSITIVE_INFINITY, z = 0.4f))
        assertEquals(-2.35f, cleanedNeg.x, 1e-6f)
        assertEquals(0f, cleanedNeg.y, 1e-6f)
        assertEquals(0.4f, cleanedNeg.z, 1e-6f)
    }

    @Test
    fun sanitizeMorphsClampsRangeAndDropsInvalidEntries() {
        val cleaned = GlbPoseExtractor.sanitizeMorphs(
            mapOf(
                " smile " to 1.8f,
                "blink" to -0.3f,
                "bad_nan" to Float.NaN,
                "bad_inf" to Float.POSITIVE_INFINITY,
                "   " to 0.5f,
                "neutral" to 0.42f,
            ),
        )
        assertEquals(3, cleaned.size)
        assertEquals(1f, cleaned["smile"]!!, 1e-6f)
        assertEquals(0f, cleaned["blink"]!!, 1e-6f)
        assertEquals(0.42f, cleaned["neutral"]!!, 1e-6f)
    }

    @Test
    fun rejectsGlbWithoutAnimationsWithClearSpanishError() {
        val glb = buildGlbWithBin(
            """{"asset":{"version":"2.0"},"nodes":[{"name":"Hips"}]}""",
            ByteArray(8),
        )
        val result = GlbPoseExtractor.extractPoseFromBytes(glb, poseName = "test")
        assertFalse(result.ok)
        assertTrue(result.error.contains("animations[]", ignoreCase = true))
    }

    @Test
    fun returnsAnimationSummariesWhenRequestedAnimationIsMissing() {
        val bin = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0f); putFloat(1.5f)
            putFloat(0f); putFloat(0f); putFloat(0f); putFloat(1f)
        }.array()
        val json = """
            {
              "asset": {"version": "2.0"},
              "nodes": [{"name": "mixamorigRightArm"}],
              "bufferViews": [
                {"buffer": 0, "byteOffset": 0, "byteLength": 8},
                {"buffer": 0, "byteOffset": 8, "byteLength": 16}
              ],
              "accessors": [
                {"bufferView": 0, "componentType": 5126, "count": 2, "type": "SCALAR"},
                {"bufferView": 1, "componentType": 5126, "count": 1, "type": "VEC4"}
              ],
              "animations": [
                {
                  "name": "IdleBreathing",
                  "samplers": [{"input": 0, "output": 1}],
                  "channels": [{"sampler": 0, "target": {"node": 0, "path": "rotation"}}]
                }
              ]
            }
        """.trimIndent()
        val result = GlbPoseExtractor.extractPoseFromBytes(
            rawBytes = buildGlbWithBin(json, bin),
            poseName = "inexistente",
            animationName = "Backflip",
        )
        assertFalse(result.ok)
        assertEquals(1, result.animations.size)
        assertEquals("IdleBreathing", result.animations[0].name)
        assertEquals(1.5f, result.animations[0].durationSec, 1e-3f)
        assertEquals(1, result.animations[0].rotationChannels)
    }

    @Test
    fun rejectsDracoCompressedGlbBeforeParsingBinaryChunk() {
        val glb = buildGlbWithBin(
            """{"asset":{"version":"2.0"},"extensionsRequired":["KHR_draco_mesh_compression"]}""",
            ByteArray(8),
        )
        val result = GlbPoseExtractor.extractPoseFromBytes(glb, poseName = "draco_pose")
        assertFalse(result.ok)
        assertTrue(result.error.contains("KHR_draco_mesh_compression"))
    }

    private fun buildGlbWithBin(json: String, bin: ByteArray): ByteArray {
        val rawJson = json.toByteArray(Charsets.UTF_8)
        val jsonPad = (4 - (rawJson.size % 4)) % 4
        val jsonLen = rawJson.size + jsonPad

        val binPad = (4 - (bin.size % 4)) % 4
        val binLen = bin.size + binPad

        val total = 12 + 8 + jsonLen + 8 + binLen
        val out = ByteArrayOutputStream(total)
        fun writeLeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        // Header: magic "glTF", version 2, total length
        writeLeInt(0x46546C67)
        writeLeInt(2)
        writeLeInt(total)
        // JSON chunk
        writeLeInt(jsonLen)
        writeLeInt(0x4E4F534A)
        out.write(rawJson)
        repeat(jsonPad) { out.write(' '.code) }
        // BIN chunk
        writeLeInt(binLen)
        writeLeInt(0x004E4942)
        out.write(bin)
        repeat(binPad) { out.write(0) }
        return out.toByteArray()
    }
}
