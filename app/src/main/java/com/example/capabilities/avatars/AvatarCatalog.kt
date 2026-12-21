package com.example.capabilities.avatars

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class CuratedRealisticSource(
    val id: String,
    val name: String,
    val url: String,
    val format: String,
    val license: String,
    val realismTier: AvatarRealismTier,
    val highlights: String,
    val searchHint: String,
)

data class ExternalVrmEntry(
    val name: String,
    val downloadUrl: String,
    val sizeMb: Double,
    val source: String,
    val license: String,
    val realismTier: AvatarRealismTier,
)

/** Un tile del catálogo (página de colección o listado principal). */
data class CatalogTile(
    val slug: String,
    val name: String,
    val triangles: Int? = null,
    val lipsync: Boolean = false,
    val blink: Boolean = false,
    val emotions: Boolean = false,
)

/** La ficha completa de un modelo del catálogo (página del modelo). */
data class CatalogModel(
    val name: String,
    val slug: String,
    val pageUrl: String,
    val downloadUrl: String?,
    val viewerUrl: String?,
    val license: String?,
    val triangles: Int?,
    val bones: Int?,
    val sizeMb: Double?,
    val expressions: String?,
    val collection: String?,
    val format: String?,
)

/**
 * Catálogo de avatares VRM libres de shapeweld.com (+1500 modelos CC0/MIT/CC-BY,
 * archivos de 1 a 21 MB, VRM 0.x/1.0): búsqueda por colección o nombre, ficha
 * exacta con descarga directa y visor web. Los parsers son puros (HTML real
 * del sitio) y se prueban sin teléfono; el fetch usa HttpURLConnection.
 */
object ShapeweldCatalog {

    const val BASE = "https://shapeweld.com"
    const val LISTING_URL = "$BASE/es/free-vrm-models"
    const val VIEWER_BASE = "$BASE/es/tools/vrm-viewer"

    /** Palabras clave de consulta → slug de colección. */
    private val COLLECTION_KEYWORDS = linkedMapOf(
        "vroid" to "vroid-samples",
        "rocketbox" to "rocketbox",
        "grifter" to "grifters-squaddies",
        "voxel" to "100-avatars-voxel",
        "toxsam" to "toxsam",
        "vtubeme" to "vtubeme",
        "kaykit" to "kaykit",
        "quaternius" to "quaternius",
        "vuena" to "vuena-blocky",
        "scitizia" to "scitizia",
        "realistic" to "realistic",
        "realista" to "realistic",
        "cc0" to "cc0",
        "female" to "female",
        "femenin" to "female",
        "vseeface" to "vseeface",
    )

