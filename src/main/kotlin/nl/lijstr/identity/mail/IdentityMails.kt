package nl.lijstr.identity.mail

import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.passkey.PasskeyAdded
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.mail.MailButton
import nl.lijstr.platform.mail.MailContent
import nl.lijstr.platform.mail.MailLayout
import nl.lijstr.platform.mail.Mailer
import nl.lijstr.platform.mail.OutgoingMail
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class SecurityChange {
    PASSKEY_ADDED,
    PASSWORD_CHANGED,
    EMAIL_CHANGED,

    /** To the new address after an e-mail change. */
    EMAIL_NOW_YOURS,
}

/** Password reset and security notices, in the user's `ui_lang` (layout per `.audit/mockups/emails`). */
@Component
class IdentityMails(
    private val mailer: Mailer,
    private val properties: LijstrProperties,
    private val users: UserRepository,
    private val clock: Clock,
) {
    fun passwordReset(
        user: UserAccount,
        token: String,
    ) {
        val nl = user.uiLang == "nl"
        val content =
            MailContent(
                heading = if (nl) "Nieuw wachtwoord" else "New password",
                paragraphs =
                    listOf(
                        if (nl) {
                            "Iemand (hopelijk jij) vroeg een nieuw wachtwoord aan voor **${user.username}**. De link werkt een uur."
                        } else {
                            "Someone (hopefully you) asked for a new password for **${user.username}**. The link works for an hour."
                        },
                    ),
                button =
                    MailButton(
                        if (nl) "Wachtwoord instellen" else "Set password",
                        properties.link("$RESET_PATH/$token"),
                    ),
                footnote =
                    if (nl) {
                        "Niet aangevraagd? Niks doen; je huidige wachtwoord blijft werken."
                    } else {
                        "Didn't ask for this? Do nothing; your current password keeps working."
                    },
            )
        send(user.email, if (nl) "Nieuw wachtwoord instellen" else "Set a new password", content, "password_reset")
    }

    /** [to] differs from the account's address for an e-mail change: the notice goes to the old one. */
    fun securityNotice(
        user: UserAccount,
        change: SecurityChange,
        detail: String? = null,
        to: String = user.email,
    ) {
        val nl = user.uiLang == "nl"
        val time = formatNow(nl)
        val (heading, line) =
            when (change) {
                SecurityChange.PASSKEY_ADDED -> {
                    if (nl) {
                        "Passkey toegevoegd" to
                            "Er is een passkey toegevoegd aan je account **${user.username}**: $detail, $time."
                    } else {
                        "Passkey added" to "A passkey was added to your account **${user.username}**: $detail, $time."
                    }
                }

                SecurityChange.PASSWORD_CHANGED -> {
                    if (nl) {
                        "Wachtwoord gewijzigd" to
                            "Het wachtwoord van je account **${user.username}** is gewijzigd, $time."
                    } else {
                        "Password changed" to "The password of your account **${user.username}** was changed, $time."
                    }
                }

                SecurityChange.EMAIL_CHANGED -> {
                    if (nl) {
                        "E-mailadres gewijzigd" to
                            "Het e-mailadres van je account **${user.username}** is gewijzigd naar $detail, $time."
                    } else {
                        "E-mail address changed" to
                            "The e-mail address of your account **${user.username}** was changed to $detail, $time."
                    }
                }

                SecurityChange.EMAIL_NOW_YOURS -> {
                    if (nl) {
                        "E-mailadres gekoppeld" to
                            "Dit adres hoort sinds $time bij je Lijstr-account **${user.username}**."
                    } else {
                        "E-mail address linked" to
                            "Since $time this address belongs to your Lijstr account **${user.username}**."
                    }
                }
            }
        val content =
            MailContent(
                heading = heading,
                paragraphs =
                    listOf(
                        line,
                        if (nl) {
                            "Was jij dit niet? Wijzig je wachtwoord en kijk je passkeys na."
                        } else {
                            "Not you? Change your password and check your passkeys."
                        },
                    ),
                button = MailButton(if (nl) "Naar je account" else "Go to your account", properties.link(ACCOUNT_PATH)),
            )
        send(to, heading, content, "security_${change.name.lowercase()}")
    }

    @EventListener
    fun onPasskeyAdded(event: PasskeyAdded) {
        users.findById(event.userId)?.let { securityNotice(it, SecurityChange.PASSKEY_ADDED, event.name) }
    }

    private fun send(
        to: String,
        subject: String,
        content: MailContent,
        tag: String,
    ) = mailer.send(OutgoingMail(to, subject, MailLayout.html(content), MailLayout.text(content), tag))

    private fun formatNow(nl: Boolean): String {
        val locale = if (nl) Locale.forLanguageTag("nl-NL") else Locale.UK
        return DateTimeFormatter
            .ofPattern(
                "d MMMM HH:mm",
                locale,
            ).format(ZonedDateTime.now(clock).withZoneSameInstant(ZONE))
    }

    companion object {
        /** Frontend routes the links point at. */
        const val RESET_PATH = "/nieuw-wachtwoord"
        const val ACCOUNT_PATH = "/account"
        private val ZONE: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
