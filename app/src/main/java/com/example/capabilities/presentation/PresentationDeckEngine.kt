package com.example.capabilities.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Base64
import com.example.domain.EmbeddedSlideImage
import com.example.domain.PresentationContentParser
import com.example.domain.SlideItem
import com.example.domain.SlideLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DeckVerificationReport(
    val verified: Boolean,
    val htmlFilePath: String,
    val fileSizeBytes: Long,
    val slideCount: Int,
    val embeddedImageCount: Int,
    val externalImgTagsFound: Int,
    val decodedImageFailures: Int,
    val summary: String,
)

data class GeneratedDeckResult(
    val deckId: String,
    val title: String,
    val slides: List<SlideItem>,
    val exportedHtmlFile: File,
    val verification: DeckVerificationReport,
    val totalEmbeddedImages: Int,
    val retrievedImages: Int,
    val generatedVisuals: Int,
)

/**
 * Motor profesional de generación de presentaciones con IMÁGENES REALES INCRUSTADAS:
 * - Analiza Markdown/texto estructurado en diapositivas con layout adaptativo (COVER, SPLIT, HERO, DATA_VISUAL, CLOSING).
 * - Descarga imágenes explícitas `![alt](url)` validando seguridad (anti-SSRF, tamaño máximo, content-type).
 * - Busca fotografías reales en Wikimedia Commons para directivas `[IMAGEN: ...]` o diapositivas sin recurso visual.
 * - Si no hay conexión o falla una descarga, genera en el dispositivo un gráfico/infografía editorial PNG en alta resolución.
 * - Incrusta TODAS las imágenes como Data URIs (`data:image/...;base64,...`) en un archivo `.html` 100% offline.
 * - Verifica automáticamente el archivo final antes de dar la presentación por terminada.
 */
