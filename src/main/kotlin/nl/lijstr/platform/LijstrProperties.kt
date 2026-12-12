package nl.lijstr.platform

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** App settings, bound from `lijstr.*` (fed by the env vars in .env.example). */
@ConfigurationProperties(prefix = "lijstr")
data class LijstrProperties(
    /** Where users reach the app; links in mails and the WebAuthn relying party come from it. */
    val publicUrl: URI,
    val mail: Mail,
) {
    data class Mail(
        val from: String,
        /** Blank = send through SMTP (Mailpit locally) instead of Postmark. */
        val postmarkToken: String? = null,
    )

    /** `https://lijstr.nl` + `/nieuw-wachtwoord/abc`, without double slashes. */
    fun link(path: String): String = publicUrl.toString().trimEnd('/') + path
}
