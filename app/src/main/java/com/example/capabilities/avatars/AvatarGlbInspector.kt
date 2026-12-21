package com.example.capabilities.avatars

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Lo que el inspector encontró dentro de un GLB candidato a avatar. */
data class AvatarGlbInfo(
    val ok: Boolean,
    val error: String = "",
    val hasSkeleton: Boolean = false,
    val jointNames: List<String> = emptyList(),
    val meshCount: Int = 0,
    val morphTargetCount: Int = 0,
    val animationCount: Int = 0,
    val generator: String = "",
    /** VRM es GLB + extensiones (VRM / VRMC_vrm): se acepta como formato. */
    val vrm: Boolean = false,
    /** Versión VRM declarada ("0" / "1.0"); vacío en un GLB normal. */
    val vrmSpecVersion: String = "",
    /** Frente geométrico inferido: +1 = +Z, -1 = -Z, 0 = sin evidencia o en conflicto. */
    val frontSign: Int = 0,
    /** La geometría contradice la convención del archivo o el lado izquierdo/derecho. */
    val orientationConflict: Boolean = false,
    /** Giro en Y sugerido para que MUR muestre la cara (0 o 180). */
    val suggestedYawDegrees: Float = 0f,
    /** El esqueleto necesita calibración guiada antes de fiarse de las poses. */
    val needsTraining: Boolean = false,
    /** Explicación corta para el prompt de MUR (por qué se sugiere el giro). */
    val orientationReason: String = "",
    /** Nombres de morph targets / expresiones detectadas para evaluar expresividad facial. */
    val morphTargetNames: List<String> = emptyList(),
    /** Extensiones opcionales no decodificadas por Filament (solo aviso, no bloquean). */
    val unsupportedExtensionsUsed: List<String> = emptyList(),
    /** Mapeo huesoDeMUR -> nombreDeNodo leído desde VRM/VRMC_vrm humanoid.humanBones. */
    val vrmMurBoneToNodeName: Map<String, String> = emptyMap(),
    /** Mapeo inverso nombreDeNodo -> huesoDeMUR para BoneMapper. */
    val vrmNodeBoneOverrides: Map<String, String> = emptyMap(),
)

/** Receta de expresión VRM (0.x blendShapeMaster / 1.0 VRMC_vrm.expressions). */
data class VrmExpressionBind(
    val canonicalName: String,
    val meshIndex: Int,
    val morphIndex: Int,
    val weightScale: Float = 1f,
)

/** Metadatos faciales y de articulaciones leídos del chunk JSON del GLB/VRM. */
data class AvatarMorphMetadata(
    val meshTargetNames: Map<Int, List<String>> = emptyMap(),
    val primitiveTargetNames: Map<Pair<Int, Int>, List<String>> = emptyMap(),
    val nodeNameToMeshIndex: Map<String, Int> = emptyMap(),
    val meshNameToIndex: Map<String, Int> = emptyMap(),
    val meshPrimitiveTargetCounts: Map<Int, List<Int>> = emptyMap(),
    val vrmExpressionBinds: List<VrmExpressionBind> = emptyList(),
    val lookAtType: String = "",
    val jointNodeNames: Set<String> = emptySet(),
)

/** Resultado interno de la inferencia de orientación (puro, sin Android). */
private data class OrientationEvidence(
    val vrmSpecVersion: String,
    val frontSign: Int,
    val conflict: Boolean,
    val suggestedYawDegrees: Float,
    val needsTraining: Boolean,
    val reason: String,
)

/**
 * Inspecciona un GLB antes de aceptarlo como avatar de MUR (Fase avatares):
 * valida el contenedor binario glTF, extrae el esqueleto (nombres de huesos
 * del skin), mallas, morph targets y animaciones. Puro: se puede probar con
 * GLB sintéticos, sin teléfono ni Filament.
 */
object AvatarGlbInspector {

    private const val GLB_MAGIC = 0x46546C67 // "glTF" en little-endian
    private const val CHUNK_TYPE_JSON = 0x4E4F534A // "JSON"
    private const val MAX_JOINT_NAMES = 256
    private val UNSUPPORTED_EXTENSIONS = setOf(
        "KHR_draco_mesh_compression",
        "KHR_texture_basisu",
        "EXT_meshopt_compression",
    )

