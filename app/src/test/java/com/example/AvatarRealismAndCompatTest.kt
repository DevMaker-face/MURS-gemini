package com.example

import com.example.capabilities.avatars.AvatarGlbInfo
import com.example.capabilities.avatars.AvatarGlbInspector
import com.example.capabilities.avatars.AvatarQualityScorer
import com.example.capabilities.avatars.AvatarRealismTier
import com.example.capabilities.avatars.BoneMapper
import com.example.capabilities.avatars.CatalogModel
import com.example.capabilities.avatars.CatalogTile
import com.example.capabilities.avatars.ValidVrmCatalog
import com.example.capabilities.avatars.extractAvatarModelBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AvatarRealismAndCompatTest {

    @Test
    fun zipExtractionReturnsInnerVrmAndEnforcesMaxSize() {
        val fakeVrm = buildMinimalGlb("""{"asset":{"version":"2.0"}}""")
        val zipBytes = zipOf(
            "LICENSE.md" to "MIT License".toByteArray(),
            "model/rocketbox_female.vrm" to fakeVrm,
        )

        val extracted = extractAvatarModelBytes(zipBytes, maxBytes = 1024 * 1024)
        assertTrue(extracted.isSuccess)
        assertArrayEquals(fakeVrm, extracted.getOrThrow())

        // Si el modelo extraído supera el tope, falla limpio en vez de pasar el ZIP crudo
        val tooSmall = extractAvatarModelBytes(zipBytes, maxBytes = 16)
        assertTrue(tooSmall.isFailure)

        // Si el ZIP no trae .vrm ni .glb, falla limpio
        val emptyZip = zipOf("README.txt" to "nada".toByteArray())
        assertTrue(extractAvatarModelBytes(emptyZip).isFailure)
    }

    @Test
    fun boneMapperSupportsMicrosoftRocketboxBip01AndFingers() {
        val bip01Joints = listOf(
            "Bip01 Pelvis",
            "Bip01 Spine",
            "Bip01 Spine1",
            "Bip01 Spine2",
            "Bip01 Neck",
            "Bip01 Head",
            "Bip01 L Clavicle",
            "Bip01 R Clavicle",
            "Bip01 L UpperArm",
            "Bip01 R UpperArm",
            "Bip01 L Forearm",
            "Bip01 R Forearm",
            "Bip01 L Hand",
            "Bip01 R Hand",
            "Bip01 L Thigh",
            "Bip01 R Thigh",
            "Bip01 L Calf",
            "Bip01 R Calf",
            "Bip01 L Foot",
            "Bip01 R Foot",
            "Bip01 L Toe0",
            "Bip01 R Toe0",
            "Bip01 L Finger0",
            "Bip01 L Finger01",
            "Bip01 R Finger42",
        )
        val mapped = BoneMapper.mapToMur(bip01Joints)
        assertEquals("Bip01 Pelvis", mapped["Hips"])
        assertEquals("Bip01 L UpperArm", mapped["LeftArm"])
        assertEquals("Bip01 R Forearm", mapped["RightForeArm"])
        assertEquals("Bip01 L Thigh", mapped["LeftUpLeg"])
        assertEquals("Bip01 R Calf", mapped["RightLeg"])
        assertEquals("Bip01 L Toe0", mapped["LeftToeBase"])
        assertEquals("Bip01 L Finger0", mapped["LeftHandThumb1"])
        assertEquals("Bip01 L Finger01", mapped["LeftHandThumb2"])
        assertEquals("Bip01 R Finger42", mapped["RightHandPinky3"])
        // 20 de 22 huesos centrales (solo faltan ojos como huesos)
        assertTrue(BoneMapper.coverage(bip01Joints) >= 0.90)
    }

    @Test
    fun glbInspectorRejectsRequiredDracoAndKtx2Extensions() {
        val dracoGlb = buildMinimalGlb(
            """{"asset":{"version":"2.0"},"extensionsRequired":["KHR_draco_mesh_compression"]}""",
        )
        val dracoInfo = AvatarGlbInspector.inspect(dracoGlb)
        assertFalse(dracoInfo.ok)
        assertTrue(dracoInfo.error.contains("KHR_draco_mesh_compression"))

        val meshoptGlb = buildMinimalGlb(
            """{"asset":{"version":"2.0"},"extensionsRequired":["EXT_meshopt_compression","KHR_texture_basisu"]}""",
        )
        val meshoptInfo = AvatarGlbInspector.inspect(meshoptGlb)
        assertFalse(meshoptInfo.ok)
        assertTrue(meshoptInfo.error.contains("EXT_meshopt_compression"))
    }

    @Test
    fun glbInspectorExtractsVrm1ExpressionsAndScoresRealismAboveVoxel() {
        val realisticTile = CatalogTile(
            slug = "rocketbox-business-female",
            name = "Rocketbox Business Female",
            triangles = 14_200,
            lipsync = true,
            blink = true,
            emotions = true,
        )
        val voxelTile = CatalogTile(
            slug = "voxel-hero-01",
            name = "Voxel Hero 01",
            triangles = 1_800,
            lipsync = false,
            blink = false,
            emotions = false,
        )

        val realScore = AvatarQualityScorer.scoreTile(realisticTile, "rocketbox")
        val voxelScore = AvatarQualityScorer.scoreTile(voxelTile, "100-avatars-voxel")
        assertEquals(AvatarRealismTier.REALISTIC_HIGH, realScore.tier)
        assertTrue(realScore.score > voxelScore.score + 40)

        // Un modelo de 32 MB NO se bloquea: recibe aviso de memoria manteniendo tope de 48 MB
        val heavyRealisticModel = CatalogModel(
            name = "VALID Realistic Woman",
            slug = "valid-woman",
            pageUrl = "https://example.com/valid-woman",
            downloadUrl = "https://example.com/valid-woman.vrm",
            viewerUrl = null,
            license = "CC BY 4.0",
            triangles = 28_000,
            bones = 68,
            sizeMb = 32.0,
            expressions = "ARKit 52, lipsync, blink, emotions",
            collection = "valid",
            format = "VRM 1.0",
        )
        val heavyScore = AvatarQualityScorer.scoreCatalogModel(heavyRealisticModel)
        assertEquals(AvatarRealismTier.REALISTIC_HIGH, heavyScore.tier)
        assertNotNull(heavyScore.memoryWarning)
        assertTrue(heavyScore.memoryWarning!!.contains("48 MB"))

        val vrmJson = """
            {
              "asset": {"version": "2.0", "generator": "VALID-VRM-Exporter"},
              "extensionsUsed": ["VRMC_vrm"],
              "extensions": {
                "VRMC_vrm": {
                  "specVersion": "1.0",
                  "expressions": {
                    "preset": {"aa": {}, "ih": {}, "ou": {}, "ee": {}, "oh": {}, "blink": {}, "happy": {}}
                  }
                }
              },
              "meshes": [{"primitives": [{"targets": [{}, {}, {}, {}, {}, {}]}]}]
            }
        """.trimIndent()
        val info = AvatarGlbInspector.inspect(buildMinimalGlb(vrmJson))
        assertTrue(info.ok)
        assertTrue(info.vrm)
        assertEquals("1.0", info.vrmSpecVersion)
        assertTrue(info.morphTargetNames.contains("happy"))
        assertTrue(info.morphTargetNames.contains("blink"))
    }

    @Test
    fun githubValidCatalogParserSkipsFilesOver48Mb() {
        val sampleJson = """
            [
              {"name":"valid_human_01.vrm","type":"file","size":14000000,"download_url":"https://raw.githubusercontent.com/TLTMedia/valid-vrm-avatars/main/valid_human_01.vrm"},
              {"name":"too_huge.vrm","type":"file","size":60000000,"download_url":"https://raw.githubusercontent.com/TLTMedia/valid-vrm-avatars/main/too_huge.vrm"},
              {"name":"README.md","type":"file","size":2000,"download_url":"https://raw.githubusercontent.com/TLTMedia/valid-vrm-avatars/main/README.md"}
            ]
        """.trimIndent()
        val parsed = ValidVrmCatalog.parseGithubVrmEntries(sampleJson)
        assertEquals(1, parsed.size)
        assertEquals("valid human 01", parsed[0].name)
        assertEquals(AvatarRealismTier.REALISTIC_HIGH, parsed[0].realismTier)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun buildMinimalGlb(jsonText: String): ByteArray {
        var jsonBytes = jsonText.toByteArray(Charsets.UTF_8)
        val pad = (4 - (jsonBytes.size % 4)) % 4
        if (pad > 0) jsonBytes += ByteArray(pad) { 0x20 }
        val totalLen = 12 + 8 + jsonBytes.size
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x46546C67) // "glTF"
        buf.putInt(2)
        buf.putInt(totalLen)
        buf.putInt(jsonBytes.size)
        buf.putInt(0x4E4F534A) // "JSON"
        buf.put(jsonBytes)
        return buf.array()
    }
}
