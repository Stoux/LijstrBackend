package nl.lijstr.platform.mail

import org.springframework.web.util.HtmlUtils

/**
 * Content of a transactional mail. Paragraphs are plain text; `**x**` renders bold. Values put in
 * by callers are escaped, so user input can't inject markup.
 */
data class MailContent(
    val heading: String,
    val paragraphs: List<String>,
    val button: MailButton? = null,
    val footnote: String? = null,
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
    private val bold = Regex("""\*\*(.+?)\*\*""")

    fun html(content: MailContent): String {
        val paragraphs =
            content.paragraphs.joinToString("") {
                """<p style="margin:12px 0 0;font-size:14px;line-height:1.55;color:#1b1a17">${inline(it)}</p>"""
            }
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
            $paragraphs$button$footnote
            </div></div></body></html>
            """.trimIndent()
    }

    fun text(content: MailContent): String =
        buildList {
            add(content.heading)
            add("")
            content.paragraphs.forEach {
                add(it.replace("**", ""))
                add("")
            }
            content.button?.let {
                add("${it.label}: ${it.url}")
                add("")
            }
            content.footnote?.let { add(it.replace("**", "")) }
        }.joinToString("\n").trim()

    private fun inline(text: String): String = bold.replace(escape(text)) { "<b>${it.groupValues[1]}</b>" }

    private fun escape(text: String): String = HtmlUtils.htmlEscape(text, Charsets.UTF_8.name())
}