    fun inspect(bytes: ByteArray): AvatarGlbInfo {
        if (bytes.size < 20) {
            return AvatarGlbInfo(false, error = "El archivo es demasiado pequeño para ser un GLB.")
        }
        if (leInt(bytes, 0) != GLB_MAGIC) {
            return AvatarGlbInfo(false, error = "No es un GLB válido: falta la cabecera glTF.")
        }
        val version = leInt(bytes, 4)
        if (version !in 1..2) {
            return AvatarGlbInfo(false, error = "Versión de glTF no soportada: $version (se acepta 1 o 2).")
        }
        if (leInt(bytes, 16) != CHUNK_TYPE_JSON) {
            return AvatarGlbInfo(false, error = "El GLB no empieza con un chunk JSON legible.")
        }
        val chunkLength = leInt(bytes, 12)
        if (chunkLength <= 0 || 20 + chunkLength > bytes.size) {
            return AvatarGlbInfo(false, error = "El chunk JSON del GLB está truncado.")
        }
        val jsonText = String(bytes, 20, chunkLength, Charsets.UTF_8)
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return AvatarGlbInfo(false, error = "No pude leer el JSON del GLB (archivo dañado?).")

        val generator = root.optJSONObject("asset")?.optString("generator").orEmpty()
        val meshes = root.optJSONArray("meshes")
        val animations = root.optJSONArray("animations")
        val nodes = root.optJSONArray("nodes")

        val unsupportedRequired = jsonStringList(root.optJSONArray("extensionsRequired"))
            .filter { it in UNSUPPORTED_EXTENSIONS }
        if (unsupportedRequired.isNotEmpty()) {
            return AvatarGlbInfo(
                ok = false,
                error = "Formato comprimido no compatible con Filament (${unsupportedRequired.joinToString()}). Usa un GLB/VRM sin Draco, KTX2 ni meshopt.",
            )
        }
        val unsupportedUsed = jsonStringList(root.optJSONArray("extensionsUsed"))
            .filter { it in UNSUPPORTED_EXTENSIONS }

        var morphTargets = 0
        val morphNames = linkedSetOf<String>()
        if (meshes != null) {
            for (m in 0 until meshes.length()) {
                val meshObj = meshes.optJSONObject(m) ?: continue
                val meshTargetNames = meshObj.optJSONObject("extras")?.optJSONArray("targetNames")
                if (meshTargetNames != null) {
                    for (t in 0 until meshTargetNames.length()) {
                        meshTargetNames.optString(t).takeIf { it.isNotBlank() }?.let { morphNames += it }
                    }
                }
                val prims = meshObj.optJSONArray("primitives") ?: continue
                for (p in 0 until prims.length()) {
                    val primObj = prims.optJSONObject(p) ?: continue
                    val targets = primObj.optJSONArray("targets")
                    if (targets != null && targets.length() > morphTargets) morphTargets = targets.length()
                    val primNames = primObj.optJSONObject("extras")?.optJSONArray("targetNames")
                    if (primNames != null) {
                        for (t in 0 until primNames.length()) {
                            primNames.optString(t).takeIf { it.isNotBlank() }?.let { morphNames += it }
                        }
                    }
                }
            }
        }
        extractVrmExpressionNames(root, morphNames)

        // Esqueleto: el primer skin define los huesos (joints → nombres de nodos).
        val skins = root.optJSONArray("skins")
        var hasSkeleton = false
        val jointNames = mutableListOf<String>()
        if (skins != null && skins.length() > 0 && nodes != null) {
            val joints = skins.optJSONObject(0)?.optJSONArray("joints")
            if (joints != null && joints.length() > 0) {
                hasSkeleton = true
                for (j in 0 until minOf(joints.length(), MAX_JOINT_NAMES)) {
                    val nodeIndex = joints.optInt(j, -1)
                    if (nodeIndex < 0 || nodeIndex >= nodes.length()) continue
                    val name = nodes.optJSONObject(nodeIndex)?.optString("name").orEmpty()
                    if (name.isNotBlank()) jointNames += name
                }
            }
        }

        val vrm = detectsVrm(root)
        val vrmNodeIndexToMur = if (vrm) extractVrmHumanoidNodeMap(root) else emptyMap()
        val vrmMurToNodeName = LinkedHashMap<String, String>()
        val vrmNodeOverrides = LinkedHashMap<String, String>()
        if (nodes != null && vrmNodeIndexToMur.isNotEmpty()) {
            for ((nodeIdx, murBone) in vrmNodeIndexToMur) {
                val nodeName = nodes.optJSONObject(nodeIdx)?.optString("name").orEmpty()
                if (nodeName.isNotBlank()) {
                    vrmMurToNodeName.putIfAbsent(murBone, nodeName)
                    vrmNodeOverrides.putIfAbsent(nodeName, murBone)
                }
            }
        }
        // Orientación (Fase calibración): se lee del propio GLB para no depender
        // de nombres de huesos ni de Filament. Es una SUGERENCIA: la corrección
        // persistida del usuario (AvatarOrientation) sigue mandando.
        val evidence = if (vrm || hasSkeleton) {
            inferOrientation(root, nodes, hasSkeleton, jointNames, vrmNodeIndexToMur, vrmNodeOverrides)
        } else null

        return AvatarGlbInfo(
            ok = true,
            hasSkeleton = hasSkeleton,
            jointNames = jointNames,
            meshCount = meshes?.length() ?: 0,
            morphTargetCount = morphTargets,
            animationCount = animations?.length() ?: 0,
            generator = generator.take(80),
            vrm = vrm,
            vrmSpecVersion = evidence?.vrmSpecVersion.orEmpty(),
            frontSign = evidence?.frontSign ?: 0,
            orientationConflict = evidence?.conflict ?: false,
            suggestedYawDegrees = evidence?.suggestedYawDegrees ?: 0f,
            needsTraining = evidence?.needsTraining ?: false,
            orientationReason = evidence?.reason.orEmpty(),
            morphTargetNames = morphNames.toList(),
            unsupportedExtensionsUsed = unsupportedUsed,
            vrmMurBoneToNodeName = vrmMurToNodeName,
            vrmNodeBoneOverrides = vrmNodeOverrides,
        )
    }

