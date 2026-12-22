package com.example.capabilities.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Contenido extraído de forma acotada y segura desde un documento aprobado por el usuario.
 * Esta clase NUNCA se invoca hasta que existe consentimiento explícito o una regla ALLOW_ALWAYS.
 */
sealed class ExtractedDocumentPayload {
    data class Text(
        val text: String,
        val truncated: Boolean = false,
        val note: String = "",
    ) : ExtractedDocumentPayload()

    data class BinaryInline(
        val mimeType: String,
        val bytes: ByteArray,
        val pageCount: Int = 1,
        val fallbackNote: String = "",
    ) : ExtractedDocumentPayload()

    data class MultiImagePages(
        val images: List<ByteArray>,
        val totalPages: Int,
    ) : ExtractedDocumentPayload()
}

object DocumentTextExtractor {

    const val MAX_RAW_BYTES = 18 * 1024 * 1024 // 18 MB
    const val MAX_INLINE_PDF_BYTES = 2_500_000 // 2.5 MB; PDFs mayores se renderizan como páginas JPEG compactas
    const val MAX_ZIP_ENTRY_BYTES = 6 * 1024 * 1024 // 6 MB zip-bomb guard per XML entry
    const val MAX_EXTRACTED_CHARS = 28_000
    private const val MAX_IMAGE_DIM_PX = 1280
    private const val MAX_PDF_RENDER_PAGES = 3
    private const val EXTRACTION_TIMEOUT_MS = 15_000L

    suspend fun extractApprovedDocument(
        context: Context,
        doc: PendingSharedDocument,
    ): Result<ExtractedDocumentPayload> = withContext(Dispatchers.IO) {
        try {
            val payload = withTimeout(EXTRACTION_TIMEOUT_MS) {
                extractApprovedDocumentInternal(context, doc)
            }
            Result.success(payload)
        } catch (_: TimeoutCancellationException) {
            Result.failure(
                IllegalStateException("El archivo tardó demasiado en leerse. Verifica que esté descargado y no bloqueado."),
            )
        } catch (_: OutOfMemoryError) {
            Result.failure(
                IllegalStateException("El archivo es demasiado pesado para procesarlo en memoria."),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun extractApprovedDocumentInternal(
        context: Context,
        doc: PendingSharedDocument,
    ): ExtractedDocumentPayload {
            val uri = Uri.parse(doc.uriString)
            if (!SharedDocumentInbox.isSafeExternalUri(context, uri)) {
                throw SecurityException("Origen de archivo no permitido por seguridad.")
            }
            val lowerName = doc.displayName.lowercase()
            val lowerMime = doc.mimeType.lowercase()

            return when {
                lowerMime.startsWith("image/") -> {
                    val bytes = readBoundedBytes(context, uri, MAX_RAW_BYTES)
                    val jpeg = downscaleImageToJpeg(bytes)
                        ?: throw IllegalStateException("No se pudo decodificar la imagen.")
                    ExtractedDocumentPayload.BinaryInline(
                        mimeType = "image/jpeg",
                        bytes = jpeg,
                    )
                }
                lowerMime == "application/pdf" || lowerName.endsWith(".pdf") -> {
                    val bytes = readBoundedBytes(context, uri, MAX_RAW_BYTES)
                    if (bytes.size <= MAX_INLINE_PDF_BYTES && looksLikePdf(bytes)) {
                        val pageCount = countPdfPages(context, uri).coerceAtLeast(1)
                        ExtractedDocumentPayload.BinaryInline(
                            mimeType = "application/pdf",
                            bytes = bytes,
                            pageCount = pageCount,
                        )
                    } else {
                        val pages = renderPdfPagesToJpeg(context, uri, MAX_PDF_RENDER_PAGES)
                        if (pages.first.isEmpty()) {
                            throw IllegalStateException("El PDF es demasiado grande o está cifrado con contraseña.")
                        }
                        ExtractedDocumentPayload.MultiImagePages(
                            images = pages.first,
                            totalPages = pages.second,
                        )
                    }
                }
                lowerName.endsWith(".docx") || "wordprocessingml" in lowerMime -> {
                    val bytes = readBoundedBytes(context, uri, MAX_RAW_BYTES)
                    val text = extractDocxText(bytes)
                    truncateText(text)
                }
                lowerName.endsWith(".pptx") || "presentationml" in lowerMime -> {
                    val bytes = readBoundedBytes(context, uri, MAX_RAW_BYTES)
                    val text = extractPptxText(bytes)
                    truncateText(text)
                }
                lowerName.endsWith(".xlsx") || "spreadsheetml" in lowerMime -> {
                    val bytes = readBoundedBytes(context, uri, MAX_RAW_BYTES)
                    val text = extractXlsxText(bytes)
                    truncateText(text)
                }
                lowerName.endsWith(".doc") || lowerMime == "application/msword" ||
                    lowerName.endsWith(".xls") || lowerMime == "application/vnd.ms-excel" ||
                    lowerName.endsWith(".ppt") || lowerMime == "application/vnd.ms-powerpoint" -> {
                    throw IllegalStateException(
                        "Este formato antiguo (.doc/.xls/.ppt) no se puede leer directamente. Guárdalo como PDF o .docx/.xlsx/.pptx y compártelo de nuevo.",
                    )
                }
                else -> {
                    val bytes = readBoundedBytes(context, uri, 2 * 1024 * 1024)
                    if (looksLikePdf(bytes)) {
                        return@extractApprovedDocumentInternal ExtractedDocumentPayload.BinaryInline(
                            mimeType = "application/pdf",
                            bytes = bytes,
                            pageCount = countPdfPages(context, uri).coerceAtLeast(1),
                        )
                    }
                    if (looksLikeBinary(bytes)) {
                        throw IllegalStateException(
                            "Formato binario (${doc.typeBadge}) aún no soportado para lectura directa. Prueba con PDF, Word (.docx), Excel (.xlsx), PowerPoint (.pptx), texto o imagen.",
                        )
                    }
                    val raw = bytes.toString(Charsets.UTF_8)
                    val cleaned = if (lowerName.endsWith(".html") || lowerName.endsWith(".htm") || lowerMime == "text/html") {
                        stripHtml(raw)
                    } else {
                        raw
                    }
                    truncateText(cleaned)
                }
            }
    }

    internal fun extractDocxText(zipBytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    val xml = readZipEntryBounded(zip, MAX_ZIP_ENTRY_BYTES)
                    val text = xml
                        .replace(Regex("</w:p>"), "\n")
                        .replace(Regex("<w:tab/>"), "\t")
                        .replace(Regex("<w:br[^>]*/>"), "\n")
                        .replace(Regex("<[^>]+>"), "")
                    sb.append(decodeXmlEntities(text).trim())
                    break
                }
            }
        }
        val result = sb.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
        if (result.isBlank()) throw IllegalStateException("El archivo .docx no contiene texto legible.")
        return result
    }

