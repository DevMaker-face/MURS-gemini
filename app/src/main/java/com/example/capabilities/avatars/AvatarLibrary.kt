package com.example.capabilities.avatars

import android.content.Context
import com.example.capabilities.config.MurConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Un avatar personalizado cargado en la biblioteca de MUR (GLB o VRM). */
@Serializable
data class CustomAvatar(
    val id: String,
    val name: String,
    val fileName: String,
    val jointCount: Int = 0,
    val morphCount: Int = 0,
    val animationCount: Int = 0,
    /** Compatibilidad del esqueleto con las poses de MUR (0..1). */
    val coverage: Double = 0.0,
    val addedAt: Long = 0L,
    /** Formato aceptado: "glb" o "vrm" (VRM es GLB + extensiones). */
    val format: String = "glb",
    /** Giro en Y al cargar (grados, 0..360): rigs exportados "de espaldas". */
    val yawDegrees: Float = 0f,
    /** Versión VRM declarada en el archivo ("0"/"1.0"); vacío si es GLB normal. */
    val vrmSpecVersion: String = "",
    /** El inspector vio señales dudosas: MUR debe ofrecer calibración guiada. */
    val needsTraining: Boolean = false,
    /** Motivo corto (para el prompt): por qué se sugirió el giro o el entrenamiento. */
    val orientationHint: String = "",
    /** La persona fijó el giro con avatar_yaw: la detección automática NO lo toca. */
    val yawWasSetByUser: Boolean = false,
    /** Evaluación de realismo y afinidad con MUR (ej. "Realista expresivo"). */
    val realismTier: String = "",
    val realismScore: Int = 0,
    val realismNote: String = "",
    /** Versión del analizador de orientación con la que se calculó el yaw inicial. */
    val analysisVersion: Int = 0,
)

const val CURRENT_AVATAR_ANALYSIS_VERSION = 2

object CustomAvatarsJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(avatars: List<CustomAvatar>): String = json.encodeToString<List<CustomAvatar>>(avatars)

    fun decode(raw: String): List<CustomAvatar> =
        runCatching { json.decodeFromString<List<CustomAvatar>>(raw) }.getOrDefault(emptyList())
}

/** Peso máximo aceptado por avatar (defensa contra archivos descomunales). */
const val MAX_AVATAR_BYTES = 48 * 1024 * 1024

/**
 * Los catálogos que entregan ZIP (Rocketbox/VTubeMe traen LICENSE.md dentro) se
 * desencajetan solos: se extrae la primera entrada .vrm o .glb del zip. Unos
 * bytes que no son zip pasan tal cual. Puro y testeable.
 */
internal fun extractAvatarModelBytes(bytes: ByteArray, maxBytes: Int = MAX_AVATAR_BYTES): Result<ByteArray> {
    val isZip = bytes.size > 4 &&
        bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
        bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
    if (!isZip) return Result.success(bytes)
    return runCatching {
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
            val scratch = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.lowercase()
                val isModel = !entry.isDirectory && (name.endsWith(".vrm") || name.endsWith(".glb"))
                if (isModel) {
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = zip.read(scratch)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IllegalArgumentException(
                                "El modelo dentro del ZIP supera el máximo de ${maxBytes / (1024 * 1024)} MB.",
                            )
                        }
                        out.write(scratch, 0, read)
                    }
                    zip.closeEntry()
                    return@runCatching out.toByteArray()
                }
                zip.closeEntry()
            }
            throw IllegalArgumentException("El ZIP no contiene ningún .vrm o .glb.")
        }
    }
}

internal fun normalizeAvatarBytes(bytes: ByteArray): ByteArray =
    extractAvatarModelBytes(bytes).getOrDefault(bytes)

/**
 * Biblioteca de avatares personalizados de MUR (Fase avatares): GLB validados
 * con [AvatarGlbInspector], guardados en `filesDir/avatars` y registrados en el
 * store unificado. Rollback: cada avatar se puede borrar y el sistema siempre
 * conserva los incorporados (avaturn / avaturn2) como red de seguridad.
 */
class AvatarLibrary(context: Context) {

    private val config = MurConfigStore(context)

    val dir: File = File(context.filesDir, "avatars").apply { mkdirs() }

    suspend fun list(): List<CustomAvatar> = CustomAvatarsJson.decode(config.current().customAvatars)