    /** Lee la tabla `humanoid.humanBones` (VRM 0.x o VRM 1.0) → mapa huesoDeMUR -> nombreDeNodo. */
    fun extractVrmHumanoidBoneMap(bytes: ByteArray): Map<String, String> {
        val root = parseGlbJsonRoot(bytes) ?: return emptyMap()
        val nodes = root.optJSONArray("nodes") ?: return emptyMap()
        val nodeMap = extractVrmHumanoidNodeMap(root)
        if (nodeMap.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(nodeMap.size)
        for ((nodeIdx, murBone) in nodeMap) {
            val nodeName = nodes.optJSONObject(nodeIdx)?.optString("name").orEmpty()
            if (nodeName.isNotBlank()) out.putIfAbsent(murBone, nodeName)
        }
        return out
    }

    /**
     * Extrae todas las recetas de morph targets y expresiones VRM (0.x / 1.0) del
     * GLB para que Filament no dependa solo de `getMorphTargetNames` (que puede
     * devolver null o nombres propietarios cuando no hay `extras.targetNames`).
     */
    fun extractMorphMetadata(bytes: ByteArray): AvatarMorphMetadata {
        val root = parseGlbJsonRoot(bytes) ?: return AvatarMorphMetadata()
        val meshes = root.optJSONArray("meshes")
        val nodes = root.optJSONArray("nodes")
        val skins = root.optJSONArray("skins")

        val meshTargetNames = LinkedHashMap<Int, List<String>>()
        val primitiveTargetNames = LinkedHashMap<Pair<Int, Int>, List<String>>()
        val meshNameToIndex = LinkedHashMap<String, Int>()
        val meshPrimitiveTargetCounts = LinkedHashMap<Int, List<Int>>()

        if (meshes != null) {
            for (m in 0 until meshes.length()) {
                val meshObj = meshes.optJSONObject(m) ?: continue
                val meshName = meshObj.optString("name").trim()
                if (meshName.isNotEmpty()) meshNameToIndex.putIfAbsent(meshName, m)

                val mNames = jsonStringListAllowBlank(meshObj.optJSONObject("extras")?.optJSONArray("targetNames"))
                if (mNames.isNotEmpty()) meshTargetNames[m] = mNames

                val prims = meshObj.optJSONArray("primitives") ?: continue
                val counts = ArrayList<Int>(prims.length())
                for (p in 0 until prims.length()) {
                    val primObj = prims.optJSONObject(p) ?: continue
                    val targetCount = primObj.optJSONArray("targets")?.length() ?: 0
                    counts += targetCount
                    val pNames = jsonStringListAllowBlank(primObj.optJSONObject("extras")?.optJSONArray("targetNames"))
                    if (pNames.isNotEmpty()) primitiveTargetNames[m to p] = pNames
                }
                if (counts.isNotEmpty()) meshPrimitiveTargetCounts[m] = counts
            }
        }

        val nodeNameToMeshIndex = LinkedHashMap<String, Int>()
        if (nodes != null) {
            for (n in 0 until nodes.length()) {
                val nodeObj = nodes.optJSONObject(n) ?: continue
                val meshIdx = nodeObj.optInt("mesh", -1)
                val nodeName = nodeObj.optString("name").trim()
                if (meshIdx >= 0 && nodeName.isNotEmpty()) {
                    nodeNameToMeshIndex.putIfAbsent(nodeName, meshIdx)
                }
            }
        }

        val jointNodeNames = LinkedHashSet<String>()
        if (skins != null && nodes != null) {
            for (s in 0 until skins.length()) {
                val joints = skins.optJSONObject(s)?.optJSONArray("joints") ?: continue
                for (j in 0 until joints.length()) {
                    val nodeIdx = joints.optInt(j, -1)
                    val nodeName = nodes.optJSONObject(nodeIdx)?.optString("name")?.trim().orEmpty()
                    if (nodeName.isNotEmpty()) jointNodeNames += nodeName
                }
            }
        }

        val binds = ArrayList<VrmExpressionBind>()
        val extensions = root.optJSONObject("extensions")
        var lookAtType = ""

        // VRM 0.x: extensions.VRM.blendShapeMaster.blendShapeGroups[*].binds[{mesh,index,weight(0..100)}]
        val vrm0 = extensions?.optJSONObject("VRM")
        if (vrm0 != null) {
            val rawLookAt = vrm0.optJSONObject("firstPerson")?.optString("lookAtTypeName").orEmpty().trim().lowercase()
            if (rawLookAt.isNotEmpty()) {
                lookAtType = if ("blend" in rawLookAt) "expression" else "bone"
            }
            val groups = vrm0.optJSONObject("blendShapeMaster")?.optJSONArray("blendShapeGroups")
            if (groups != null) {
                for (i in 0 until groups.length()) {
                    val group = groups.optJSONObject(i) ?: continue
                    val rawKey = group.optString("presetName")
                        .takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
                        ?: group.optString("name")
                    if (rawKey.isBlank()) continue
                    val canonical = AvatarMorphAliases.resolveVrmPreset(rawKey)
                    val groupBinds = group.optJSONArray("binds") ?: continue
                    for (b in 0 until groupBinds.length()) {
                        val bind = groupBinds.optJSONObject(b) ?: continue
                        val meshIdx = bind.optInt("mesh", -1)
                        val morphIdx = bind.optInt("index", -1)
                        if (meshIdx < 0 || morphIdx < 0) continue
                        val rawW = bind.optDouble("weight", 100.0).toFloat()
                        val scale = (rawW / 100f).coerceIn(0f, 1.5f)
                        if (scale > 0.001f) {
                            binds += VrmExpressionBind(
                                canonicalName = canonical,
                                meshIndex = meshIdx,
                                morphIndex = morphIdx,
                                weightScale = scale,
                            )
                        }
                    }
                }
            }
        }

        // VRM 1.0: extensions.VRMC_vrm.expressions.{preset,custom}[name].morphTargetBinds[{node,index,weight(0..1)}]
        val vrm1 = extensions?.optJSONObject("VRMC_vrm")
        if (vrm1 != null) {
            val rawLookAt = vrm1.optJSONObject("lookAt")?.optString("type").orEmpty().trim().lowercase()
            if (rawLookAt.isNotEmpty()) lookAtType = rawLookAt
            val exprRoot = vrm1.optJSONObject("expressions")
            for (sectionName in listOf("preset", "custom")) {
                val section = exprRoot?.optJSONObject(sectionName) ?: continue
                val keys = section.keys()
                while (keys.hasNext()) {
                    val exprKey = keys.next()
                    val exprObj = section.optJSONObject(exprKey) ?: continue
                    val canonical = AvatarMorphAliases.resolveVrmPreset(exprKey)
                    val morphBinds = exprObj.optJSONArray("morphTargetBinds") ?: continue
                    for (b in 0 until morphBinds.length()) {
                        val bind = morphBinds.optJSONObject(b) ?: continue
                        val nodeIdx = bind.optInt("node", -1)
                        val meshIdx = nodes?.optJSONObject(nodeIdx)?.optInt("mesh", -1) ?: -1
                        val morphIdx = bind.optInt("index", -1)
                        if (meshIdx < 0 || morphIdx < 0) continue
                        val weight = bind.optDouble("weight", 1.0).toFloat().coerceIn(0f, 1.5f)
                        if (weight > 0.001f) {
                            binds += VrmExpressionBind(
                                canonicalName = canonical,
                                meshIndex = meshIdx,
                                morphIndex = morphIdx,
                                weightScale = weight,
                            )
                        }
                    }
                }
            }
        }

        return AvatarMorphMetadata(
            meshTargetNames = meshTargetNames,
            primitiveTargetNames = primitiveTargetNames,
            nodeNameToMeshIndex = nodeNameToMeshIndex,
            meshNameToIndex = meshNameToIndex,
            meshPrimitiveTargetCounts = meshPrimitiveTargetCounts,
            vrmExpressionBinds = binds,
            lookAtType = lookAtType,
            jointNodeNames = jointNodeNames,
        )
    }

    private fun parseGlbJsonRoot(bytes: ByteArray): JSONObject? {
        if (bytes.size < 20 || leInt(bytes, 0) != GLB_MAGIC) return null
        val version = leInt(bytes, 4)
        if (version !in 1..2 || leInt(bytes, 16) != CHUNK_TYPE_JSON) return null
        val chunkLength = leInt(bytes, 12)
        if (chunkLength <= 0 || 20 + chunkLength > bytes.size) return null
        return runCatching { JSONObject(String(bytes, 20, chunkLength, Charsets.UTF_8)) }.getOrNull()
    }

    private fun extractVrmHumanoidNodeMap(root: JSONObject): Map<Int, String> {
        val extensions = root.optJSONObject("extensions") ?: return emptyMap()
        val rawPairs = mutableListOf<Pair<String, Int>>()

        // VRM 1.0: extensions.VRMC_vrm.humanoid.humanBones = { "leftUpperArm": { "node": 14 }, ... }
        val vrm1Bones = extensions.optJSONObject("VRMC_vrm")
            ?.optJSONObject("humanoid")
            ?.optJSONObject("humanBones")
        if (vrm1Bones != null) {
            val keys = vrm1Bones.keys()
            while (keys.hasNext()) {
                val boneKey = keys.next()
                val nodeIdx = vrm1Bones.optJSONObject(boneKey)?.optInt("node", -1) ?: -1
                if (nodeIdx >= 0) rawPairs += boneKey to nodeIdx
            }
        }

        // VRM 0.x: extensions.VRM.humanoid.humanBones = [ { "bone": "leftUpperArm", "node": 14 }, ... ]
        val vrm0Bones = extensions.optJSONObject("VRM")
            ?.optJSONObject("humanoid")
            ?.optJSONArray("humanBones")
        if (vrm0Bones != null && rawPairs.isEmpty()) {
            for (i in 0 until vrm0Bones.length()) {
                val entry = vrm0Bones.optJSONObject(i) ?: continue
                val boneKey = entry.optString("bone")
                val nodeIdx = entry.optInt("node", -1)
                if (boneKey.isNotBlank() && nodeIdx >= 0) rawPairs += boneKey to nodeIdx
            }
        }

        if (rawPairs.isEmpty()) return emptyMap()
        val hasUpperChest = rawPairs.any { it.first.equals("upperChest", ignoreCase = true) }
        val result = LinkedHashMap<Int, String>(rawPairs.size)
        for ((rawBone, nodeIdx) in rawPairs) {
            val murBone = if (hasUpperChest && rawBone.equals("chest", ignoreCase = true)) {
                "Spine1"
            } else {
                BoneMapper.murBoneFor(rawBone)
            }
            if (murBone != null) result.putIfAbsent(nodeIdx, murBone)
        }
        return result
    }

    /**
     * Convención declarada del archivo: VRM 0.x mira -Z, VRM 1.0 mira +Z
     * (glTF). Un GLB normal no declara frente: solo se guía por la geometría.
     */
    private fun vrmSpec(root: JSONObject): Pair<String, Int> {
        val extensions = root.optJSONObject("extensions")
        val used = root.optJSONArray("extensionsUsed")
        val usedNames = (0 until (used?.length() ?: 0)).map { used?.optString(it).orEmpty() }
        val hasVrm1 = extensions?.has("VRMC_vrm") == true ||
            usedNames.any { it == "VRMC_vrm" || it.startsWith("VRMC_vrm") }
        if (hasVrm1) {
            val declared = extensions?.optJSONObject("VRMC_vrm")?.optString("specVersion").orEmpty()
            val version = if (declared.startsWith("1")) "1.0" else declared.ifBlank { "1.0" }
            return version to 1
        }
        val hasVrm0 = extensions?.has("VRM") == true || usedNames.any { it == "VRM" }
        if (hasVrm0) return "0" to -1
        return "" to 0
    }

    /**
     * Señales de geometría en el espacio del GLB: en reposo, el brazo izquierdo
     * va hacia +X si el avatar mira +Z (VRM 1.0) y hacia -X si mira -Z (VRM 0.x);
     * los dedos de ambos pies apuntan al frente. Si brazo y dedos se contradicen,
     * lo más probable es un mapeo izquierda/derecha invertido, no un giro.
     */
    private fun inferOrientation(
        root: JSONObject,
        nodes: JSONArray?,
        hasSkeleton: Boolean,
        jointNames: List<String>,
        vrmNodeIndexToMur: Map<Int, String> = emptyMap(),
        vrmNodeOverrides: Map<String, String> = emptyMap(),
    ): OrientationEvidence {
        val (version, specSign) = vrmSpec(root)
        val worldPositions = computeNodeWorldPositions(root, nodes)

        var hipsX: Float? = null
        var leftArmX: Float? = null
        var rightArmX: Float? = null
        var leftForeX: Float? = null
        var rightForeX: Float? = null
        var leftToeZ: Float? = null
        var rightToeZ: Float? = null
        var leftFootZ: Float? = null
        var rightFootZ: Float? = null
        var headZ: Float? = null
        var leftEyeZ: Float? = null
        var rightEyeZ: Float? = null

        if (nodes != null) {
            for (i in 0 until nodes.length()) {
                val node = nodes.optJSONObject(i) ?: continue
                val name = node.optString("name")
                val murBone = vrmNodeIndexToMur[i]
                    ?: name.takeIf { it.isNotBlank() }?.let { BoneMapper.murBoneFor(it) }
                    ?: continue
                val pos = worldPositions[i] ?: localTranslationOf(node) ?: continue
                val x = pos[0]
                val z = pos[2]
                if (!x.isFinite() || !z.isFinite()) continue
                when (murBone) {
                    "Hips" -> if (hipsX == null) hipsX = x
                    "LeftArm" -> if (leftArmX == null) leftArmX = x
                    "RightArm" -> if (rightArmX == null) rightArmX = x
                    "LeftForeArm" -> if (leftForeX == null) leftForeX = x
                    "RightForeArm" -> if (rightForeX == null) rightForeX = x
                    "LeftFoot" -> if (leftFootZ == null) leftFootZ = z
                    "RightFoot" -> if (rightFootZ == null) rightFootZ = z
                    "LeftToeBase" -> if (leftToeZ == null) leftToeZ = z
                    "RightToeBase" -> if (rightToeZ == null) rightToeZ = z
                    "Head" -> if (headZ == null) headZ = z
                    "LeftEye" -> if (leftEyeZ == null) leftEyeZ = z
                    "RightEye" -> if (rightEyeZ == null) rightEyeZ = z
                }
            }
        }
        val originX = hipsX ?: 0f
        // Si Arm está cerca del centro lateral (o pegado al hombro), ForeArm aporta la posición lateral real.
        val rawLeftX = leftArmX?.takeIf { abs(it - originX) >= 0.005f } ?: leftForeX ?: leftArmX
        val rawRightX = rightArmX?.takeIf { abs(it - originX) >= 0.005f } ?: rightForeX ?: rightArmX
        val effLeftX = rawLeftX?.let { it - originX }
        val effRightX = rawRightX?.let { it - originX }

        // La dirección de los dedos se mide respecto al tobillo, no en absoluto:
        // el rig puede estar desplazado dentro del archivo GLB.
        leftToeZ?.let { toe -> leftToeZ = toe - (leftFootZ ?: 0f) }
        rightToeZ?.let { toe -> rightToeZ = toe - (rightFootZ ?: 0f) }

        val eyeForwardZ = if (headZ != null && (leftEyeZ != null || rightEyeZ != null)) {
            val eyes = listOfNotNull(leftEyeZ, rightEyeZ)
            (eyes.sum() / eyes.size) - headZ
        } else null

        val armsOpposite = effLeftX != null && effRightX != null &&
            signOf(effLeftX) != 0 && signOf(effLeftX) == -signOf(effRightX)
        val toesAligned = leftToeZ != null && rightToeZ != null &&
            signOf(leftToeZ) != 0 && signOf(leftToeZ) == signOf(rightToeZ)
        val armSign = pairedSign(effLeftX, effRightX, opposite = true)
        val toeSign = pairedSign(leftToeZ, rightToeZ, opposite = false)
        val eyeSign = signOf(eyeForwardZ)

        val forwardSignals = listOf(armSign, toeSign, eyeSign).filter { it != 0 }
        val signalsDisagree = forwardSignals.distinct().size > 1
        val geometryConflict = (effLeftX != null && effRightX != null && !armsOpposite) ||
            (leftToeZ != null && rightToeZ != null && !toesAligned) ||
            signalsDisagree
        val geomSign = if (geometryConflict) 0 else forwardSignals.firstOrNull() ?: 0
        val specConflict = specSign != 0 && geomSign != 0 && specSign != geomSign

        // El giro corrige "de espaldas": VRM 0.x (-Z) o geometría que mira -Z.
        // Si hay conflicto geométrico local en un VRM 0.x, la convención VRM 0.x
        // sigue requiriendo 180° mientras se ofrece calibración guiada.
        val suggestedYaw = if (geomSign == -1 || (geomSign == 0 && specSign == -1)) 180f else 0f
        val lowCoverage = hasSkeleton && BoneMapper.coverage(jointNames, vrmNodeOverrides) < 0.75
        val conflict = geometryConflict || specConflict
        val reasons = mutableListOf<String>()
        if (specSign == -1) reasons += "VRM 0.x mira -Z"
        if (specSign == 1) reasons += "VRM 1.0 mira +Z"
        if (geomSign != 0) reasons += if (geomSign > 0) "geometría mira +Z" else "geometría mira -Z"
        if (conflict) reasons += "señales de lado/frente contradictorias: enseña los puntos"
        if (lowCoverage) reasons += "esqueleto incompleto para las poses de MUR"

        return OrientationEvidence(
            vrmSpecVersion = version,
            frontSign = geomSign,
            conflict = conflict,
            suggestedYawDegrees = suggestedYaw,
            needsTraining = conflict || lowCoverage,
            reason = reasons.joinToString(". ").let { text ->
                if (text.isBlank()) "" else text.replaceFirstChar { it.uppercase() } + "."
            },
        )
    }

    private fun localTranslationOf(node: JSONObject): FloatArray? {
        val mat = node.optJSONArray("matrix")
        if (mat != null && mat.length() >= 16) {
            return floatArrayOf(
                mat.optDouble(12, 0.0).toFloat(),
                mat.optDouble(13, 0.0).toFloat(),
                mat.optDouble(14, 0.0).toFloat(),
            )
        }
        val t = node.optJSONArray("translation") ?: return null
        if (t.length() < 3) return null
        return floatArrayOf(
            t.optDouble(0, 0.0).toFloat(),
            t.optDouble(1, 0.0).toFloat(),
            t.optDouble(2, 0.0).toFloat(),
        )
    }

    /**
     * Calcula la posición mundial (x, y, z) de cada nodo glTF recorriendo la jerarquía
     * padre→hijo con su matriz `matrix` o TRS (`translation`, `rotation`, `scale`).
     */
    private fun computeNodeWorldPositions(root: JSONObject, nodes: JSONArray?): Map<Int, FloatArray> {
        if (nodes == null || nodes.length() == 0) return emptyMap()
        val n = nodes.length()
        val hasParent = BooleanArray(n)
        for (i in 0 until n) {
            val children = nodes.optJSONObject(i)?.optJSONArray("children") ?: continue
            for (c in 0 until children.length()) {
                val childIdx = children.optInt(c, -1)
                if (childIdx in 0 until n) hasParent[childIdx] = true
            }
        }
        val roots = linkedSetOf<Int>()
        val scenes = root.optJSONArray("scenes")
        val sceneIdx = root.optInt("scene", 0)
        val sceneNodes = scenes?.optJSONObject(sceneIdx)?.optJSONArray("nodes")
        if (sceneNodes != null) {
            for (i in 0 until sceneNodes.length()) {
                val idx = sceneNodes.optInt(i, -1)
                if (idx in 0 until n) roots += idx
            }
        }
        for (i in 0 until n) {
            if (!hasParent[i]) roots += i
        }

        val worldPos = HashMap<Int, FloatArray>(n)
        val visited = BooleanArray(n)
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )

        fun dfs(idx: Int, parentMat: FloatArray) {
            if (idx !in 0 until n || visited[idx]) return
            visited[idx] = true
            val node = nodes.optJSONObject(idx) ?: return
            val local = nodeLocalMatrix(node)
            val world = mulMat4(parentMat, local)
            worldPos[idx] = floatArrayOf(world[12], world[13], world[14])
            val children = node.optJSONArray("children") ?: return
            for (c in 0 until children.length()) {
                val childIdx = children.optInt(c, -1)
                if (childIdx in 0 until n) dfs(childIdx, world)
            }
        }

        for (r in roots) {
            dfs(r, identity)
        }
        return worldPos
    }

