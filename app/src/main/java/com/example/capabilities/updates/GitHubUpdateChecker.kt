package com.example.capabilities.updates

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

const val DEFAULT_GITHUB_REPO = "DevMaker-face/MUR"

sealed interface GitHubUpdateCheckState {
    data object Idle : GitHubUpdateCheckState

    data class Checking(val repo: String) : GitHubUpdateCheckState

    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String,
        val repo: String,
        val releaseUrl: String,
        val checkedAtMs: Long,
    ) : GitHubUpdateCheckState

    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val releaseTitle: String,
        val releaseNotes: String,
        val releaseUrl: String,
        val apkDownloadUrl: String?,
        val repo: String,
        val publishedAt: String,
        val checkedAtMs: Long,
    ) : GitHubUpdateCheckState

    data class Error(
        val message: String,
        val repo: String,
        val checkedAtMs: Long,
    ) : GitHubUpdateCheckState
}

data class GitHubReleaseInfo(
    val tagVersion: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val publishedAt: String,
)

/**
 * Comprueba de forma segura si existe una nueva versión de MUR publicada en GitHub Releases.
 * Abre los enlaces de descarga/release mediante el navegador estándar (`Intent.ACTION_VIEW`),
 * evitando permisos sensibles como `REQUEST_INSTALL_PACKAGES`.
 */
object GitHubUpdateChecker {

    private const val TIMEOUT_MS = 10_000
    private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")

    /**
     * Normaliza entradas como `"https://github.com/DevMaker-face/MUR"`,
     * `"github.com/DevMaker-face/MUR.git"` o `"DevMaker-face/MUR"` a `"DevMaker-face/MUR"`.
     */
    fun normalizeRepoSlug(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .trim('/')
            .removeSuffix(".git")
        val segments = cleaned.split('/').filter { it.isNotBlank() }
        if (segments.size < 2) return ""
        val slug = "${segments[0]}/${segments[1]}"
        return if (REPO_SLUG_REGEX.matches(slug)) slug else ""
    }

    /** Limpia prefijos como `v` o `mur-` para mostrar y comparar versiones. */
    fun cleanVersionLabel(raw: String): String {
        val trimmed = raw.trim()
        val match = Regex("(\\d+(?:\\.\\d+)*(?:-[0-9A-Za-z.-]+)?)").find(trimmed)
        return match?.value ?: trimmed.removePrefix("v").removePrefix("V")
    }

    /**
     * Compara dos versiones semánticas (`> 0` si `remote` es más nueva que `current`).
     * Soporta sufijos `-alpha`/`-beta`/`-rc` (una versión estable es mayor que su pre-release).
     */
    fun compareVersions(remoteRaw: String, currentRaw: String): Int {
        val remote = cleanVersionLabel(remoteRaw)
        val current = cleanVersionLabel(currentRaw)
        if (remote.isBlank() || current.isBlank()) return 0

        val (rCore, rPre) = splitCoreAndPre(remote)
        val (cCore, cPre) = splitCoreAndPre(current)

        val maxLen = maxOf(rCore.size, cCore.size)
        for (i in 0 until maxLen) {
            val rv = rCore.getOrElse(i) { 0 }
            val cv = cCore.getOrElse(i) { 0 }
            if (rv != cv) return rv.compareTo(cv)
        }
        return when {
            rPre.isEmpty() && cPre.isNotEmpty() -> 1
            rPre.isNotEmpty() && cPre.isEmpty() -> -1
            rPre.isEmpty() && cPre.isEmpty() -> 0
            else -> rPre.compareTo(cPre, ignoreCase = true)
        }
    }

    private fun splitCoreAndPre(ver: String): Pair<List<Int>, String> {
        val dashIdx = ver.indexOf('-')
        val coreStr = if (dashIdx >= 0) ver.substring(0, dashIdx) else ver
        val preStr = if (dashIdx >= 0) ver.substring(dashIdx + 1) else ""
        val nums = coreStr.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return nums to preStr
    }

