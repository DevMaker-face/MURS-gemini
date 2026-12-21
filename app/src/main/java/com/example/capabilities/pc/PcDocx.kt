package com.example.capabilities.pc

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Genera documentos Word (.docx) reales sin librerías externas: OOXML mínimo
 * (document.xml + styles.xml + content types + relaciones) empaquetado como
 * zip. Se abre en Word, WPS, LibreOffice y Google Docs.
 */
object PcDocx {

    const val MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PKG_REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val CORE_PROPS_NS = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    private const val CT_NS = "http://schemas.openxmlformats.org/package/2006/content-types"

    fun build(file: File, title: String, blocks: List<MdBlock>) {
        val body = buildString {
            append(paragraph(style = "Title", runs = listOf(MdRun(title, bold = true))))
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Heading -> append(
                        paragraph(
                            style = "Heading${block.level.coerceIn(1, 3)}",
                            runs = listOf(MdRun(MarkdownLite.plain(block))),
                        ),
                    )

                    is MdBlock.Paragraph -> append(
                        paragraph(runs = MarkdownLite.runs(block.text).map { it.copy(code = false) }),
                    )

                    is MdBlock.Bullet -> append(
                        paragraph(
                            style = "ListParagraph",
                            indentLeft = 360 + block.indent * 360,
                            runs = listOf(MdRun("•  ")) + MarkdownLite.runs(block.text),
                        ),
                    )

                    is MdBlock.CodeLine -> append(
                        paragraph(runs = listOf(MdRun(block.text, code = true))),
                    )
                }
            }
            append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/></w:sectPr>")
        }

        val documentXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            append("<w:document xmlns:w=\"$W_NS\" xmlns:r=\"$R_NS\"><w:body>")
            append(body)
            append("</w:body></w:document>")
        }

        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putEntry("[Content_Types].xml", contentTypesXml())
            zip.putEntry("_rels/.rels", packageRelsXml())
            zip.putEntry("word/document.xml", documentXml)
            zip.putEntry("word/_rels/document.xml.rels", documentRelsXml())
            zip.putEntry("word/styles.xml", stylesXml())
            zip.putEntry("docProps/core.xml", coreXml(title))
        }
    }

    private fun ZipOutputStream.putEntry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun paragraph(
        runs: List<MdRun>,
        style: String? = null,
        indentLeft: Int? = null,
    ): String = buildString {
        append("<w:p>")
        if (style != null || indentLeft != null) {
            append("<w:pPr>")
            if (style != null) append("<w:pStyle w:val=\"$style\"/>")
            if (indentLeft != null) append("<w:ind w:left=\"$indentLeft\"/>")
            append("</w:pPr>")
        }
        runs.filter { it.text.isNotEmpty() }.forEach { run ->
            append("<w:r>")
            val props = buildList {
                if (run.bold) add("<w:b/>")
                if (run.italic) add("<w:i/>")
                if (run.code) add("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/><w:sz w:val=\"20\"/>")
            }
            if (props.isNotEmpty()) {
                append("<w:rPr>")
                props.forEach { append(it) }
                append("</w:rPr>")
            }
            append("<w:t xml:space=\"preserve\">").append(escape(run.text)).append("</w:t>")
            append("</w:r>")
        }
        append("</w:p>")
    }

    private fun contentTypesXml(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Types xmlns=\"$CT_NS\">")
        append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        append("<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>")
        append("<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>")
        append("<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>")
        append("</Types>")
    }

    private fun packageRelsXml(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Relationships xmlns=\"$PKG_REL_NS\">")
        append("<Relationship Id=\"rId1\" Type=\"$R_NS/officeDocument\" Target=\"word/document.xml\"/>")
        append("<Relationship Id=\"rId2\" Type=\"$PKG_REL_NS/metadata/core-properties\" Target=\"docProps/core.xml\"/>")
        append("</Relationships>")
    }

    private fun documentRelsXml(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Relationships xmlns=\"$PKG_REL_NS\">")
        append("<Relationship Id=\"rId1\" Type=\"$R_NS/styles\" Target=\"styles.xml\"/>")
        append("</Relationships>")
    }

    private fun stylesXml(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<w:styles xmlns:w=\"$W_NS\">")
        append("<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault></w:docDefaults>")
        append("<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:pPr><w:spacing w:after=\"120\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:style>")
        append("<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:b/><w:sz w:val=\"52\"/><w:color w:val=\"1F2933\"/></w:rPr><w:pPr><w:spacing w:after=\"240\"/></w:pPr></w:style>")
        append("<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:b/><w:sz w:val=\"34\"/><w:color w:val=\"B45F3C\"/></w:rPr><w:pPr><w:spacing w:before=\"280\" w:after=\"120\"/></w:pPr></w:style>")
        append("<w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:b/><w:sz w:val=\"28\"/><w:color w:val=\"2A6F77\"/></w:rPr><w:pPr><w:spacing w:before=\"240\" w:after=\"100\"/></w:pPr></w:style>")
        append("<w:style w:type=\"paragraph\" w:styleId=\"Heading3\"><w:name w:val=\"heading 3\"/><w:basedOn w:val=\"Normal\"/><w:rPr><w:b/><w:sz w:val=\"24\"/></w:rPr><w:pPr><w:spacing w:before=\"200\" w:after=\"80\"/></w:pPr></w:style>")
        append("<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:spacing w:after=\"60\"/></w:pPr></w:style>")
        append("</w:styles>")
    }

    private fun coreXml(title: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<cp:coreProperties xmlns:cp=\"$CORE_PROPS_NS\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">")
        append("<dc:title>").append(escape(title)).append("</dc:title>")
        append("<dc:creator>MUR</dc:creator>")
        append("</cp:coreProperties>")
    }

    /** Escapa texto para XML y elimina caracteres de control inválidos. */
    internal fun escape(text: String): String = buildString {
        text.forEach { ch ->
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '"' -> append("&quot;")
                ch == '\n' -> append(' ')
                ch.code < 32 && ch != '\t' -> Unit // caracteres de control: fuera
                else -> append(ch)
            }
        }
    }
}