    fun collectionUrlFor(query: String): String? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val entry = COLLECTION_KEYWORDS.entries.firstOrNull { q.contains(it.key) } ?: return null
        return "$LISTING_URL/${entry.value}"
    }

    /** Tiles `<a class="vrm-tile">` de una página de listado/colección. */
    internal fun parseTiles(html: String): List<CatalogTile> {
        val tiles = mutableListOf<CatalogTile>()
        var index = 0
        while (index < html.length) {
            val start = html.indexOf("<a class=\"vrm-tile\"", index)
            if (start < 0) break
            val end = html.indexOf("</a>", start)
            if (end < 0) break
            val tile = html.substring(start, end)
            index = end + 4
            val slug = Regex("href=\"/es/free-vrm-models/([^\"]+)\"").find(tile)?.groupValues?.getOrNull(1) ?: continue
            val name = Regex("<h3>([^<]+)</h3>").find(tile)?.groupValues?.getOrNull(1)?.trim() ?: continue
            val meta = Regex("<p>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
                .find(tile)?.groupValues?.getOrNull(1)
                ?.replace(Regex("<!--.*?-->"), "")
                ?.lowercase()
                .orEmpty()
            val triangles = Regex("([\\d.,]+)\\s*triángulos").find(meta)?.groupValues?.getOrNull(1)
                ?.replace(".", "")?.replace(",", "")?.toIntOrNull()
            tiles += CatalogTile(
                slug = slug,
                name = name,
                triangles = triangles,
                lipsync = "sincronización labial" in meta,
                blink = "parpadeo" in meta,
                emotions = "emocion" in meta,
            )
        }
        return tiles
    }

    /** Ficha de una página de modelo: JSON-LD 3DModel + enlace de descarga + visor + specs. */
    internal fun parseModelPage(html: String): CatalogModel? {
        val ldJson = Regex("<script type=\"application/ld\\+json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.getOrNull(1)
        val graph = runCatching { JSONObject(ldJson.orEmpty()).optJSONArray("@graph") }.getOrNull()
        val model3d = (0 until (graph?.length() ?: 0))
            .mapNotNull { graph?.optJSONObject(it) }
            .firstOrNull { it.optString("@type") == "3DModel" }

        val name = model3d?.optString("name").orEmpty().trim()
        val contentUrl = model3d?.optJSONObject("encoding")?.optString("contentUrl").orEmpty()
        val contentSize = model3d?.optJSONObject("encoding")?.optString("contentSize").orEmpty()
        val licenseUrl = model3d?.optString("license").orEmpty()
        val collection = model3d?.optJSONObject("isPartOf")?.optString("name").orEmpty()

        val downloadPath = Regex("href=\"(/media/vrm/[^\"]+?\\.(?:vrm|zip)[^\"]*)\"")
            .find(html)?.groupValues?.getOrNull(1)
        val downloadUrl = when {
            downloadPath != null -> "$BASE$downloadPath"
            contentUrl.isNotBlank() -> contentUrl
            else -> null
        }
        val viewerPath = Regex("href=\"(/es/tools/vrm-viewer\\?[^\"]+)\"")
            .find(html)?.groupValues?.getOrNull(1)
        val viewerUrl = viewerPath?.let { "$BASE$it" }

        fun spec(label: String): String? =
            Regex("<dt[^>]*>$label</dt>\\s*<dd[^>]*>([^<]+)</dd>").find(html)?.groupValues?.getOrNull(1)?.trim()

        val triangles = spec("Triángulos")?.replace(".", "")?.replace(",", "")?.toIntOrNull()
        val bones = spec("Huesos")?.toIntOrNull()
        val sizeMb = (spec("Tamaño del archivo") ?: contentSize)
            ?.replace("MB", "")?.trim()?.replace(",", ".")?.toDoubleOrNull()
        val expressions = spec("Expresiones")
        val format = spec("Formato")

        val license = when {
            "publicdomain/zero" in licenseUrl -> "CC0"
            "licenses/by" in licenseUrl -> "CC BY 4.0"
            "mit" in licenseUrl.lowercase() -> "MIT"
            licenseUrl.isNotBlank() -> licenseUrl
            "Modelo VRM gratis · CC0" in html -> "CC0"
            else -> null
        }

        val slug = Regex("/es/free-vrm-models/([a-z0-9-]+)")
            .find(html)?.groupValues?.getOrNull(1).orEmpty()
        if (name.isBlank() && downloadUrl.isNullOrBlank()) return null
        return CatalogModel(
            name = name.ifBlank { slug },
            slug = slug,
            pageUrl = "$BASE/es/free-vrm-models/$slug",
            downloadUrl = downloadUrl,
            viewerUrl = viewerUrl,
            license = license,
            triangles = triangles,
            bones = bones,
            sizeMb = sizeMb,
            expressions = expressions,
            collection = collection.ifBlank { null },
            format = format,
        )
    }

    suspend fun search(query: String, limit: Int = 12): Result<List<CatalogTile>> {
        val q = query.trim()
        val collectionUrl = collectionUrlFor(q)
        val primaryUrl = collectionUrl ?: LISTING_URL
        return runCatching {
            val html = fetchHtml(primaryUrl).getOrThrow()
            var tiles = parseTiles(html)
            if (tiles.isEmpty() && collectionUrl != null) {
                // La colección no dio tiles (raro): repliega al listado principal.
                tiles = parseTiles(fetchHtml(LISTING_URL).getOrDefault(""))
            }
            if (collectionUrl == null && q.isNotEmpty()) {
                val filtered = tiles.filter {
                    it.name.contains(q, ignoreCase = true) || it.slug.contains(q.lowercase())
                }
                if (filtered.isNotEmpty()) tiles = filtered
            }
            // Priorizamos modelos realistas/expresivos acordes a lo que MUR aspira a ser.
            val sorted = tiles.sortedByDescending {
                AvatarQualityScorer.scoreTile(it, collectionHint = q).score
            }
            sorted.take(limit)
        }
    }

    suspend fun details(modelOrUrl: String): Result<CatalogModel> {
        val query = modelOrUrl.trim()
        if (query.isEmpty()) return Result.failure(IllegalArgumentException("Indica el modelo (slug o URL)."))
        val url = when {
            query.startsWith("http://", true) || query.startsWith("https://", true) ->
                query.substringBefore('?').substringBefore('#')
            query.contains("/free-vrm-models/") -> "$BASE" + query.substringBefore('?').substringBefore('#')
            else -> "$LISTING_URL/${query.substringAfterLast('/').trim('/')}"
        }
        return runCatching {
            val html = fetchHtml(url).getOrThrow()
            parseModelPage(html) ?: throw IllegalArgumentException("No pude leer la ficha del modelo en $url.")
        }
    }

    suspend fun fetchHtml(url: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 25_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) MUR-AvatarCatalog/1.0")
                setRequestProperty("Accept", "text/html")
            }
            try {
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} en $url")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
    }
}

/**
 * Fuentes gratuitas verificadas orientadas a realismo y expresividad facial
 * (VRM 1.0 / GLB compatibles con Filament gltfio y el límite de 48 MB).
 */
