package com.example.capabilities.avatars

/**
 * Nivel de afinidad/realismo de un avatar respecto a lo que MUR aspira a ser:
 * una presencia digital cercana, expresiva, con gestos humanos naturales,
 * contacto visual y sincronización labial fluida.
 */
enum class AvatarRealismTier(val labelEs: String) {
    REALISTIC_HIGH("Realista expresivo"),
    EXPRESSIVE_STYLIZED("Estilizado expresivo"),
    BASIC_HUMANOID("Humanoide básico"),
    LOW_FIT("Compatibilidad baja"),
}

data class AvatarScore(
    val score: Int,
    val tier: AvatarRealismTier,
    val summary: String,
    val memoryWarning: String? = null,
)

/**
 * Evaluador determinista (puro y verificable en JVM) de realismo, expresividad
 * facial y compatibilidad real con el pipeline de MUR.
 *
 * Nota: el límite duro de tamaño sigue siendo [MAX_AVATAR_BYTES] (48 MB); aquí
 * jamás se rechaza un modelo de 21–48 MB, solo se añade una nota de memoria.
 */
object AvatarQualityScorer {

    private const val MEMORY_ADVISORY_BYTES = 25L * 1024L * 1024L
    private const val MEMORY_ADVISORY_MB = 25.0

    private val REALISTIC_KEYWORDS = listOf(
        "valid", "rocketbox", "avaturn", "realistic", "realista", "human",
        "business", "medical", "casual", "female", "male", "adult", "portrait",
    )
    private val STYLIZED_EXPRESSIVE_KEYWORDS = listOf(
        "vroid", "sendagaya", "vtubeme", "vseeface", "anime", "shino", "miku",
    )
    private val LOW_REALISM_KEYWORDS = listOf(
        "voxel", "blocky", "kaykit", "quaternius", "lowpoly", "low-poly", "chibi", "skeleton",
    )

    private val ARKIT_EXPRESSION_TOKENS = setOf(
        "eyeblinkleft", "eyeblinkright", "jawopen", "mouthsmileleft", "mouthsmileright",
        "browinnerup", "browdownleft", "browdownright", "mouthfunnel", "mouthpucker",
        "cheekpuff", "eyelookinleft", "eyelookoutleft",
    )

    private val VISEME_OR_VRM_TOKENS = setOf(
        "aa", "ih", "ou", "ee", "oh", "viseme_aa", "viseme_o", "viseme_e", "viseme_i", "viseme_u",
        "blink", "joy", "happy", "angry", "sorrow", "sad", "surprised", "fun",
    )

    fun scoreTile(tile: CatalogTile, collectionHint: String = ""): AvatarScore {
        val text = "${tile.name} ${tile.slug} $collectionHint".lowercase()
        var score = 20
        val notes = mutableListOf<String>()

        // Estilo y realismo según el origen
        when {
            REALISTIC_KEYWORDS.any { it in text } -> {
                score += 36
                notes += "estética humana realista"
            }
            STYLIZED_EXPRESSIVE_KEYWORDS.any { it in text } -> {
                score += 24
                notes += "estética estilizada expresiva"
            }
            LOW_REALISM_KEYWORDS.any { it in text } -> {
                score -= 8
                notes += "estilo voxel/low-poly"
            }
            else -> score += 12
        }

        // Expresiones faciales esenciales para presencia viva
        if (tile.lipsync) {
            score += 20
            notes += "lipsync"
        }
        if (tile.blink) {
            score += 10
            notes += "parpadeo"
        }
        if (tile.emotions) {
            score += 10
            notes += "emociones"
        }
        if (!tile.lipsync && !tile.blink && !tile.emotions) {
            notes += "sin expresiones declaradas"
        }

        // Detalle geométrico razonable (humanoides detallados vs muy cúbicos)
        tile.triangles?.let { tris ->
            when {
                tris in 6_000..85_000 -> score += 4
                tris > 85_000 -> {
                    score += 2
                    notes += "malla muy densa"
                }
                tris < 2_500 -> score -= 4
            }
        }

        val bounded = score.coerceIn(0, 100)
        return AvatarScore(
            score = bounded,
            tier = tierFor(bounded),
            summary = notes.joinToString(", ").replaceFirstChar { it.uppercase() },
        )
    }

