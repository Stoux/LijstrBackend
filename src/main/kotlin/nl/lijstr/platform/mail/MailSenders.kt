package nl.lijstr.platform.mail

import org.springframework.http.MediaType
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.web.client.RestClient

/** Postmark's HTTP API, see https://postmarkapp.com/developer/api/email-api. */
class PostmarkMailSender(
    private val restClient: RestClient,
    private val from: String,
) : MailSender {
    override fun send(mail: OutgoingMail) {
        restClient
            .post()
            .uri("/email")
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                mapOf(
                    "From" to from,
                    "To" to mail.to,
                    "Subject" to mail.subject,
                    "HtmlBody" to mail.html,
                    "TextBody" to mail.text,
                    "Tag" to mail.tag,
                    "MessageStream" to "outbound",
                ),
            ).retrieve()
            .toBodilessEntity()
    }
}

class SmtpMailSender(
    private val javaMailSender: JavaMailSender,
    private val from: String,
) : MailSender {
    override fun send(mail: OutgoingMail) {
        val message = javaMailSender.createMimeMessage()
        MimeMessageHelper(message, true, Charsets.UTF_8.name()).apply {
            setFrom(from)
            setTo(mail.to)
            setSubject(mail.subject)
            setText(mail.text, mail.html)
        }
        javaMailSender.send(message)
    }
}
