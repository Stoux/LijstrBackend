package nl.lijstr.platform.mail

/** One transactional mail. [tag] groups mails in Postmark's stats (e.g. `password_reset`). */
data class OutgoingMail(
    val to: String,
    val subject: String,
    val html: String,
    val text: String,
    val tag: String,
)

/** Port for sending mail: Postmark in production, SMTP (Mailpit) locally. */
fun interface MailSender {
    fun send(mail: OutgoingMail)
}
