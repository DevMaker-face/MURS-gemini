package com.example.capabilities.pc

/**
 * Markdown mínimo que entiende la PC de MUR: títulos, listas, párrafos,
 * bloques de código y formato en línea (negrita, cursiva, código). Suficiente
 * para convertir contenido de MUR en documentos Word y PDF reales.
 */
sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Bullet(val text: String, val indent: Int = 0) : MdBlock()
    data class CodeLine(val text: String) : MdBlock()
}

/** Trozo de texto con formato en línea. */
data class MdRun(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

object MarkdownLite {

    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^([ \\t]*)([-*+])\\s+(.*)$")
    private val INLINE = Regex("(`[^`]+`)|(\\*\\*[^*]+\\*\\*)|(\\*[^*]+\\*)")

    /** Convierte Markdown en bloques; los párrafos agrupan líneas consecutivas. */
    fun parse(markdown: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val paragraph = StringBuilder()
        var inCode = false

        fun flushParagraph() {
            val text = paragraph.toString().trim().replace(Regex("\\s+"), " ")
            if (text.isNotEmpty()) blocks += MdBlock.Paragraph(text)
            paragraph.setLength(0)
        }

        markdown.replace("\r\n", "\n").split("\n").forEach { rawLine ->
            val line = rawLine.trimEnd()
            when {
                line.trimStart().startsWith("```") -> {
                    flushParagraph()
                    inCode = !inCode
                }

                inCode -> blocks += MdBlock.CodeLine(rawLine)

                line.isBlank() -> flushParagraph()

                else -> {
                    val heading = HEADING.find(line)
                    val bullet = BULLET.find(line)
                    when {
                        heading != null -> {
                            flushParagraph()
                            blocks += MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim())
                        }

                        bullet != null -> {
                            flushParagraph()
                            val indent = (bullet.groupValues[1].replace("\t", "  ").length / 2).coerceAtMost(4)
                            blocks += MdBlock.Bullet(bullet.groupValues[3].trim(), indent)
                        }

                        else -> {
                            if (paragraph.isNotEmpty()) paragraph.append(' ')
                            paragraph.append(line.trim())
                        }
                    }
                }
            }
        }
        flushParagraph()
        return blocks
    }

    /** Divide texto plano en trozos con negrita/cursiva/código en línea. */
    fun runs(text: String): List<MdRun> {
        val out = mutableListOf<MdRun>()
        var cursor = 0
        INLINE.findAll(text).forEach { match ->
            if (match.range.first > cursor) {
                out += MdRun(text.substring(cursor, match.range.first))
            }
            val value = match.value
            out += when {
                value.startsWith("`") -> MdRun(value.trim('`'), code = true)
                value.startsWith("**") -> MdRun(value.removeSurrounding("**"), bold = true)
                else -> MdRun(value.trim('*'), italic = true)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) out += MdRun(text.substring(cursor))
        return out.ifEmpty { listOf(MdRun(text)) }
    }

    /** Texto plano de un bloque (para PDF y vistas simples). */
    fun plain(block: MdBlock): String = when (block) {
        is MdBlock.Heading -> block.text
        is MdBlock.Paragraph -> block.text
        is MdBlock.Bullet -> block.text
        is MdBlock.CodeLine -> block.text
    }
}