    private fun nodeLocalMatrix(node: JSONObject): FloatArray {
        val matArr = node.optJSONArray("matrix")
        if (matArr != null && matArr.length() >= 16) {
            return FloatArray(16) { i -> matArr.optDouble(i, if (i % 5 == 0) 1.0 else 0.0).toFloat() }
        }
        val t = node.optJSONArray("translation")
        val tx = if (t != null && t.length() >= 3) t.optDouble(0, 0.0).toFloat() else 0f
        val ty = if (t != null && t.length() >= 3) t.optDouble(1, 0.0).toFloat() else 0f
        val tz = if (t != null && t.length() >= 3) t.optDouble(2, 0.0).toFloat() else 0f

        val r = node.optJSONArray("rotation")
        val qx = if (r != null && r.length() >= 4) r.optDouble(0, 0.0).toFloat() else 0f
        val qy = if (r != null && r.length() >= 4) r.optDouble(1, 0.0).toFloat() else 0f
        val qz = if (r != null && r.length() >= 4) r.optDouble(2, 0.0).toFloat() else 0f
        val qw = if (r != null && r.length() >= 4) r.optDouble(3, 1.0).toFloat() else 1f

        val s = node.optJSONArray("scale")
        val sx = if (s != null && s.length() >= 3) s.optDouble(0, 1.0).toFloat() else 1f
        val sy = if (s != null && s.length() >= 3) s.optDouble(1, 1.0).toFloat() else 1f
        val sz = if (s != null && s.length() >= 3) s.optDouble(2, 1.0).toFloat() else 1f

        val xx = qx * qx
        val yy = qy * qy
        val zz = qz * qz
        val xy = qx * qy
        val xz = qx * qz
        val yz = qy * qz
        val wx = qw * qx
        val wy = qw * qy
        val wz = qw * qz

        // Column-major T * R * S
        return floatArrayOf(
            (1f - 2f * (yy + zz)) * sx, (2f * (xy + wz)) * sx, (2f * (xz - wy)) * sx, 0f,
            (2f * (xy - wz)) * sy, (1f - 2f * (xx + zz)) * sy, (2f * (yz + wx)) * sy, 0f,
            (2f * (xz + wy)) * sz, (2f * (yz - wx)) * sz, (1f - 2f * (xx + yy)) * sz, 0f,
            tx, ty, tz, 1f,
        )
    }

