package com.example.capabilities.avatars

import com.example.domain.BodyPose
import com.example.domain.BoneRotation
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

data class GlbAnimationSummary(
    val index: Int,
    val name: String,
    val durationSec: Float,
    val rotationChannels: Int,
)

data class GlbPoseExtractionResult(
    val ok: Boolean,
    val error: String = "",
    val pose: BodyPose? = null,
    val animations: List<GlbAnimationSummary> = emptyList(),
    val selectedAnimation: String = "",
    val mappedBones: List<String> = emptyList(),
    val unmappedBones: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * Extractor puro (sin Android ni Filament) de poses reales desde archivos GLB/VRM:
 * lee el chunk JSON y el chunk BIN, decodifica canales `rotation` (cuaterniones VEC4 float32),
 * traduce los nombres de huesos vía [BoneMapper] y los convierte a radianes XYZ acotados
 * compatibles con [BodyPose] y `MurFilamentRenderer`.
 */
object GlbPoseExtractor {

    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942 // "BIN\0"
    private const val FLOAT_COMPONENT_TYPE = 5126
    private const val MAX_SAFE_RADIANS = 2.35f // ~135°, evita giros antinaturales
    private const val MIN_MOTION_RADIANS = 0.025f

    /** Limita y sanea un [BoneRotation] para evitar NaN, Inf o torsiones imposibles. */
    fun sanitizeBoneRotation(rot: BoneRotation, maxRad: Float = MAX_SAFE_RADIANS): BoneRotation {
        fun safe(v: Float): Float = if (v.isFinite()) v.coerceIn(-maxRad, maxRad) else 0f
        return BoneRotation(x = safe(rot.x), y = safe(rot.y), z = safe(rot.z))
    }

    fun sanitizeBones(bones: Map<String, BoneRotation>): Map<String, BoneRotation> =
        bones.mapNotNull { (k, v) ->
            val key = k.trim()
            if (key.isEmpty()) null else key to sanitizeBoneRotation(v)
        }.toMap()

    fun sanitizeMorphs(morphs: Map<String, Float>): Map<String, Float> =
        morphs.mapNotNull { (k, v) ->
            val key = k.trim()
            if (key.isEmpty() || !v.isFinite()) null else key to v.coerceIn(0f, 1f)
        }.toMap()

    fun extractPoseFromBytes(
        rawBytes: ByteArray,
        poseName: String,
        animationName: String? = null,
        animationIndex: Int? = null,
        sampleRatio: Float = 0.5f,
    ): GlbPoseExtractionResult {
        val modelBytes = extractAvatarModelBytes(rawBytes).getOrElse { err ->
            return GlbPoseExtractionResult(false, error = err.message ?: "ZIP inválido.")
        }
        val inspected = AvatarGlbInspector.inspect(modelBytes)
        if (!inspected.ok) {
            return GlbPoseExtractionResult(false, error = inspected.error)
        }
        if (modelBytes.size < 20 || leInt(modelBytes, 0) != GLB_MAGIC || leInt(modelBytes, 16) != CHUNK_JSON) {
            return GlbPoseExtractionResult(false, error = "El archivo no es un contenedor GLB/VRM válido.")
        }

        val jsonLen = leInt(modelBytes, 12)
        val jsonEnd = 20 + jsonLen
        if (jsonLen <= 0 || jsonEnd > modelBytes.size) {
            return GlbPoseExtractionResult(false, error = "Chunk JSON truncado en el GLB.")
        }

        val root = runCatching {
            JSONObject(String(modelBytes, 20, jsonLen, Charsets.UTF_8))
        }.getOrNull() ?: return GlbPoseExtractionResult(false, error = "No se pudo leer el JSON del GLB.")

        val binSlice = findBinChunk(modelBytes, jsonEnd)
            ?: return GlbPoseExtractionResult(false, error = "El GLB no contiene chunk BIN con datos de animación.")

        val nodes = root.optJSONArray("nodes") ?: JSONArray()
        val animations = root.optJSONArray("animations") ?: JSONArray()
        val accessors = root.optJSONArray("accessors") ?: JSONArray()
        val bufferViews = root.optJSONArray("bufferViews") ?: JSONArray()

        if (animations.length() == 0) {
            return GlbPoseExtractionResult(
                ok = false,
                error = "El archivo no contiene clips de animación (animations[] vacío). Prueba un GLB/VRM animado o ajusta la pose con pose_save.",
            )
        }

        val summaries = buildList {
            for (i in 0 until animations.length()) {
                val anim = animations.optJSONObject(i) ?: continue
                val name = anim.optString("name").ifBlank { "anim_$i" }
                val channels = anim.optJSONArray("channels") ?: JSONArray()
                val samplers = anim.optJSONArray("samplers") ?: JSONArray()
                var rotCount = 0
                var maxTime = 0f
                for (c in 0 until channels.length()) {
                    val ch = channels.optJSONObject(c) ?: continue
                    val target = ch.optJSONObject("target") ?: continue
                    if (target.optString("path") == "rotation") {
                        rotCount++
                        val sIdx = ch.optInt("sampler", -1)
                        val inputAcc = samplers.optJSONObject(sIdx)?.optInt("input", -1) ?: -1
                        val times = readFloatArray(inputAcc, accessors, bufferViews, binSlice, expectedComponents = 1)
                        if (times.isNotEmpty()) {
                            val endT = times.last()
                            if (endT.isFinite() && endT > maxTime) maxTime = endT
                        }
                    }
                }
                add(GlbAnimationSummary(index = i, name = name, durationSec = maxTime, rotationChannels = rotCount))
            }
        }

        val selectedSummary = when {
            !animationName.isNullOrBlank() ->
                summaries.firstOrNull { it.name.equals(animationName.trim(), ignoreCase = true) }
                    ?: summaries.firstOrNull { it.name.contains(animationName.trim(), ignoreCase = true) }
            animationIndex != null -> summaries.firstOrNull { it.index == animationIndex }
            else -> summaries.maxByOrNull { it.rotationChannels }
        } ?: return GlbPoseExtractionResult(
            ok = false,
            error = "No encontré la animación solicitada.",
            animations = summaries,
        )

        val animObj = animations.optJSONObject(selectedSummary.index)
            ?: return GlbPoseExtractionResult(false, error = "Animación inválida en índice ${selectedSummary.index}.")

        val channels = animObj.optJSONArray("channels") ?: JSONArray()
        val samplers = animObj.optJSONArray("samplers") ?: JSONArray()

        val boneRotations = linkedMapOf<String, BoneRotation>()
        val mappedBones = mutableListOf<String>()
        val unmappedBones = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val clampedRatio = sampleRatio.coerceIn(0f, 1f)

        // Construimos mapeo de todos los nombres de nodos que aparecen en canales de rotación
        val candidateJointNames = mutableListOf<String>()
        for (c in 0 until channels.length()) {
            val ch = channels.optJSONObject(c) ?: continue
            val target = ch.optJSONObject("target") ?: continue
            if (target.optString("path") != "rotation") continue
            val nodeIdx = target.optInt("node", -1)
            val nodeName = nodes.optJSONObject(nodeIdx)?.optString("name").orEmpty()
            if (nodeName.isNotBlank()) candidateJointNames += nodeName
        }
        val reverseMap = BoneMapper.mapToMur(candidateJointNames).entries.associate { (mur, joint) -> joint to mur }

        for (c in 0 until channels.length()) {
            val ch = channels.optJSONObject(c) ?: continue
            val target = ch.optJSONObject("target") ?: continue
            if (target.optString("path") != "rotation") continue
            val nodeIdx = target.optInt("node", -1)
            val nodeName = nodes.optJSONObject(nodeIdx)?.optString("name").orEmpty()
            if (nodeName.isBlank()) continue
            val murBone = reverseMap[nodeName] ?: BoneMapper.murBoneFor(nodeName)
            if (murBone == null) {
                if (nodeName !in unmappedBones) unmappedBones += nodeName
                continue
            }

            val sIdx = ch.optInt("sampler", -1)
            val sampler = samplers.optJSONObject(sIdx) ?: continue
            val times = readFloatArray(sampler.optInt("input", -1), accessors, bufferViews, binSlice, expectedComponents = 1)
            val quats = readFloatArray(sampler.optInt("output", -1), accessors, bufferViews, binSlice, expectedComponents = 4)
            if (quats.size < 4) continue

            val frameCount = quats.size / 4
            val frameIdx = if (times.size == frameCount && frameCount > 1) {
                val targetTime = times.first() + (times.last() - times.first()) * clampedRatio
                times.indices.minByOrNull { abs(times[it] - targetTime) } ?: 0
            } else {
                ((frameCount - 1) * clampedRatio).toInt().coerceIn(0, frameCount - 1)
            }

            val base = frameIdx * 4
            val euler = quaternionToEulerXyzRadians(quats[base], quats[base + 1], quats[base + 2], quats[base + 3])
            val safeRot = sanitizeBoneRotation(euler)
            if (abs(safeRot.x) < MIN_MOTION_RADIANS && abs(safeRot.y) < MIN_MOTION_RADIANS && abs(safeRot.z) < MIN_MOTION_RADIANS) {
                continue
            }
            boneRotations[murBone] = safeRot
            if (murBone !in mappedBones) mappedBones += murBone
        }

        if (boneRotations.isEmpty()) {
            return GlbPoseExtractionResult(
                ok = false,
                error = "La animación \"${selectedSummary.name}\" no produjo rotaciones compatibles con el esqueleto de MUR.",
                animations = summaries,
                selectedAnimation = selectedSummary.name,
                unmappedBones = unmappedBones.take(16),
            )
        }

        if (unmappedBones.isNotEmpty()) {
            warnings += "Se omitieron ${unmappedBones.size} huesos sin correspondencia en MUR."
        }
        val cleanName = poseName.trim().lowercase().replace(" ", "_").ifBlank {
            selectedSummary.name.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "pose_importada" }
        }

        return GlbPoseExtractionResult(
            ok = true,
            pose = BodyPose(
                name = cleanName,
                bones = boneRotations,
                morphs = emptyMap(),
                ajustes = warnings,
            ),
            animations = summaries,
            selectedAnimation = selectedSummary.name,
            mappedBones = mappedBones,
            unmappedBones = unmappedBones.take(16),
            warnings = warnings,
        )
    }

    /** Convierte cuaternión unitario glTF (x, y, z, w) a ángulos Euler XYZ en radianes. */
    internal fun quaternionToEulerXyzRadians(qx: Float, qy: Float, qz: Float, qw: Float): BoneRotation {
        val norm = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (!norm.isFinite() || norm < 1e-6f) return BoneRotation()
        val x = qx / norm
        val y = qy / norm
        val z = qz / norm
        val w = qw / norm

        val sinrCosp = 2f * (w * x + y * z)
        val cosrCosp = 1f - 2f * (x * x + y * y)
        val rollX = atan2(sinrCosp, cosrCosp)

        val sinp = 2f * (w * y - z * x)
        val pitchY = if (abs(sinp) >= 1f) {
            (if (sinp >= 0f) PI / 2.0 else -PI / 2.0).toFloat()
        } else {
            asin(sinp)
        }

        val sinyCosp = 2f * (w * z + x * y)
        val cosyCosp = 1f - 2f * (y * y + z * z)
        val yawZ = atan2(sinyCosp, cosyCosp)

        return BoneRotation(x = rollX, y = pitchY, z = yawZ)
    }

    private fun findBinChunk(bytes: ByteArray, startOffset: Int): ByteArray? {
        var offset = startOffset
        while (offset + 8 <= bytes.size) {
            val len = leInt(bytes, offset)
            val type = leInt(bytes, offset + 4)
            val dataStart = offset + 8
            if (len < 0 || dataStart + len > bytes.size) return null
            if (type == CHUNK_BIN) {
                return bytes.copyOfRange(dataStart, dataStart + len)
            }
            offset = dataStart + len
        }
        return null
    }

    private fun readFloatArray(
        accessorIdx: Int,
        accessors: JSONArray,
        bufferViews: JSONArray,
        bin: ByteArray,
        expectedComponents: Int,
    ): FloatArray {
        if (accessorIdx < 0 || accessorIdx >= accessors.length()) return FloatArray(0)
        val acc = accessors.optJSONObject(accessorIdx) ?: return FloatArray(0)
        if (acc.optInt("componentType", -1) != FLOAT_COMPONENT_TYPE) return FloatArray(0)
        val type = acc.optString("type")
        val components = when (type) {
            "SCALAR" -> 1
            "VEC3" -> 3
            "VEC4" -> 4
            else -> return FloatArray(0)
        }
        if (components != expectedComponents) return FloatArray(0)
        val count = acc.optInt("count", 0)
        if (count <= 0) return FloatArray(0)
        val bvIdx = acc.optInt("bufferView", -1)
        if (bvIdx < 0 || bvIdx >= bufferViews.length()) return FloatArray(0)
        val bv = bufferViews.optJSONObject(bvIdx) ?: return FloatArray(0)
        val bvOffset = bv.optInt("byteOffset", 0)
        val accOffset = acc.optInt("byteOffset", 0)
        val byteStride = bv.optInt("byteStride", 0).takeIf { it > 0 } ?: (components * 4)
        val start = bvOffset + accOffset
        if (start < 0 || start + (count - 1) * byteStride + components * 4 > bin.size) return FloatArray(0)

        val buf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(count * components)
        for (i in 0 until count) {
            val base = start + i * byteStride
            for (c in 0 until components) {
                out[i * components + c] = buf.getFloat(base + c * 4)
            }
        }
        return out
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
