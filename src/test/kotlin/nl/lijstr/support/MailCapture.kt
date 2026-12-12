package nl.lijstr.support

import nl.lijstr.platform.mail.MailSender
import nl.lijstr.platform.mail.OutgoingMail
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps sent mail in memory instead of sending it. */
class CapturingMailSender : MailSender {
    val sent = CopyOnWriteArrayList<OutgoingMail>()

    override fun send(mail: OutgoingMail) {
        sent += mail
    }

    fun to(address: String): List<OutgoingMail> = sent.filter { it.to.equals(address, ignoreCase = true) }

    /** The first link in the last mail to [address] that contains [path]. */
    fun linkTo(
        address: String,
        path: String,
    ): String {
        val mail = to(address).lastOrNull() ?: error("No mail to $address")
        return Regex("""https://\S+""").findAll(mail.text).map { it.value }.first { path in it }
    }
}

@TestConfiguration(proxyBeanMethods = false)
class MailCaptureConfiguration {
    @Bean
    @Primary
    fun capturingMailSender() = CapturingMailSender()
}
