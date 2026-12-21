package com.example.capabilities.pc

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File

/**
 * Genera PDFs reales con el `PdfDocument` nativo de Android (sin dependencias).
 * El layout (ajuste de línea y salto de página) vive en [PdfLayout] como lógica
 * pura con medición inyectable, así se prueba sin móvil.
 */
object PcPdf {

    const val MIME = "application/pdf"

    const val PAGE_WIDTH_PT = 595f // A4
    const val PAGE_HEIGHT_PT = 842f
    const val MARGIN_PT = 56f

    private const val TITLE_SIZE = 24f
    private const val BODY_SIZE = 11f
    private const val LINE_HEIGHT_FACTOR = 1.5f

    fun build(file: File, title: String, blocks: List<MdBlock>) {
        val document = PdfDocument()
        try {
            val measurePaint = Paint()
            val pages = PdfLayout.paginate(
                items = PdfLayout.flatten(blocks),
                title = title,
                contentWidthPt = PAGE_WIDTH_PT - MARGIN_PT * 2,
                pageHeightPt = PAGE_HEIGHT_PT,
                marginPt = MARGIN_PT,
                measure = { text, size, bold ->
                    measurePaint.textSize = size
                    measurePaint.isFakeBoldText = bold
                    measurePaint.measureText(text)
                },
            )
            val paint = Paint()
            pages.forEachIndexed { index, lines ->
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_PT.toInt(),
                    PAGE_HEIGHT_PT.toInt(),
                    index + 1,
                ).create()
                val page = document.startPage(pageInfo)
                val canvas: Canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                lines.forEach { line ->
                    paint.textSize = line.size
                    paint.isFakeBoldText = line.bold
                    paint.typeface = if (line.mono) Typeface.MONOSPACE else Typeface.DEFAULT
                    paint.color = if (line.mono) Color.DKGRAY else Color.BLACK
                    canvas.drawText(line.text, MARGIN_PT + line.indent, line.y, paint)
                }
                document.finishPage(page)
            }
        } finally {
            document.close()
        }
        file.outputStream().use { document.writeTo(it) }
    }
}

/** Una línea ya medida, con su línea base [y] en puntos, lista para dibujarse. */
data class PdfLine(
    val text: String,
    val size: Float,
    val y: Float,
    val bold: Boolean = false,
    val indent: Float = 0f,
    val mono: Boolean = false,
)

/** Elemento de contenido antes de medir. */
sealed class PdfItem {
    data class Heading(val level: Int, val text: String) : PdfItem()
    data class Para(val text: String) : PdfItem()
    data class Bullet(val text: String, val indent: Int) : PdfItem()
    data class Code(val text: String) : PdfItem()
}

/**
 * Layout puro del PDF: convierte bloques Markdown en páginas de líneas medidas.
 * [measure] recibe (texto, tamaño, negrita) y devuelve el ancho en puntos, de
 * modo que la paginación se puede probar con un medidor falso.
 */
object PdfLayout {

    private const val TITLE_SIZE = 24f
    private const val BODY_SIZE = 11f
    private const val LINE_HEIGHT_FACTOR = 1.5f

    fun flatten(blocks: List<MdBlock>): List<PdfItem> = blocks.map { block ->
        when (block) {
            is MdBlock.Heading -> PdfItem.Heading(block.level, block.text)
            is MdBlock.Paragraph -> PdfItem.Para(block.text)
            is MdBlock.Bullet -> PdfItem.Bullet(block.text, block.indent)
            is MdBlock.CodeLine -> PdfItem.Code(block.text)
        }
    }

    fun paginate(
        items: List<PdfItem>,
        title: String?,
        contentWidthPt: Float,
        pageHeightPt: Float,
        marginPt: Float,
        measure: (String, Float, Boolean) -> Float,
    ): List<List<PdfLine>> {
        val pages = mutableListOf<MutableList<PdfLine>>()
        var current = mutableListOf<PdfLine>()
        var y = marginPt

        fun newPage() {
            pages += current
            current = mutableListOf()
            y = marginPt
        }

        fun add(text: String, size: Float, bold: Boolean, indent: Float, mono: Boolean) {
            val lineHeight = size * LINE_HEIGHT_FACTOR
            if (y + lineHeight > pageHeightPt - marginPt) newPage()
            y += lineHeight
            current += PdfLine(text, size, y, bold, indent, mono)
        }

        fun emitWrapped(text: String, size: Float, bold: Boolean, indent: Float, mono: Boolean) {
            val usable = contentWidthPt - indent
            if (text.isEmpty()) {
                add("", size, bold, indent, mono)
                return
            }
            val builder = StringBuilder()
            fun flush() {
                if (builder.isNotEmpty()) {
                    add(builder.toString(), size, bold, indent, mono)
                    builder.setLength(0)
                }
            }
            text.split(' ').forEach { word ->
                if (word.isEmpty()) return@forEach
                // Palabra suelta más ancha que la línea: trocear para no desbordar.
                if (builder.isEmpty() && measure(word, size, bold) > usable) {
                    var rest = word
                    while (rest.length > 1 && measure(rest, size, bold) > usable) {
                        var cut = rest.length - 1
                        while (cut > 1 && measure(rest.substring(0, cut), size, bold) > usable) cut--
                        add(rest.substring(0, cut), size, bold, indent, mono)
                        rest = rest.substring(cut)
                    }
                    builder.append(rest)
                    return@forEach
                }
                val candidate = if (builder.isEmpty()) word else "$builder $word"
                if (builder.isNotEmpty() && measure(candidate, size, bold) > usable) {
                    flush()
                    builder.append(word)
                } else {
                    if (builder.isNotEmpty()) builder.append(' ')
                    builder.append(word)
                }
            }
            flush()
        }

        if (!title.isNullOrBlank()) {
            y += TITLE_SIZE * (LINE_HEIGHT_FACTOR - 1f)
            emitWrapped(title, TITLE_SIZE, bold = true, indent = 0f, mono = false)
            y += BODY_SIZE * 0.6f
        }

        items.forEach { item ->
            when (item) {
                is PdfItem.Heading -> {
                    val size = when (item.level) {
                        1 -> 18f
                        2 -> 15f
                        else -> 13f
                    }
                    y += size * 0.4f
                    emitWrapped(item.text, size, bold = true, indent = 0f, mono = false)
                }

                is PdfItem.Para -> emitWrapped(item.text, BODY_SIZE, bold = false, indent = 0f, mono = false)
                is PdfItem.Bullet -> {
                    val indent = 18f + item.indent * 18f
                    emitWrapped("•  ${item.text}", BODY_SIZE, bold = false, indent = indent, mono = false)
                }

                is PdfItem.Code -> emitWrapped(item.text, 10f, bold = false, indent = 12f, mono = true)
            }
        }
        if (current.isNotEmpty()) pages += current
        return pages.ifEmpty { listOf(emptyList()) }
    }
}