    /** Valida el GLB, lo guarda y lo registra. Nunca lanza. */
    suspend fun add(name: String, glb: ByteArray): Result<CustomAvatar> {
        if (glb.isEmpty()) return Result.failure(IllegalArgumentException("El archivo está vacío."))
        if (glb.size > MAX_AVATAR_BYTES) {
            return Result.failure(
                IllegalArgumentException("El avatar pesa ${glb.size / (1024 * 1024)} MB; el máximo es ${MAX_AVATAR_BYTES / (1024 * 1024)} MB."),
            )
        }
        val modelBytes = extractAvatarModelBytes(glb).getOrElse { return Result.failure(it) }
        val info = AvatarGlbInspector.inspect(modelBytes)
        if (!info.ok) return Result.failure(IllegalArgumentException(info.error))
        // Sugerencia de orientación leída del GLB. Se aplica como VALOR INICIAL,
        // igual que el yaw por defecto de los avatares incorporados; si la
        // persona lo corrige después, updateYaw() gana siempre.
        val hint = AvatarOrientation.hintFrom(info)
        val evaluation = AvatarQualityScorer.scoreGlb(info, modelBytes.size.toLong())

        val id = UUID.randomUUID().toString().take(8)
        val fileName = "avatar_$id.glb"
        return runCatching {
            val file = File(dir, fileName)
            // Guardamos los bytes del .vrm/.glb YA extraídos para que Filament pueda cargarlo.
            file.writeBytes(modelBytes)
            val avatar = CustomAvatar(
                id = id,
                name = name.trim().ifBlank { "avatar $id" }.take(40),
                fileName = fileName,
                jointCount = info.jointNames.size,
                morphCount = info.morphTargetCount,
                animationCount = info.animationCount,
                coverage = BoneMapper.coverage(info.jointNames, info.vrmNodeBoneOverrides),
                addedAt = System.currentTimeMillis(),
                format = if (info.vrm) "vrm" else "glb",
                yawDegrees = hint.suggestedYawDegrees,
                vrmSpecVersion = hint.vrmSpecVersion,
                needsTraining = hint.needsTraining,
                orientationHint = hint.reason,
                realismTier = evaluation.tier.labelEs,
                realismScore = evaluation.score,
                realismNote = evaluation.summary,
                analysisVersion = CURRENT_AVATAR_ANALYSIS_VERSION,
            )
            config.update { current ->
                val models = CustomAvatarsJson.decode(current.customAvatars) + avatar
                current.copy(customAvatars = CustomAvatarsJson.encode(models))
            }
            avatar to info
        }.map { (avatar, _) -> avatar }
            .recoverCatching { err ->
                // Si algo falló después de escribir, limpiar el archivo huérfano.
                runCatching { File(dir, fileName).delete() }
                throw err
            }
    }

    /**
     * Avatares registrados ANTES de la detección automática tienen yaw 0 y
     * ninguna versión VRM guardada: al arrancar se inspecciona el archivo una
     * sola vez y se les aplica la sugerencia inicial (VRM 0.x mira -Z).
     * Si la persona ya fijó el giro a mano, se respeta y no se vuelve a tocar.
     */
    suspend fun ensureOrientationApplied(): List<CustomAvatar> = withContext(Dispatchers.IO) {
        val avatars = list()
        var changed = false
        val result = avatars.map { avatar ->
            val needsHint = !avatar.yawWasSetByUser &&
                ((avatar.vrmSpecVersion.isEmpty() && avatar.yawDegrees == 0f) ||
                    avatar.analysisVersion < CURRENT_AVATAR_ANALYSIS_VERSION)
            if (!needsHint) return@map avatar
            val file = File(dir, avatar.fileName)
            if (!file.isFile) return@map avatar
            val info = AvatarGlbInspector.inspect(normalizeAvatarBytes(file.readBytes()))
            if (!info.ok) return@map avatar
            val hint = AvatarOrientation.hintFrom(info)
            changed = true
            avatar.copy(
                coverage = BoneMapper.coverage(info.jointNames, info.vrmNodeBoneOverrides),
                yawDegrees = hint.suggestedYawDegrees,
                vrmSpecVersion = hint.vrmSpecVersion,
                needsTraining = hint.needsTraining,
                orientationHint = hint.reason,
                analysisVersion = CURRENT_AVATAR_ANALYSIS_VERSION,
            )
        }
        if (changed) saveAll(result)
        result
    }

    private suspend fun saveAll(avatars: List<CustomAvatar>) {
        config.update { current ->
            current.copy(customAvatars = CustomAvatarsJson.encode(avatars))
        }
    }

    /** Corrige la orientación de un avatar personalizado (giro en Y persistido). */
    suspend fun updateYaw(idOrName: String, yaw: Float): Boolean {
        val query = idOrName.trim()
        if (query.isEmpty()) return false
        var found = false
        config.update { current ->
            val avatars = CustomAvatarsJson.decode(current.customAvatars).map { avatar ->
                if (avatar.id.equals(query, true) || avatar.name.equals(query, true)) {
                    found = true
                    avatar.copy(
                        yawDegrees = AvatarOrientation.normalizeYaw(yaw),
                        yawWasSetByUser = true,
                    )
                } else {
                    avatar
                }
            }
            current.copy(customAvatars = CustomAvatarsJson.encode(avatars))
        }
        return found
    }

    /** Persiste la autocorrección detectada por el renderer cuando la persona no fijó el giro manual. */
    suspend fun setAutoYaw(idOrName: String, yaw: Float): Boolean {
        val query = idOrName.trim()
        if (query.isEmpty()) return false
        var found = false
        config.update { current ->
            val avatars = CustomAvatarsJson.decode(current.customAvatars).map { avatar ->
                if (!avatar.yawWasSetByUser &&
                    (avatar.id.equals(query, true) || avatar.name.equals(query, true))
                ) {
                    found = true
                    avatar.copy(yawDegrees = AvatarOrientation.normalizeYaw(yaw))
                } else {
                    avatar
                }
            }
            current.copy(customAvatars = CustomAvatarsJson.encode(avatars))
        }
        return found
    }

    suspend fun remove(idOrName: String) {
        val query = idOrName.trim()
        val target = list().firstOrNull { it.id.equals(query, true) || it.name.equals(query, true) }
        config.update { current ->
            current.copy(
                customAvatars = CustomAvatarsJson.encode(
                    CustomAvatarsJson.decode(current.customAvatars).filterNot {
                        it.id.equals(query, true) || it.name.equals(query, true)
                    },
                ),
            )
        }
        target?.let { runCatching { File(dir, it.fileName).delete() } }
    }

    suspend fun find(idOrName: String): CustomAvatar? {
        val query = idOrName.trim()
        if (query.isEmpty()) return null
        return list().firstOrNull {
            it.id.equals(query, true) || it.name.equals(query, true)
        }
    }

    fun fileFor(avatar: CustomAvatar): File? =
        File(dir, avatar.fileName).takeIf { it.isFile }
}