package nl.lijstr.platform.mail

import nl.lijstr.platform.LijstrProperties
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mail.MailException
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

@Configuration(proxyBeanMethods = false)
class MailConfiguration {
    @Bean
    fun lijstrMailSender(
        properties: LijstrProperties,
        javaMailSender: JavaMailSender,
    ): MailSender {
        val token = properties.mail.postmarkToken
        if (token.isNullOrBlank()) {
            return SmtpMailSender(javaMailSender, properties.mail.from)
        }
        val client =
            RestClient
                .builder()
                .baseUrl("https://api.postmarkapp.com")
                .defaultHeader("X-Postmark-Server-Token", token)
                .defaultHeader("Accept", "application/json")
                .build()
        return PostmarkMailSender(client, properties.mail.from)
    }
}

/**
 * What modules call. A mail that fails to go out is logged (and so reaches Sentry), never turned
 * into a failed request: the user can always ask again.
 */
@Component
class Mailer(
    private val sender: MailSender,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun send(mail: OutgoingMail) {
        try {
            sender.send(mail)
        } catch (e: MailException) {
            log.error("Sending mail '{}' over SMTP failed", mail.tag, e)
        } catch (e: RestClientException) {
            log.error("Sending mail '{}' through Postmark failed", mail.tag, e)
        }
    }
}