class PresentationDeckEngine(
    private val presentationsRootDir: File,
    private val workspaceDir: File? = null,
    private val allowNetworkFetch: Boolean = true,
) {
    init {
        presentationsRootDir.mkdirs()
    }

    suspend fun buildDeck(
        title: String,
        rawMarkdown: String,
        deckId: String = "deck_${java.lang.Long.toString(System.currentTimeMillis(), 36)}",
        themeAccentHex: String = "#5EEAD4",
        fetchRemoteImages: Boolean = allowNetworkFetch,
    ): GeneratedDeckResult = withContext(Dispatchers.IO) {
        val deckDir = File(presentationsRootDir, sanitizeSlug(deckId)).apply { mkdirs() }
        val mediaDir = File(deckDir, "media").apply { mkdirs() }

        val rawSlides = PresentationContentParser.splitSlides(rawMarkdown)
            .ifEmpty { listOf("# ${title.ifBlank { "Presentación" }}\n\nSin contenido detallado.") }

        var retrievedCount = 0
        var generatedCount = 0

        val builtSlides = rawSlides.mapIndexed { idx, rawSlide ->
            val parsed = parseSingleSlide(idx, rawSlides.size, rawSlide, title)
            val embedded = mutableListOf<EmbeddedSlideImage>()

            // 1. Procesar imágenes Markdown explícitas ![alt](url_or_path)
            val mdImages = PresentationContentParser.extractImageRefs(rawSlide)
            for ((imgIdx, pair) in mdImages.withIndex()) {
                val (alt, ref) = pair
                val resolved = resolveImageFromRef(
                    ref = ref,
                    alt = alt.ifBlank { parsed.title },
                    outDir = mediaDir,
                    baseName = "s${idx}_md${imgIdx}",
                    allowNetwork = fetchRemoteImages,
                )
                if (resolved != null) {
                    embedded += resolved
                    retrievedCount++
                }
            }

            // 2. Procesar directivas explícitas [IMAGEN: query]
            if (embedded.isEmpty()) {
                val directives = PresentationContentParser.extractImageDirectives(rawSlide)
                val query = directives.firstOrNull() ?: parsed.imagePrompt
                if (fetchRemoteImages && query.isNotBlank()) {
                    val wikiImg = fetchWikimediaImage(
                        query = query,
                        alt = parsed.title,
                        outDir = mediaDir,
                        baseName = "s${idx}_wiki",
                    )
                    if (wikiImg != null) {
                        embedded += wikiImg
                        retrievedCount++
                    }
                }
            }

            // 3. Garantía visual: si la diapositiva no consiguió foto o es de datos, generar gráfico/visual editorial real
            if (embedded.isEmpty()) {
                val fallbackPng = renderSlideVisualPng(
                    slide = parsed,
                    totalSlides = rawSlides.size,
                    outDir = mediaDir,
                    baseName = "s${idx}_visual",
                    accentHex = themeAccentHex,
                )
                embedded += fallbackPng
                generatedCount++
            }

            parsed.copy(embeddedImages = embedded)
        }

        val slugTitle = sanitizeSlug(title.ifBlank { "presentacion" }).take(42).ifBlank { "presentacion" }
        val exportDir = (workspaceDir?.let { File(it, "presentaciones") } ?: deckDir).apply { mkdirs() }
        val htmlFile = File(exportDir, "${slugTitle}.html")
        val htmlContent = renderSelfContainedHtml(
            title = title.ifBlank { builtSlides.firstOrNull()?.title ?: "Presentación" },
            slides = builtSlides,
            accentHex = themeAccentHex,
        )
        htmlFile.writeText(htmlContent, Charsets.UTF_8)

        val verification = verifyExportedDeck(htmlFile, expectedSlideCount = builtSlides.size)
        val totalEmbedded = builtSlides.sumOf { it.embeddedImages.size }

        GeneratedDeckResult(
            deckId = deckId,
            title = title.ifBlank { "Presentación" },
            slides = builtSlides,
            exportedHtmlFile = htmlFile,
            verification = verification,
            totalEmbeddedImages = totalEmbedded,
            retrievedImages = retrievedCount,
            generatedVisuals = generatedCount,
        )
    }

    internal fun parseSingleSlide(
        index: Int,
        total: Int,
        rawMarkdown: String,
        deckTitle: String,
    ): SlideItem {
        val cleanText = PresentationContentParser.stripImageDirectives(rawMarkdown)
        val lines = cleanText.lines().map { it.trim() }.filter { it.isNotEmpty() }

        var heading = ""
        var subtitle = ""
        val bullets = mutableListOf<String>()
        val bodyLines = mutableListOf<String>()
        val chartLabels = mutableListOf<String>()
        val chartValues = mutableListOf<Float>()

        for (line in lines) {
            when {
                line.startsWith("# ") && heading.isEmpty() -> heading = line.removePrefix("# ").trim()
                line.startsWith("## ") && heading.isEmpty() -> heading = line.removePrefix("## ").trim()
                line.startsWith("### ") && heading.isEmpty() -> heading = line.removePrefix("### ").trim()
                line.startsWith("## ") && subtitle.isEmpty() -> subtitle = line.removePrefix("## ").trim()
                line.startsWith("### ") && subtitle.isEmpty() -> subtitle = line.removePrefix("### ").trim()
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> {
                    val item = line.drop(2).trim()
                    bullets += item
                    extractMetricPair(item)?.let { (label, value) ->
                        chartLabels += label
                        chartValues += value
                    }
                }
                Regex("^\\d+\\.\\s+").containsMatchIn(line) -> {
                    val item = line.substringAfter(".").trim()
                    bullets += item
                    extractMetricPair(item)?.let { (label, value) ->
                        chartLabels += label
                        chartValues += value
                    }
                }
                else -> {
                    if (subtitle.isEmpty() && bullets.isEmpty() && bodyLines.isEmpty() && line.length <= 120) {
                        subtitle = line
                    } else {
                        bodyLines += line
                        extractMetricPair(line)?.let { (label, value) ->
                            chartLabels += label
                            chartValues += value
                        }
                    }
                }
            }
        }

        val finalTitle = heading.ifBlank {
            if (index == 0) deckTitle.ifBlank { "Presentación" } else "Diapositiva ${index + 1}"
        }
        val layout = when {
            index == 0 -> SlideLayout.COVER
            index == total - 1 && total >= 3 && (
                "conclus" in finalTitle.lowercase() ||
                    "resumen" in finalTitle.lowercase() ||
                    "gracias" in finalTitle.lowercase() ||
                    "cierre" in finalTitle.lowercase() ||
                    "próximos" in finalTitle.lowercase()
                ) -> SlideLayout.CLOSING
            chartValues.size >= 2 -> SlideLayout.DATA_VISUAL
            bullets.isEmpty() && bodyLines.size <= 2 -> SlideLayout.HERO_IMAGE
            index % 2 == 1 -> SlideLayout.SPLIT_RIGHT_IMAGE
            else -> SlideLayout.SPLIT_LEFT_IMAGE
        }

        val directives = PresentationContentParser.extractImageDirectives(rawMarkdown)
        val prompt = directives.firstOrNull() ?: "$finalTitle ${subtitle.take(40)}".trim()

        return SlideItem(
            index = index,
            title = finalTitle,
            subtitle = subtitle,
            bodyMarkdown = cleanText,
            bullets = bullets,
            layout = layout,
            imagePrompt = prompt,
            chartLabels = chartLabels.take(6),
            chartValues = chartValues.take(6),
        )
    }

    private fun extractMetricPair(line: String): Pair<String, Float>? {
        val clean = line.replace("**", "").trim()
        val match = Regex("^([^:–-]{2,28})[:–-]\\s*([0-9]+(?:[.,][0-9]+)?)\\s*(%|k|K|M|x|pts|USD|EUR|CLP|ms|s)?").find(clean)
            ?: return null
        val label = match.groupValues[1].trim()
        val numStr = match.groupValues[2].replace(',', '.')
        val value = numStr.toFloatOrNull() ?: return null
        if (value <= 0f) return null
        return label to value
    }

    private fun resolveImageFromRef(
        ref: String,
        alt: String,
        outDir: File,
        baseName: String,
        allowNetwork: Boolean,
    ): EmbeddedSlideImage? {
        val cleanRef = ref.trim()
        if (cleanRef.isEmpty()) return null

        // Data URI directa
        if (cleanRef.startsWith("data:image/", ignoreCase = true)) {
            return runCatching {
                val mime = cleanRef.substringAfter("data:").substringBefore(";").lowercase()
                val base64Part = cleanRef.substringAfter("base64,", "")
                val bytes = Base64.getDecoder().decode(base64Part.replace(Regex("\\s+"), ""))
                saveNormalizedImageBytes(bytes, alt, outDir, baseName, mime, origin = "local", sourceUrl = "")
            }.getOrNull()
        }

        // Ruta local / workspace
        val localCandidate = when {
            cleanRef.startsWith("file://") -> File(URI(cleanRef))
            cleanRef.startsWith("/") -> File(cleanRef)
            workspaceDir != null -> File(workspaceDir, cleanRef.removePrefix("workspace/"))
            else -> null
        }
        if (localCandidate != null && localCandidate.isFile && localCandidate.canRead()) {
            return runCatching {
                val bytes = localCandidate.readBytes()
                val mime = guessMime(localCandidate.name)
                saveNormalizedImageBytes(bytes, alt, outDir, baseName, mime, origin = "local", sourceUrl = "")
            }.getOrNull()
        }

        // URL remota http(s)
        if (allowNetwork && (cleanRef.startsWith("https://", ignoreCase = true) || cleanRef.startsWith("http://", ignoreCase = true))) {
            return downloadAndSaveImage(cleanRef, alt, outDir, baseName, origin = "downloaded")
        }

        return null
    }

    private fun fetchWikimediaImage(
        query: String,
        alt: String,
        outDir: File,
        baseName: String,
    ): EmbeddedSlideImage? {
        val cleanQuery = query.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").trim().take(80)
        if (cleanQuery.length < 3) return null
        return runCatching {
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=$encoded&gsrnamespace=6&gsrlimit=4&prop=imageinfo&iiprop=url|mime|size&iiurlwidth=960&format=json"
            val conn = (URI(apiUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "MUR-Android/2.0 (Educational Presentation Engine)")
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val root = JSONObject(body)
            val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return@runCatching null
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val infoArr = page.optJSONArray("imageinfo") ?: continue
                if (infoArr.length() == 0) continue
                val info = infoArr.getJSONObject(0)
                val mime = info.optString("mime", "").lowercase()
                if (mime != "image/jpeg" && mime != "image/png" && mime != "image/webp") continue
                val thumbUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                if (thumbUrl.isBlank()) continue
                val saved = downloadAndSaveImage(thumbUrl, alt, outDir, baseName, origin = "wikimedia")
                if (saved != null) return@runCatching saved
            }
            null
        }.getOrNull()
    }

    private fun downloadAndSaveImage(
        rawUrl: String,
        alt: String,
        outDir: File,
        baseName: String,
        origin: String,
        redirectsLeft: Int = 3,
    ): EmbeddedSlideImage? {
        if (redirectsLeft < 0) return null
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host ?: return null
        if (isPrivateOrLoopbackHost(host)) return null

        return runCatching {
            val conn = (uri.toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 7_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "MUR-Android/2.0")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val next = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (next.isBlank()) return@runCatching null
                val resolvedNext = uri.resolve(next).toString()
                return@runCatching downloadAndSaveImage(resolvedNext, alt, outDir, baseName, origin, redirectsLeft - 1)
            }
            if (code !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (contentType.isNotEmpty() && !contentType.startsWith("image/")) {
                conn.disconnect()
                return@runCatching null
            }
            val bytes = readCappedBytes(conn.inputStream, MAX_IMAGE_BYTES)
            conn.disconnect()
            if (bytes.isEmpty()) return@runCatching null
            val mime = if (contentType.startsWith("image/")) contentType else "image/jpeg"
            saveNormalizedImageBytes(bytes, alt, outDir, baseName, mime, origin = origin, sourceUrl = rawUrl)
        }.getOrNull()
    }

    private fun saveNormalizedImageBytes(
        rawBytes: ByteArray,
        alt: String,
        outDir: File,
        baseName: String,
        mime: String,
        origin: String,
        sourceUrl: String,
    ): EmbeddedSlideImage? {
        val decoded = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null
            var sample = 1
            while (srcW / sample > MAX_EMBED_WIDTH_PX || srcH / sample > MAX_EMBED_HEIGHT_PX) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        }.getOrNull()

        return if (decoded != null) {
            val usePng = mime == "image/png"
            val ext = if (usePng) "png" else "jpg"
            val finalMime = if (usePng) "image/png" else "image/jpeg"
            val outFile = File(outDir, "$baseName.$ext")
            val baos = ByteArrayOutputStream()
            if (usePng) {
                decoded.compress(Bitmap.CompressFormat.PNG, 100, baos)
            } else {
                decoded.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            }
            val compressed = baos.toByteArray()
            outFile.writeBytes(compressed)
            val w = decoded.width
            val h = decoded.height
            decoded.recycle()
            EmbeddedSlideImage(
                id = baseName,
                alt = alt.ifBlank { "Imagen de presentación" },
                localPath = outFile.absolutePath,
                mimeType = finalMime,
                origin = origin,
                sourceUrl = sourceUrl,
                widthPx = w,
                heightPx = h,
                byteSize = compressed.size.toLong(),
            )
        } else {
            // En entorno JVM (Robolectric) BitmapFactory puede devolver null para bytes sintéticos;
            // verificamos firma mínima de imagen para no descartar archivos válidos.
            if (rawBytes.size >= 16 && hasKnownImageMagic(rawBytes)) {
                val ext = when {
                    mime.contains("png") -> "png"
                    mime.contains("webp") -> "webp"
                    else -> "jpg"
                }
                val outFile = File(outDir, "$baseName.$ext")
                outFile.writeBytes(rawBytes)
                EmbeddedSlideImage(
                    id = baseName,
                    alt = alt.ifBlank { "Imagen de presentación" },
                    localPath = outFile.absolutePath,
                    mimeType = mime.ifBlank { "image/png" },
                    origin = origin,
                    sourceUrl = sourceUrl,
                    byteSize = rawBytes.size.toLong(),
                )
            } else null
        }
    }

    /**
     * Genera una pieza visual real en PNG (infografía editorial, gráfico de barras o portada geométrica)
     * directamente en el dispositivo para que ninguna diapositiva quede sin recurso visual embebido.
     */
    internal fun renderSlideVisualPng(
        slide: SlideItem,
        totalSlides: Int,
        outDir: File,
        baseName: String,
        accentHex: String = "#5EEAD4",
    ): EmbeddedSlideImage {
        val width = 960
        val height = 540
        val outFile = File(outDir, "$baseName.png")

        val rendered = runCatching {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            val accentColor = runCatching { Color.parseColor(accentHex) }.getOrDefault(Color.rgb(94, 234, 212))
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(Color.rgb(12, 18, 28), Color.rgb(20, 32, 46), Color.rgb(14, 22, 34)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // Halo geométrico decorativo
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            }
            canvas.drawCircle(width * 0.85f, height * 0.18f, 190f, glowPaint)
            val glow2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(28, 217, 119, 87)
            }
            canvas.drawCircle(width * 0.12f, height * 0.86f, 150f, glow2)

            // Borde sutil editorial
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                color = Color.argb(95, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            }
            canvas.drawRoundRect(RectF(26f, 26f, width - 26f, height - 26f), 28f, 28f, borderPaint)

            // Chip superior con índice de diapositiva
            val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(45, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            }
            canvas.drawRoundRect(RectF(56f, 52f, 260f, 92f), 20f, 20f, chipPaint)
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("DIAPOSITIVA ${slide.index + 1}/$totalSlides", 76f, 79f, labelPaint)

            // Contenido gráfico: gráfico de barras si hay métricas, o mapa visual de puntos clave
            if (slide.chartValues.size >= 2) {
                drawBarChart(canvas, slide.chartLabels, slide.chartValues, accentColor)
            } else {
                drawConceptVisual(canvas, slide, accentColor)
            }

            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            val bytes = baos.toByteArray()
            bmp.recycle()
            bytes
        }.getOrNull()

        val finalBytes = if (rendered != null && rendered.size > 64) {
            rendered
        } else {
            // Respaldo PNG válido mínimo (1x1 RGBA) en caso de entorno sin implementación nativa de Skia/Bitmap
            FALLBACK_PNG_BYTES
        }
        outFile.writeBytes(finalBytes)

        return EmbeddedSlideImage(
            id = baseName,
            alt = slide.title,
            localPath = outFile.absolutePath,
            mimeType = "image/png",
            origin = "generated",
            widthPx = if (rendered != null && rendered.size > 64) width else 1,
            heightPx = if (rendered != null && rendered.size > 64) height else 1,
            byteSize = finalBytes.size.toLong(),
        )
    }

    private fun drawBarChart(canvas: Canvas, labels: List<String>, values: List<Float>, accentColor: Int) {
        val count = min(labels.size, values.size).coerceAtMost(6)
        if (count == 0) return
        val maxVal = values.take(count).maxOrNull()?.coerceAtLeast(1f) ?: 1f

        val chartLeft = 80f
        val chartRight = 880f
        val chartTop = 140f
        val chartBottom = 430f
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 226, 232, 240)
            strokeWidth = 2f
        }
        canvas.drawLine(chartLeft, chartBottom, chartRight, chartBottom, axisPaint)

        val slotW = (chartRight - chartLeft) / count
        val barW = slotW * 0.56f
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(241, 245, 249)
            textSize = 22f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(180, 194, 210)
            textSize = 18f
            textAlign = Paint.Align.CENTER
        }

        for (i in 0 until count) {
            val v = values[i]
            val ratio = (v / maxVal).coerceIn(0.08f, 1f)
            val barH = (chartBottom - chartTop - 36f) * ratio
            val cx = chartLeft + slotW * i + slotW / 2f
            val rect = RectF(cx - barW / 2f, chartBottom - barH, cx + barW / 2f, chartBottom - 2f)
            barPaint.shader = LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                accentColor,
                Color.argb(140, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(rect, 12f, 12f, barPaint)
            val formattedVal = if (abs(v - v.toInt()) < 0.01f) v.toInt().toString() else String.format(Locale.US, "%.1f", v)
            canvas.drawText(formattedVal, cx, rect.top - 12f, valPaint)
            canvas.drawText(labels[i].take(14), cx, chartBottom + 32f, lblPaint)
        }
    }

    private fun drawConceptVisual(canvas: Canvas, slide: SlideItem, accentColor: Int) {
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(244, 240, 232)
            textSize = 36f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(176, 190, 206)
            textSize = 22f
        }
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(36, 255, 255, 255)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
        }

        // Título envuelto en máximo 2 líneas
        val titleLines = wrapText(slide.title, maxChars = 34).take(2)
        var y = 165f
        titleLines.forEach { ln ->
            canvas.drawText(ln, 60f, y, titlePaint)
            y += 46f
        }

        if (slide.subtitle.isNotBlank()) {
            canvas.drawText(slide.subtitle.take(58), 60f, y + 6f, subPaint)
            y += 46f
        } else {
            y += 18f
        }

        val items = slide.bullets.take(3)
        if (items.isNotEmpty()) {
            var cardY = max(y + 12f, 255f)
            items.forEachIndexed { idx, text ->
                if (cardY + 62f < 490f) {
                    canvas.drawRoundRect(RectF(60f, cardY, 900f, cardY + 58f), 14f, 14f, cardPaint)
                    canvas.drawCircle(92f, cardY + 29f, 9f, dotPaint)
                    canvas.drawText(text.replace("**", "").take(56), 118f, cardY + 36f, subPaint)
                    cardY += 72f
                }
            }
        } else {
            // Ilustración geométrica minimalista para portada/hero
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(110, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            }
            for (i in 0..4) {
                val h = 44f + (i * 22f)
                val x = 60f + i * 165f
                canvas.drawRoundRect(RectF(x, 468f - h, x + 130f, 468f), 16f, 16f, barPaint)
            }
        }
    }

    /**
     * Renderiza un archivo HTML5 autónomo (100% offline):
     * todas las imágenes están incrustadas como Data URIs base64.
     */
    internal fun renderSelfContainedHtml(
        title: String,
        slides: List<SlideItem>,
        accentHex: String = "#5EEAD4",
    ): String {
        val safeTitle = escapeHtml(title)
        val slidesHtml = slides.joinToString("\n") { slide ->
            val img = slide.embeddedImages.firstOrNull()
            val dataUri = img?.let { toBase64DataUri(it) }.orEmpty()
            val imgBlock = if (dataUri.isNotBlank()) {
                """<figure class="media"><img src="$dataUri" alt="${escapeHtml(img!!.alt)}" /></figure>"""
            } else ""

            val bulletsHtml = if (slide.bullets.isNotEmpty()) {
                "<ul>" + slide.bullets.joinToString("") { "<li>${formatInlineHtml(it)}</li>" } + "</ul>"
            } else ""

            val chartSvg = if (slide.chartValues.size >= 2) buildInlineSvgChart(slide, accentHex) else ""

            val layoutClass = when (slide.layout) {
                SlideLayout.COVER -> "layout-cover"
                SlideLayout.SPLIT_LEFT_IMAGE -> "layout-split-left"
                SlideLayout.SPLIT_RIGHT_IMAGE -> "layout-split-right"
                SlideLayout.HERO_IMAGE -> "layout-hero"
                SlideLayout.DATA_VISUAL -> "layout-data"
                SlideLayout.CLOSING -> "layout-closing"
            }

            """
            <section class="slide $layoutClass" data-slide="${slide.index + 1}">
              <div class="slide-inner">
                <div class="text-col">
                  <div class="badge">DIAPOSITIVA ${slide.index + 1} DE ${slides.size}</div>
                  <h2>${escapeHtml(slide.title)}</h2>
                  ${if (slide.subtitle.isNotBlank()) "<p class=\"subtitle\">${formatInlineHtml(slide.subtitle)}</p>" else ""}
                  $bulletsHtml
                  $chartSvg
                </div>
                $imgBlock
              </div>
            </section>
            """.trimIndent()
        }

        return """
        <!DOCTYPE html>
        <html lang="es">
        <head>
          <meta charset="UTF-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1.0" />
          <title>$safeTitle</title>
          <style>
            :root { --bg: #0c121c; --card: #141f2e; --bone: #f4f0e8; --muted: #9eb0c4; --accent: $accentHex; --line: rgba(255,255,255,0.12); }
            * { box-sizing: border-box; margin: 0; padding: 0; }
            body { background: var(--bg); color: var(--bone); font-family: system-ui, -apple-system, sans-serif; height: 100vh; display: flex; flex-direction: column; overflow: hidden; }
            .deck { flex: 1; position: relative; display: flex; align-items: center; justify-content: center; padding: 20px; }
            .slide { display: none; width: 100%; max-width: 1120px; aspect-ratio: 16/9; background: linear-gradient(145deg, #131d2c, #0f1724); border: 1px solid var(--line); border-radius: 22px; padding: 36px; box-shadow: 0 24px 60px rgba(0,0,0,0.45); overflow: hidden; }
            .slide.active { display: flex; }
            .slide-inner { display: grid; grid-template-columns: 1.05fr 0.95fr; gap: 28px; width: 100%; align-items: center; }
            .layout-split-left .media { order: -1; }
            .layout-cover .slide-inner, .layout-hero .slide-inner, .layout-closing .slide-inner { grid-template-columns: 1fr 1fr; }
            .badge { display: inline-block; color: var(--accent); font-size: 11px; letter-spacing: 0.1em; font-weight: 700; background: rgba(94,234,212,0.12); border: 1px solid rgba(94,234,212,0.3); padding: 4px 10px; border-radius: 999px; margin-bottom: 14px; }
            h2 { font-family: Georgia, serif; font-size: clamp(22px, 3vw, 38px); line-height: 1.15; margin-bottom: 12px; color: var(--bone); }
            .subtitle { color: var(--muted); font-size: clamp(13px, 1.5vw, 18px); line-height: 1.45; margin-bottom: 14px; }
            ul { list-style: none; display: flex; flex-direction: column; gap: 10px; margin-top: 8px; }
            li { font-size: clamp(13px, 1.4vw, 17px); line-height: 1.4; padding-left: 18px; position: relative; color: #e8e3d9; }
            li::before { content: ""; position: absolute; left: 0; top: 0.52em; width: 7px; height: 7px; border-radius: 50%; background: var(--accent); }
            .media { width: 100%; height: 100%; max-height: 100%; border-radius: 16px; overflow: hidden; border: 1px solid var(--line); background: #0a0f18; display: flex; align-items: center; justify-content: center; }
            .media img { width: 100%; height: 100%; object-fit: cover; display: block; }
            .svg-chart { margin-top: 14px; width: 100%; max-height: 150px; }
            .controls { display: flex; align-items: center; justify-content: space-between; padding: 12px 24px; border-top: 1px solid var(--line); background: rgba(12,18,28,0.92); }
            button { background: var(--card); color: var(--bone); border: 1px solid var(--line); padding: 10px 18px; border-radius: 12px; font-weight: 600; cursor: pointer; }
            button:disabled { opacity: 0.35; cursor: not-allowed; }
            #counter { color: var(--accent); font-size: 13px; font-weight: 600; }
            @media (max-width: 720px) {
              .slide { aspect-ratio: auto; max-height: 82vh; overflow-y: auto; padding: 20px; }
              .slide-inner { grid-template-columns: 1fr; }
              .media { max-height: 220px; }
            }
          </style>
        </head>
        <body>
          <main class="deck">$slidesHtml</main>
          <footer class="controls">
            <button id="prevBtn" onclick="move(-1)">← Anterior</button>
            <span id="counter">1 / ${slides.size}</span>
            <button id="nextBtn" onclick="move(1)">Siguiente →</button>
          </footer>
          <script>
            const slides = Array.from(document.querySelectorAll('.slide'));
            let cur = 0;
            function show(i) {
              cur = Math.max(0, Math.min(slides.length - 1, i));
              slides.forEach((s, idx) => s.classList.toggle('active', idx === cur));
              document.getElementById('counter').textContent = (cur + 1) + ' / ' + slides.length;
              document.getElementById('prevBtn').disabled = cur === 0;
              document.getElementById('nextBtn').disabled = cur === slides.length - 1;
            }
            function move(d) { show(cur + d); }
            window.addEventListener('keydown', e => {
              if (e.key === 'ArrowRight' || e.key === ' ') move(1);
              if (e.key === 'ArrowLeft') move(-1);
            });
            show(0);
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    private fun buildInlineSvgChart(slide: SlideItem, accentHex: String): String {
        val count = min(slide.chartLabels.size, slide.chartValues.size).coerceAtMost(5)
        if (count < 2) return ""
        val maxVal = slide.chartValues.take(count).maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val barW = 54
        val gap = 22
        val totalW = count * (barW + gap)
        val bars = (0 until count).joinToString("") { i ->
            val v = slide.chartValues[i]
            val h = ((v / maxVal) * 76f).toInt().coerceAtLeast(8)
            val x = i * (barW + gap)
            val y = 92 - h
            val lbl = escapeHtml(slide.chartLabels[i].take(9))
            """<rect x="$x" y="$y" width="$barW" height="$h" rx="6" fill="$accentHex" opacity="0.88"/><text x="${x + barW / 2}" y="${y - 4}" fill="#f4f0e8" font-size="10" text-anchor="middle">${v.toInt()}</text><text x="${x + barW / 2}" y="108" fill="#9eb0c4" font-size="9" text-anchor="middle">$lbl</text>"""
        }
        return """<svg class="svg-chart" viewBox="0 0 $totalW 116" xmlns="http://www.w3.org/2000/svg">$bars</svg>"""
    }

    /**
     * Gate de verificación real del archivo de presentación exportado:
     * comprueba integridad, recuento de diapositivas, decodificación de todas las imágenes Base64
     * y ausencia total de etiquetas `<img src="http...">` externas.
     */
    fun verifyExportedDeck(htmlFile: File, expectedSlideCount: Int): DeckVerificationReport {
        if (!htmlFile.isFile || !htmlFile.canRead()) {
            return DeckVerificationReport(
                verified = false,
                htmlFilePath = htmlFile.absolutePath,
                fileSizeBytes = 0L,
                slideCount = 0,
                embeddedImageCount = 0,
                externalImgTagsFound = 0,
                decodedImageFailures = 0,
                summary = "El archivo de presentación no existe o no se puede leer.",
            )
        }
        val html = htmlFile.readText(Charsets.UTF_8)
        val fileSize = htmlFile.length()
        val slideMatches = Regex("<section\\s+class=\"slide ").findAll(html).count()
        val externalImgs = Regex("<img[^>]+src=\"https?://", RegexOption.IGNORE_CASE).findAll(html).count()
        val embeddedMatches = Regex("src=\"data:image/[^;]+;base64,([^\"]+)\"").findAll(html).toList()

        var decodeFails = 0
        embeddedMatches.forEach { m ->
            val b64 = m.groupValues[1]
            val ok = runCatching { Base64.getDecoder().decode(b64.replace(Regex("\\s+"), "")).isNotEmpty() }.getOrDefault(false)
            if (!ok) decodeFails++
        }

        val verified = fileSize > 500L &&
            slideMatches >= expectedSlideCount.coerceAtLeast(1) &&
            embeddedMatches.isNotEmpty() &&
            externalImgs == 0 &&
            decodeFails == 0

        val summary = buildString {
            if (verified) {
                append("Verificada: $slideMatches diapositiva(s), ${embeddedMatches.size} imagen(es) incrustada(s) offline (${fileSize / 1024} KB).")
            } else {
                append("Verificación incompleta: ")
                if (slideMatches < expectedSlideCount) append("diapositivas $slideMatches/$expectedSlideCount; ")
                if (embeddedMatches.isEmpty()) append("sin imágenes incrustadas; ")
                if (externalImgs > 0) append("$externalImgs enlace(s) externo(s) sin incrustar; ")
                if (decodeFails > 0) append("$decodeFails imagen(es) corrupta(s); ")
            }
        }

        return DeckVerificationReport(
            verified = verified,
            htmlFilePath = htmlFile.absolutePath,
            fileSizeBytes = fileSize,
            slideCount = slideMatches,
            embeddedImageCount = embeddedMatches.size,
            externalImgTagsFound = externalImgs,
            decodedImageFailures = decodeFails,
            summary = summary.trim(),
        )
    }

    private fun toBase64DataUri(img: EmbeddedSlideImage): String {
        val f = File(img.localPath)
        if (!f.isFile) return ""
        val bytes = f.readBytes()
        val b64 = Base64.getEncoder().encodeToString(bytes)
        return "data:${img.mimeType};base64,$b64"
    }

    private fun hasKnownImageMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        // PNG
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return true
        // JPEG
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return true
        // WEBP / RIFF
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()) return true
        return false
    }

    private fun readCappedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) throw IllegalStateException("Imagen supera el límite permitido (${maxBytes / 1024} KB).")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun isPrivateOrLoopbackHost(host: String): Boolean {
        val lower = host.lowercase()
        if (lower == "localhost" || lower == "127.0.0.1" || lower == "::1" || lower.endsWith(".local")) return true
        return runCatching {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress
        }.getOrDefault(false)
    }

    private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }

    private fun wrapText(text: String, maxChars: Int): List<String> {
        val words = text.trim().split(Regex("\\s+"))
        val lines = mutableListOf<String>()
        var cur = ""
        for (w in words) {
            if (cur.isEmpty()) cur = w
            else if (cur.length + 1 + w.length <= maxChars) cur += " $w"
            else {
                lines += cur
                cur = w
            }
        }
        if (cur.isNotEmpty()) lines += cur
        return lines
    }

    private fun formatInlineHtml(raw: String): String {
        val escaped = escapeHtml(raw)
        return escaped.replace(Regex("\\*\\*([^*]+)\\*\\*"), "<strong>$1</strong>")
    }

    private fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    private fun sanitizeSlug(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "deck" }

    companion object {
        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        private const val MAX_EMBED_WIDTH_PX = 1024
        private const val MAX_EMBED_HEIGHT_PX = 768

        // PNG 1x1 teal válido usado únicamente como respaldo extremo en pruebas headless sin Skia
        private val FALLBACK_PNG_BYTES: ByteArray = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0D, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0xF8.toByte(), 0xCF.toByte(), 0xC0.toByte(), 0xF0.toByte(),
            0x1F, 0x00, 0x05, 0x00, 0x01, 0xFF.toByte(), 0x89.toByte(), 0x99.toByte(),
            0x3D, 0x1D, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45,
            0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
    }
}