    fun parseReleaseJson(jsonText: String): GitHubReleaseInfo? = runCatching {
        val obj = JSONObject(jsonText)
        val tag = obj.optString("tag_name").trim()
        if (tag.isBlank()) return null
        val name = obj.optString("name").trim().ifBlank { tag }
        val body = obj.optString("body").trim()
        val htmlUrl = obj.optString("html_url").trim()
        val publishedAt = obj.optString("published_at").trim().take(10)
        val assets = obj.optJSONArray("assets")
        var apkUrl: String? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val assetName = asset.optString("name").lowercase()
                val dl = asset.optString("browser_download_url").trim()
                if (assetName.endsWith(".apk") && dl.startsWith("https://")) {
                    apkUrl = dl
                    break
                }
            }
        }
        GitHubReleaseInfo(
            tagVersion = cleanVersionLabel(tag),
            title = name,
            notes = body.take(800),
            htmlUrl = htmlUrl,
            apkDownloadUrl = apkUrl,
            publishedAt = publishedAt,
        )
    }.getOrNull()

    fun parseFirstReleaseArrayJson(jsonText: String): GitHubReleaseInfo? = runCatching {
        val arr = JSONArray(jsonText)
        if (arr.length() == 0) return null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            return parseReleaseJson(obj.toString())
        }
        null
    }.getOrNull()

    fun parseFirstTagArrayJson(jsonText: String, repoSlug: String): GitHubReleaseInfo? = runCatching {
        val arr = JSONArray(jsonText)
        if (arr.length() == 0) return null
        val first = arr.optJSONObject(0) ?: return null
        val tagName = first.optString("name").trim()
        if (tagName.isBlank()) return null
        GitHubReleaseInfo(
            tagVersion = cleanVersionLabel(tagName),
            title = "Etiqueta $tagName",
            notes = "",
            htmlUrl = "https://github.com/$repoSlug/releases/tag/$tagName",
            apkDownloadUrl = null,
            publishedAt = "",
        )
    }.getOrNull()

    suspend fun checkLatestRelease(
        repoInput: String = DEFAULT_GITHUB_REPO,
        currentVersion: String = BuildConfig.VERSION_NAME,
        clockMs: () -> Long = { System.currentTimeMillis() },
    ): GitHubUpdateCheckState = withContext(Dispatchers.IO) {
        val now = clockMs()
        val slug = normalizeRepoSlug(repoInput)
        if (slug.isEmpty()) {
            return@withContext GitHubUpdateCheckState.Error(
                message = "Repositorio no válido. Usa el formato usuario/repositorio (ej. DevMaker-face/MUR).",
                repo = repoInput.trim(),
                checkedAtMs = now,
            )
        }

        val latestResp = fetchGithubJson("https://api.github.com/repos/$slug/releases/latest", currentVersion)
        var releaseInfo: GitHubReleaseInfo? = null
        when (latestResp.code) {
            200 -> releaseInfo = parseReleaseJson(latestResp.body)
            404 -> {
                // Intentar releases generales (ej. pre-release) o tags si no hay release marcada como latest
                val listResp = fetchGithubJson("https://api.github.com/repos/$slug/releases?per_page=3", currentVersion)
                if (listResp.code == 200) {
                    releaseInfo = parseFirstReleaseArrayJson(listResp.body)
                }
                if (releaseInfo == null) {
                    val tagsResp = fetchGithubJson("https://api.github.com/repos/$slug/tags?per_page=3", currentVersion)
                    when (tagsResp.code) {
                        200 -> releaseInfo = parseFirstTagArrayJson(tagsResp.body, slug)
                        404 -> {
                            return@withContext GitHubUpdateCheckState.Error(
                                message = "No se encontró el repositorio «$slug» en GitHub (o es privado).",
                                repo = slug,
                                checkedAtMs = now,
                            )
                        }
                    }
                }
                if (releaseInfo == null && listResp.code == 200) {
                    return@withContext GitHubUpdateCheckState.UpToDate(
                        currentVersion = cleanVersionLabel(currentVersion),
                        latestVersion = cleanVersionLabel(currentVersion),
                        repo = slug,
                        releaseUrl = "https://github.com/$slug/releases",
                        checkedAtMs = now,
                    )
                }
            }
            403, 429 -> {
                return@withContext GitHubUpdateCheckState.Error(
                    message = "GitHub limitó temporalmente las consultas. Intenta de nuevo en unos minutos.",
                    repo = slug,
                    checkedAtMs = now,
                )
            }
            else -> {
                val reason = latestResp.error ?: "código HTTP ${latestResp.code}"
                return@withContext GitHubUpdateCheckState.Error(
                    message = "No se pudo consultar GitHub ($reason).",
                    repo = slug,
                    checkedAtMs = now,
                )
            }
        }

        val info = releaseInfo ?: return@withContext GitHubUpdateCheckState.Error(
            message = "No hay versiones publicadas todavía en «$slug».",
            repo = slug,
            checkedAtMs = now,
        )

        val cleanCurrent = cleanVersionLabel(currentVersion)
        val cleanRemote = info.tagVersion
        val fallbackUrl = "https://github.com/$slug/releases"
        val targetUrl = info.htmlUrl.ifBlank { fallbackUrl }

        if (compareVersions(cleanRemote, cleanCurrent) > 0) {
            GitHubUpdateCheckState.UpdateAvailable(
                currentVersion = cleanCurrent,
                latestVersion = cleanRemote,
                releaseTitle = info.title,
                releaseNotes = info.notes,
                releaseUrl = targetUrl,
                apkDownloadUrl = info.apkDownloadUrl,
                repo = slug,
                publishedAt = info.publishedAt,
                checkedAtMs = now,
            )
        } else {
            GitHubUpdateCheckState.UpToDate(
                currentVersion = cleanCurrent,
                latestVersion = cleanRemote,
                repo = slug,
                releaseUrl = targetUrl,
                checkedAtMs = now,
            )
        }
    }

    private data class HttpFetchResult(
        val code: Int,
        val body: String = "",
        val error: String? = null,
    )

    private fun fetchGithubJson(urlString: String, currentVersion: String): HttpFetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", "MUR-Android/$currentVersion")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpFetchResult(code = code, body = text)
        } catch (t: Throwable) {
            HttpFetchResult(code = -1, error = t.message?.take(80) ?: "sin conexión")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