    internal fun extractPptxText(zipBytes: ByteArray): String {
        val slideRegex = Regex("^ppt/slides/slide(\\d+)\\.xml$")
        val slides = sortedMapOf<Int, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val match = slideRegex.matchEntire(entry.name) ?: continue
                val num = match.groupValues[1].toIntOrNull() ?: continue
                val xml = readZipEntryBounded(zip, MAX_ZIP_ENTRY_BYTES)
                val text = decodeXmlEntities(
                    xml
                        .replace(Regex("</a:p>"), "\n")
                        .replace(Regex("<a:br[^>]*/>"), "\n")
                        .replace(Regex("<[^>]+>"), ""),
                ).lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                if (text.isNotBlank()) slides[num] = text
            }
        }
        if (slides.isEmpty()) throw IllegalStateException("El archivo .pptx no contiene texto legible.")
        return slides.entries.joinToString("\n\n") { (num, body) ->
            "--- Diapositiva $num ---\n$body"
        }
    }

    internal fun extractXlsxText(zipBytes: ByteArray): String {
        val sharedStrings = mutableListOf<String>()
        val sheets = sortedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when {
                    entry.name == "xl/sharedStrings.xml" -> {
                        val xml = readZipEntryBounded(zip, MAX_ZIP_ENTRY_BYTES)
                        val siRegex = Regex("<si[^>]*>(.*?)</si>", RegexOption.DOT_MATCHES_ALL)
                        for (m in siRegex.findAll(xml)) {
                            val t = decodeXmlEntities(m.groupValues[1].replace(Regex("<[^>]+>"), "")).trim()
                            sharedStrings += t
                        }
                    }
                    entry.name.startsWith("xl/worksheets/sheet") && entry.name.endsWith(".xml") -> {
                        sheets[entry.name] = readZipEntryBounded(zip, MAX_ZIP_ENTRY_BYTES)
                    }
                }
            }
        }
        if (sheets.isEmpty()) throw IllegalStateException("El archivo .xlsx no contiene hojas legibles.")
        val rowRegex = Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL)
        val cellRegex = Regex("<c([^>]*)>(.*?)</c>", RegexOption.DOT_MATCHES_ALL)
        val valueRegex = Regex("<v[^>]*>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)
        val inlineRegex = Regex("<is[^>]*>(.*?)</is>", RegexOption.DOT_MATCHES_ALL)

        return sheets.entries.take(4).joinToString("\n\n") { (name, xml) ->
            val label = name.substringAfterLast('/').removeSuffix(".xml")
            val rows = mutableListOf<String>()
            for (r in rowRegex.findAll(xml).take(120)) {
                val cells = mutableListOf<String>()
                for (c in cellRegex.findAll(r.groupValues[1])) {
                    val attrs = c.groupValues[1]
                    val inner = c.groupValues[2]
                    val rawVal = when {
                        "t=\"s\"" in attrs -> {
                            val idx = valueRegex.find(inner)?.groupValues?.get(1)?.toIntOrNull()
                            if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                        }
                        "t=\"inlineStr\"" in attrs -> {
                            inlineRegex.find(inner)?.groupValues?.get(1)
                                ?.replace(Regex("<[^>]+>"), "")
                                ?.let { decodeXmlEntities(it) }
                                .orEmpty()
                        }
                        else -> valueRegex.find(inner)?.groupValues?.get(1)?.let { decodeXmlEntities(it) }.orEmpty()
                    }.trim()
                    if (rawVal.isNotEmpty()) cells += rawVal
                }
                if (cells.isNotEmpty()) rows += cells.joinToString(" | ")
            }
            "--- Hoja $label ---\n${rows.joinToString("\n")}"
        }.trim().also {
            if (it.isBlank()) throw IllegalStateException("La hoja de cálculo está vacía.")
        }
    }

    internal fun stripHtml(html: String): String = decodeXmlEntities(
        html
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<(br|p|div|li|tr|h[1-6])[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " "),
    ).replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    internal fun looksLikePdf(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    internal fun looksLikeBinary(bytes: ByteArray): Boolean {
        val sample = bytes.take(512)
        if (sample.isEmpty()) return false
        val nullCount = sample.count { it == 0.toByte() }
        return nullCount > 2
    }

    private fun truncateText(raw: String): ExtractedDocumentPayload.Text {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw IllegalStateException("El documento está vacío.")
        return if (trimmed.length > MAX_EXTRACTED_CHARS) {
            ExtractedDocumentPayload.Text(
                text = trimmed.take(MAX_EXTRACTED_CHARS),
                truncated = true,
                note = "Documento extenso: se analizaron los primeros ${MAX_EXTRACTED_CHARS / 1000} mil caracteres.",
            )
        } else {
            ExtractedDocumentPayload.Text(text = trimmed)
        }
    }

    private fun decodeXmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#10;", "\n")
        .replace("&#13;", "\n")
        .replace("&#9;", "\t")

    private fun readZipEntryBounded(stream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("El documento interno excede el límite de seguridad permitido.")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private suspend fun readBoundedBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Android no otorgó permiso temporal para leer este archivo.")
        val coroutineCtx = currentCoroutineContext()
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            var total = 0
            while (true) {
                coroutineCtx.ensureActive()
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("El archivo supera el límite seguro de ${maxBytes / (1024 * 1024)} MB.")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    private fun downscaleImageToJpeg(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_DIM_PX || bounds.outHeight / sample > MAX_IMAGE_DIM_PX) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return try {
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                out.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun countPdfPages(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { it.pageCount }
        } ?: 0
    }.getOrDefault(0)

    private suspend fun renderPdfPagesToJpeg(
        context: Context,
        uri: Uri,
        maxPages: Int,
    ): Pair<List<ByteArray>, Int> {
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return emptyList<ByteArray>() to 0
        val coroutineCtx = currentCoroutineContext()
        return pfd.use {
            PdfRenderer(it).use { renderer ->
                val total = renderer.pageCount
                val pages = mutableListOf<ByteArray>()
                val count = total.coerceAtMost(maxPages)
                for (i in 0 until count) {
                    coroutineCtx.ensureActive()
                    renderer.openPage(i).use { page ->
                        val scale = (MAX_IMAGE_DIM_PX.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1))
                            .coerceAtMost(2f)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(android.graphics.Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val jpeg = ByteArrayOutputStream().use { out ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                                out.toByteArray()
                            }
                            pages += jpeg
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
                pages to total
            }
        }
    }
}