    private fun mulMat4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0..3) {
            val b0 = b[col * 4]
            val b1 = b[col * 4 + 1]
            val b2 = b[col * 4 + 2]
            val b3 = b[col * 4 + 3]
            out[col * 4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            out[col * 4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            out[col * 4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            out[col * 4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
        return out
    }

    /** Signo con zona muerta (5 mm en un GLB en metros). */
    private fun signOf(value: Float?): Int = when {
        value == null || !value.isFinite() || abs(value) < 0.005f -> 0
        value > 0 -> 1
        else -> -1
    }

    /**
     * Signo compartido de dos lados. [opposite]=true para brazos ( izquierda +X,
     * derecha -X ); false para dedos (ambos hacia el mismo frente).
     */
    private fun pairedSign(left: Float?, right: Float?, opposite: Boolean): Int {
        val sl = signOf(left)
        val sr = signOf(right)
        return when {
            left == null && right == null -> 0
            left == null -> sr
            right == null -> sl
            sl == 0 -> sr
            sr == 0 -> sl
            (opposite && sl != sr) || (!opposite && sl == sr) -> sl
            else -> 0
        }
    }

    /** VRM 0.x usa la extensión "VRM"; VRM 1.0 usa "VRMC_vrm*" (extensionsUsed). */
    private fun detectsVrm(root: JSONObject): Boolean {
        val extensions = root.optJSONObject("extensions")
        if (extensions?.has("VRM") == true || extensions?.has("VRMC_vrm") == true) return true
        val used = root.optJSONArray("extensionsUsed") ?: return false
        for (i in 0 until used.length()) {
            val name = used.optString(i)
            if (name == "VRM" || name.startsWith("VRMC_vrm")) return true
        }
        return false
    }

    private fun jsonStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val v = array.optString(i)
                if (v.isNotBlank()) add(v)
            }
        }
    }

    private fun jsonStringListAllowBlank(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                add(array.optString(i).orEmpty())
            }
        }
    }

    private fun extractVrmExpressionNames(root: JSONObject, out: MutableSet<String>) {
        val extensions = root.optJSONObject("extensions") ?: return
        val vrm1Presets = extensions.optJSONObject("VRMC_vrm")
            ?.optJSONObject("expressions")
            ?.optJSONObject("preset")
        if (vrm1Presets != null) {
            val keys = vrm1Presets.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.isNotBlank()) out += k
            }
        }
        val vrm0Groups = extensions.optJSONObject("VRM")
            ?.optJSONObject("blendShapeMaster")
            ?.optJSONArray("blendShapeGroups")
        if (vrm0Groups != null) {
            for (i in 0 until vrm0Groups.length()) {
                val group = vrm0Groups.optJSONObject(i) ?: continue
                group.optString("presetName").takeIf { it.isNotBlank() && it != "unknown" }?.let { out += it }
                group.optString("name").takeIf { it.isNotBlank() }?.let { out += it }
            }
        }
    }

    private fun leInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}