object ValidVrmCatalog {

    private const val GITHUB_API_VALID = "https://api.github.com/repos/TLTMedia/valid-vrm-avatars/contents"

    val CURATED_SOURCES: List<CuratedRealisticSource> = listOf(
        CuratedRealisticSource(
            id = "valid-vrm",
            name = "Google VALID → VRM 1.0 (ARKit 52)",
            url = "https://github.com/TLTMedia/valid-vrm-avatars",
            format = "VRM 1.0",
            license = "CC BY 4.0",
            realismTier = AvatarRealismTier.REALISTIC_HIGH,
            highlights = "Humanos realistas con 52 blendshapes ARKit completos (lipsync + parpadeo + micro-expresiones).",
            searchHint = "avatar_search(query=\"valid\")",
        ),
        CuratedRealisticSource(
            id = "rocketbox-shapeweld",
            name = "Microsoft Rocketbox (Shapeweld)",
            url = "https://shapeweld.com/es/free-vrm-models/rocketbox",
            format = "VRM / ZIP",
            license = "MIT",
            realismTier = AvatarRealismTier.REALISTIC_HIGH,
            highlights = "115 humanos realistas (profesiones, edades variadas), 4k–15k triángulos, ZIP auto-extraíble.",
            searchHint = "avatar_search(query=\"rocketbox\")",
        ),
        CuratedRealisticSource(
            id = "rocketbox-hf-engine",
            name = "Rocketbox GLB sin comprimir (carpeta engine/)",
            url = "https://huggingface.co/datasets/codepawl/rocketbox-avatars-glb/tree/main/engine",
            format = "GLB (PNG)",
            license = "MIT",
            realismTier = AvatarRealismTier.REALISTIC_HIGH,
            highlights = "Bip01 ahora mapeado en MUR + ARKit/FACS/visemas. Evitar objects/ y mobile/ (meshopt/KTX2).",
            searchHint = "avatar_load(url=\"...engine/Nombre.glb\")",
        ),
        CuratedRealisticSource(
            id = "ffunch-vrm-maker",
            name = "VRM Avatar Maker (CC0)",
            url = "https://github.com/ffunch/vrm-avatar-maker",
            format = "VRM 1.0",
            license = "CC0",
            realismTier = AvatarRealismTier.REALISTIC_HIGH,
            highlights = "Generador realista de navegador (cara, piel, cabello, ropa) sin atribución obligatoria.",
            searchHint = "Generar y cargar GLB/VRM local",
        ),
        CuratedRealisticSource(
            id = "avaturn",
            name = "Avaturn (foto a 3D realista)",
            url = "https://avaturn.me",
            format = "GLB (T2)",
            license = "Gratis export.",
            realismTier = AvatarRealismTier.REALISTIC_HIGH,
            highlights = "Mismo estándar nativo de MUR (ARKit + visemas + dedos completos).",
            searchHint = "Exportar GLB T2 y cargar",
        ),
    )

    internal fun parseGithubVrmEntries(jsonText: String): List<ExternalVrmEntry> {
        val arr = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        val entries = mutableListOf<ExternalVrmEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("type") != "file") continue
            val name = item.optString("name").orEmpty()
            val lower = name.lowercase()
            if (!lower.endsWith(".vrm") && !lower.endsWith(".glb")) continue
            val downloadUrl = item.optString("download_url").orEmpty()
            if (downloadUrl.isBlank()) continue
            val bytes = item.optLong("size", 0L)
            if (bytes > MAX_AVATAR_BYTES) continue
            entries += ExternalVrmEntry(
                name = name.substringBeforeLast('.').replace('_', ' ').replace('-', ' '),
                downloadUrl = downloadUrl,
                sizeMb = bytes / (1024.0 * 1024.0),
                source = "TLTMedia/valid-vrm-avatars",
                license = "CC BY 4.0",
                realismTier = AvatarRealismTier.REALISTIC_HIGH,
            )
        }
        return entries
    }

    suspend fun listValidVrmModels(limit: Int = 8): Result<List<ExternalVrmEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val rootJson = fetchGithubJson(GITHUB_API_VALID)
            var found = parseGithubVrmEntries(rootJson)
            if (found.isEmpty()) {
                // Algunos repos organizan los .vrm en una subcarpeta (ej. vrm/, models/, avatars/).
                val arr = JSONArray(rootJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("type") != "dir") continue
                    val subUrl = obj.optString("url").orEmpty()
                    if (subUrl.isBlank()) continue
                    val subEntries = runCatching { parseGithubVrmEntries(fetchGithubJson(subUrl)) }.getOrDefault(emptyList())
                    if (subEntries.isNotEmpty()) {
                        found = subEntries
                        break
                    }
                }
            }
            found.sortedBy { it.sizeMb }.take(limit)
        }
    }

    private fun fetchGithubJson(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MUR-AvatarCatalog/1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} en $url")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}