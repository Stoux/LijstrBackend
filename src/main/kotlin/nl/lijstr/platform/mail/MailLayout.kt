package nl.lijstr.platform.mail

import org.springframework.web.util.HtmlUtils

/**
 * Content of a transactional mail. Paragraphs are plain text; `**x**` renders bold. Values put in
 * by callers are escaped, so user input can't inject markup.
 */
data class MailContent(
    val heading: String,
    val paragraphs: List<String> = emptyList(),
    val button: MailButton? = null,
    val footnote: String? = null,
    /** The body when it's more than paragraphs. */
    val blocks: List<MailBlock> = paragraphs.map(::MailText),
)

sealed interface MailBlock

data class MailText(
    val text: String,
) : MailBlock

/** A line with a small poster in front. */
data class MailRow(
    val text: String,
    val image: MailImage?,
) : MailBlock

/** A row of posters; left out of the plain text version. */
data class MailStrip(
    val images: List<MailImage>,
) : MailBlock

/** [url] is absolute; [alt] shows in clients that block images. */
data class MailImage(
    val url: String,
    val alt: String,
)

data class MailButton(
    val label: String,
    val url: String,
)

/** The shared look from the prototype (`.audit/mockups/emails`): wordmark, one card, one button. */
object MailLayout {
    private const val ACCENT = "#e11d48"
    private const val BACKGROUND = "#f3f1ed"
    private const val MUTED = "#6b665d"
    private const val LINE = "#e4dfd6"
    private const val TEXT = "font-size:14px;line-height:1.55;color:#1b1a17"
    private const val ROW_IMAGE = 32
    private const val ROW_CELL = 44
    private const val STRIP_IMAGE = 72
    private val bold = Regex("""\*\*(.+?)\*\*""")

    fun html(content: MailContent): String {
        val body = content.blocks.joinToString("", transform = ::block)
        val button =
            content.button?.let {
                val href = escape(it.url)
                val style =
                    "display:inline-block;background:$ACCENT;color:#ffffff;padding:12px 22px;" +
                        "border-radius:6px;font-weight:700;text-decoration:none"
                """<p style="margin:24px 0 0"><a href="$href" style="$style">${escape(it.label)}</a></p>"""
            } ?: ""
        val footnote =
            content.footnote?.let {
                """<p style="margin:24px 0 0;font-size:12px;color:$MUTED">${inline(it)}</p>"""
            } ?: ""
        return """
            <!doctype html>
            <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
            <body style="margin:0;background:$BACKGROUND;font-family:Inter,Arial,sans-serif">
            <div style="max-width:560px;margin:0 auto;padding:32px 16px">
            <div style="text-align:center;font-size:28px;font-weight:800;letter-spacing:0.08em;color:$ACCENT">LIJSTR</div>
            <div style="margin-top:24px;background:#ffffff;border:1px solid $LINE;border-radius:10px;padding:32px">
            <div style="font-size:26px;font-weight:800;color:#1b1a17">${escape(content.heading)}</div>
            $body$button$footnote
            </div></div></body></html>
            """.trimIndent()
    }

    fun text(content: MailContent): String =
        buildList {
            add(content.heading)
            add("")
            content.blocks.forEach {
                val line =
                    when (it) {
                        is MailText -> it.text
                        is MailRow -> it.text
                        is MailStrip -> return@forEach
                    }
                add(line.replace("**", ""))
                add("")
            }
            content.button?.let {
                add("${it.label}: ${it.url}")
                add("")
            }
            content.footnote?.let { add(it.replace("**", "")) }
        }.joinToString("\n").trim()

    /** Tables with fixed widths: Outlook ignores most other layout. */
    private fun block(block: MailBlock): String =
        when (block) {
            is MailText -> {
                """<p style="margin:12px 0 0;$TEXT">${inline(block.text)}</p>"""
            }

            is MailRow -> {
                val image = block.image?.let { image(it, ROW_IMAGE) }.orEmpty()
                """<table role="presentation" cellpadding="0" cellspacing="0" style="margin-top:8px"><tr>""" +
                    """<td width="$ROW_CELL" valign="middle">$image</td>""" +
                    """<td valign="middle" style="$TEXT">${inline(block.text)}</td></tr></table>"""
            }

            is MailStrip -> {
                val cells = block.images.joinToString("") { "<td>${image(it, STRIP_IMAGE)}</td>" }
                """<table role="presentation" cellpadding="0" cellspacing="4" style="margin-top:8px"><tr>""" +
                    "$cells</tr></table>"
            }
        }

    private fun image(
        image: MailImage,
        width: Int,
    ): String =
        """<img src="${escape(image.url)}" alt="${escape(image.alt)}" width="$width" """ +
            """style="display:block;width:100%;max-width:${width}px;border-radius:4px;font-size:10px;color:$MUTED">"""

    private fun inline(text: String): String = bold.replace(escape(text)) { "<b>${it.groupValues[1]}</b>" }

    private fun escape(text: String): String = HtmlUtils.htmlEscape(text, Charsets.UTF_8.name())
}
