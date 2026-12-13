package nl.lijstr.support

import nl.lijstr.platform.mail.MailSender
import nl.lijstr.platform.mail.OutgoingMail
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps sent mail in memory instead of sending it. */
class CapturingMailSender : MailSender {
    val sent = CopyOnWriteArrayList<OutgoingMail>()

    override fun send(mail: OutgoingMail) {
        sent += mail
    }

    fun to(address: String): List<OutgoingMail> = sent.filter { it.to.equals(address, ignoreCase = true) }

    /** The last mail to [address]; waits a bit for mail sent in the background. */
    fun last(address: String): OutgoingMail {
        val deadline = System.nanoTime() + WAIT.toNanos()
        while (to(address).isEmpty() && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return to(address).lastOrNull() ?: error("No mail to $address")
    }

    /** Mails to [address] tagged [tag], once [expected] arrived (or what came within the wait). */
    fun awaitTagged(
        address: String,
        tag: String,
        expected: Int,
    ): List<OutgoingMail> {
        val deadline = System.nanoTime() + WAIT.toNanos()

        fun tagged() = to(address).filter { it.tag == tag }
        while (tagged().size < expected && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return tagged()
    }

    /** The first link in the last mail to [address] that contains [path]. */
    fun linkTo(
        address: String,
        path: String,
    ): String = Regex("""https://\S+""").findAll(last(address).text).map { it.value }.first { path in it }

    private companion object {
        val WAIT: Duration = Duration.ofSeconds(5)
        const val POLL_MS = 20L
    }
}

@TestConfiguration(proxyBeanMethods = false)
class MailCaptureConfiguration {
    @Bean
    @Primary
    fun capturingMailSender() = CapturingMailSender()
}
