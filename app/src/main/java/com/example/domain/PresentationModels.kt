package com.example.domain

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
    val currentSlideIndex: Int = 0,
    val sourceLabel: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

object PresentationContentParser {
    private val SLIDE_SEPARATOR_REGEX = Regex("(?m)^\\s*-{3,}\\s*$")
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
