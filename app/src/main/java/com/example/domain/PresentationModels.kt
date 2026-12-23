package com.example.domain

import kotlinx.serialization.Serializable

enum class PresentationSourceKind(val id: String, val badgeLabel: String) {
    AUTO("auto", "En vivo"),
    BROWSER("browser", "Web / Video"),
    DOCUMENT("document", "Documento"),
    CODE("code", "Código"),
    SLIDES("slides", "Diapositivas"),
    FILE("file", "Archivo PC"),
    ;

    companion object {
        fun fromId(raw: String?): PresentationSourceKind = when (raw?.trim()?.lowercase()) {
            "browser", "web", "video", "youtube" -> BROWSER
            "document", "doc", "markdown", "notes", "texto" -> DOCUMENT
            "code", "codigo", "código", "script" -> CODE
            "slides", "diapositivas", "presentacion", "presentación" -> SLIDES
            "file", "archivo", "pc" -> FILE
            else -> AUTO
        }
    }
}

@Serializable
enum class SlideLayout(val id: String) {
    COVER("cover"),
    SPLIT_RIGHT_IMAGE("split_right_image"),
    SPLIT_LEFT_IMAGE("split_left_image"),
    HERO_IMAGE("hero_image"),
    DATA_VISUAL("data_visual"),
    CLOSING("closing"),
}

@Serializable
data class EmbeddedSlideImage(
    val id: String,
    val alt: String,
    val localPath: String,
    val mimeType: String = "image/jpeg",
    val origin: String = "generated", // downloaded | wikimedia | local | generated
    val sourceUrl: String = "",
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val byteSize: Long = 0L,
)

@Serializable
data class SlideItem(
    val index: Int,
    val title: String,
    val subtitle: String = "",
    val bodyMarkdown: String = "",
    val bullets: List<String> = emptyList(),
    val layout: SlideLayout = SlideLayout.SPLIT_RIGHT_IMAGE,
    val imagePrompt: String = "",
    val embeddedImages: List<EmbeddedSlideImage> = emptyList(),
    val chartLabels: List<String> = emptyList(),
    val chartValues: List<Float> = emptyList(),
)

data class PresentationRequest(
    val active: Boolean,
    val title: String? = null,
    val content: String? = null,
    val url: String? = null,
    val filePath: String? = null,
    val contentType: PresentationSourceKind = PresentationSourceKind.AUTO,
)

data class PresentationContent(
    val title: String = "",
    val body: String = "",
    val url: String = "",
    val filePath: String = "",
    val kind: PresentationSourceKind = PresentationSourceKind.AUTO,
    val slides: List<String> = emptyList(),
    val structuredSlides: List<SlideItem> = emptyList(),
    val currentSlideIndex: Int = 0,
    val sourceLabel: String = "",
    val exportedHtmlPath: String = "",
    val embeddedImageCount: Int = 0,
    val verifiedOffline: Boolean = false,
    val verificationNote: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

object PresentationContentParser {
    private val SLIDE_SEPARATOR_REGEX = Regex("(?m)^\\s*-{3,}\\s*$")
    private val MARKDOWN_IMAGE_REGEX = Regex("!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)")
    private val IMAGE_DIRECTIVE_REGEX = Regex("(?i)\\[(?:imagen|image|img|foto|visual)\\s*:\\s*([^\\]]+)\\]")
    private val CODE_HINT_REGEX = Regex(
        "\\b(fun |class |def |import |const |let |var |function |SELECT |public |private |#include|package )\\b",
    )

    fun splitSlides(rawText: String): List<String> {
        val clean = rawText.trim()
        if (clean.isEmpty()) return emptyList()
        val parts = SLIDE_SEPARATOR_REGEX.split(clean)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.size >= 2) parts else listOf(clean)
    }

    /** Extrae pares (alt, url/path) de imágenes Markdown `![alt](url)`. */
    fun extractImageRefs(markdown: String): List<Pair<String, String>> =
        MARKDOWN_IMAGE_REGEX.findAll(markdown).map { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        }.toList()

    /** Extrae directivas `[IMAGEN: descripción o consulta]` de una diapositiva. */
    fun extractImageDirectives(markdown: String): List<String> =
        IMAGE_DIRECTIVE_REGEX.findAll(markdown).map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.toList()

    /** Quita sintaxis de imagen y directivas para mostrar solo el texto limpio de la diapositiva. */
    fun stripImageDirectives(markdown: String): String =
        markdown
            .replace(MARKDOWN_IMAGE_REGEX, "")
            .replace(IMAGE_DIRECTIVE_REGEX, "")
            .lines()
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    fun inferKind(
        requested: PresentationSourceKind,
        url: String,
        filePath: String,
        body: String,
        slides: List<String>,
    ): PresentationSourceKind {
        if (requested != PresentationSourceKind.AUTO) {
            return if (requested == PresentationSourceKind.SLIDES && slides.size <= 1 && body.isNotBlank()) {
                PresentationSourceKind.DOCUMENT
            } else {
                requested
            }
        }
        val cleanUrl = url.trim()
        if (cleanUrl.isNotBlank() && !cleanUrl.equals("about:blank", ignoreCase = true)) {
            return PresentationSourceKind.BROWSER
        }
        val ext = filePath.trim().substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            return when (ext) {
                "html", "htm" -> PresentationSourceKind.BROWSER
                "js", "ts", "jsx", "tsx", "py", "kt", "java", "c", "cpp", "rs", "go", "sh", "sql", "json", "xml", "yaml", "yml", "css" ->
                    PresentationSourceKind.CODE
                else -> PresentationSourceKind.FILE
            }
        }
        if (slides.size >= 2) return PresentationSourceKind.SLIDES
        val trimmedBody = body.trim()
        if (trimmedBody.startsWith("```") || (trimmedBody.lines().size >= 3 && CODE_HINT_REGEX.containsMatchIn(trimmedBody))) {
            return PresentationSourceKind.CODE
        }
        return PresentationSourceKind.DOCUMENT
    }
}