    fun scoreCatalogModel(model: CatalogModel): AvatarScore {
        val expr = model.expressions.orEmpty().lowercase()
        val fakeTile = CatalogTile(
            slug = model.slug,
            name = model.name,
            triangles = model.triangles,
            lipsync = "labial" in expr || "lip" in expr || "visem" in expr || "arkit" in expr || "aa" in expr,
            blink = "parpad" in expr || "blink" in expr || "arkit" in expr,
            emotions = "emocion" in expr || "happy" in expr || "joy" in expr || "angry" in expr || "arkit" in expr,
        )
        val base = scoreTile(fakeTile, collectionHint = "${model.collection.orEmpty()} ${model.format.orEmpty()}")
        val boneBonus = when {
            (model.bones ?: 0) >= 45 -> 4
            (model.bones ?: 0) in 1..20 -> -10
            else -> 0
        }
        val finalScore = (base.score + boneBonus).coerceIn(0, 100)
        val warning = model.sizeMb?.takeIf { it > MEMORY_ADVISORY_MB }?.let {
            "Archivo pesado (${"%.1f".format(it)} MB; permitido hasta 48 MB, pero usará más RAM)."
        }
        return AvatarScore(
            score = finalScore,
            tier = tierFor(finalScore),
            summary = base.summary,
            memoryWarning = warning,
        )
    }

    fun scoreGlb(info: AvatarGlbInfo, fileBytes: Long): AvatarScore {
        if (!info.ok) {
            return AvatarScore(0, AvatarRealismTier.LOW_FIT, info.error)
        }
        var score = 0
        val notes = mutableListOf<String>()

        // 1. Esqueleto humanoide (máx 45 pts)
        val cov = BoneMapper.coverage(info.jointNames, info.vrmNodeBoneOverrides)
        score += (cov * 38.0).toInt()
        if (cov >= 0.90) {
            notes += "rig humanoide completo (${(cov * 100).toInt()}%)"
        } else if (cov >= 0.75) {
            notes += "rig humanoide compatible (${(cov * 100).toInt()}%)"
        } else {
            notes += "rig incompleto (${(cov * 100).toInt()}%)"
        }
        val fingerCount = BoneMapper.mapToMur(info.jointNames, info.vrmNodeBoneOverrides).keys.count {
            it.contains("Thumb") || it.contains("Index") || it.contains("Middle") || it.contains("Ring") || it.contains("Pinky")
        }
        if (fingerCount >= 20) {
            score += 7
            notes += "manos articuladas"
        } else if (fingerCount >= 6) {
            score += 3
        }

        // 2. Expresividad facial y lipsync (máx 35 pts)
        val lowerMorphs = info.morphTargetNames.map { it.trim().lowercase() }.toSet()
        val arkitHits = lowerMorphs.count { it in ARKIT_EXPRESSION_TOKENS }
        val vrmHits = lowerMorphs.count { it in VISEME_OR_VRM_TOKENS }
        when {
            arkitHits >= 6 || info.morphTargetCount >= 40 -> {
                score += 35
                notes += "expresividad facial alta (ARKit/completa)"
            }
            vrmHits >= 5 || info.morphTargetCount in 12..39 -> {
                score += 24
                notes += "expresiones VRM/lipsync"
            }
            info.morphTargetCount > 0 -> {
                score += 12
                notes += "pocos morphs faciales (${info.morphTargetCount})"
            }
            else -> notes += "sin morphs faciales (sin lipsync ni parpadeo)"
        }

        // 3. Origen/formato y limpieza de orientación (máx 20 pts)
        val gen = info.generator.lowercase()
        when {
            "avaturn" in gen || "rocketbox" in gen || "valid" in gen -> {
                score += 12
                notes += "perfil realista"
            }
            info.vrm -> {
                score += 10
                notes += if (info.vrmSpecVersion == "1.0") "VRM 1.0 nativo" else "VRM 0.x"
            }
            else -> score += 6
        }
        if (!info.orientationConflict && !info.needsTraining) {
            score += 8
        } else if (info.orientationConflict) {
            notes += "revisar orientación"
        }

        val warning = when {
            info.unsupportedExtensionsUsed.isNotEmpty() ->
                "Usa extensiones opcionales (${info.unsupportedExtensionsUsed.joinToString()}) que Filament no decodifica."
            fileBytes > MEMORY_ADVISORY_BYTES -> {
                val mb = fileBytes / (1024.0 * 1024.0)
                "Archivo pesado (${"%.1f".format(mb)} MB; permitido hasta 48 MB, pero usará más RAM)."
            }
            else -> null
        }

        val bounded = score.coerceIn(0, 100)
        return AvatarScore(
            score = bounded,
            tier = tierFor(bounded),
            summary = notes.joinToString(", ").replaceFirstChar { it.uppercase() },
            memoryWarning = warning,
        )
    }

    private fun tierFor(score: Int): AvatarRealismTier = when {
        score >= 80 -> AvatarRealismTier.REALISTIC_HIGH
        score >= 60 -> AvatarRealismTier.EXPRESSIVE_STYLIZED
        score >= 35 -> AvatarRealismTier.BASIC_HUMANOID
        else -> AvatarRealismTier.LOW_FIT
    }
}
