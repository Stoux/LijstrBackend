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
    PASSWORD_REMOVED,
    TOTP_ON,
    TOTP_OFF,

    /** An admin turned two-step login off (lost phone); [detail] = who. */
    TOTP_RESET,

    /** Someone logged in with a recovery code; [detail] = how many are left. */
    RECOVERY_CODE_USED,
}

/** Heading and line of a security notice, NL and EN; `{account}`, `{detail}` and `{time}` filled in. */
private object SecurityTexts {
    private class Text(
        val nl: Pair<String, String>,
        val en: Pair<String, String>,
    )

    private val texts: Map<SecurityChange, Text> =
        mapOf(
            SecurityChange.PASSKEY_ADDED to
                Text(
                    "Passkey toegevoegd" to "Er is een passkey toegevoegd aan je account {account}: {detail}, {time}.",
                    "Passkey added" to "A passkey was added to your account {account}: {detail}, {time}.",
                ),
            SecurityChange.PASSWORD_CHANGED to
                Text(
                    "Wachtwoord gewijzigd" to "Het wachtwoord van je account {account} is gewijzigd, {time}.",
                    "Password changed" to "The password of your account {account} was changed, {time}.",
                ),
            SecurityChange.EMAIL_CHANGED to
                Text(
                    "E-mailadres gewijzigd" to
                        "Het e-mailadres van je account {account} is gewijzigd naar {detail}, {time}.",
                    "E-mail address changed" to
                        "The e-mail address of your account {account} was changed to {detail}, {time}.",
                ),
            SecurityChange.PASSWORD_REMOVED to
                Text(
                    "Wachtwoord verwijderd" to
                        "Je account {account} heeft geen wachtwoord meer: " +
                        "je logt alleen nog in met een passkey, {time}.",
                    "Password removed" to
                        "Your account {account} no longer has a password: you log in with a passkey only, {time}.",
                ),
            SecurityChange.TOTP_ON to
                Text(
                    "Tweestapsverificatie aan" to
                        "Je account {account} vraagt na je wachtwoord voortaan een code uit je app, {time}.",
                    "Two-step login on" to
                        "Your account {account} now asks for a code from your app after your password, {time}.",
                ),
            SecurityChange.TOTP_OFF to
                Text(
                    "Tweestapsverificatie uit" to "Je account {account} vraagt geen code uit je app meer, {time}.",
                    "Two-step login off" to "Your account {account} no longer asks for a code from your app, {time}.",
                ),
            SecurityChange.TOTP_RESET to
                Text(
                    "Tweestapsverificatie uitgezet" to
                        "{detail} heeft de tweestapsverificatie van je account {account} uitgezet, {time}. " +
                        "Zet hem weer aan in je instellingen.",
                    "Two-step login turned off" to
                        "{detail} turned off two-step login for your account {account}, {time}. " +
                        "Turn it back on in your settings.",
                ),
            SecurityChange.RECOVERY_CODE_USED to
                Text(
                    "Herstelcode gebruikt" to
                        "Er is ingelogd op je account {account} met een herstelcode, {time}. Nog {detail} over.",
                    "Recovery code used" to
                        "Someone logged in to your account {account} with a recovery code, {time}. {detail} left.",
                ),
        )

    fun of(
        change: SecurityChange,
        nl: Boolean,
        account: String,
        detail: String?,
        time: String,
    ): Pair<String, String> {
        val text = texts.getValue(change).let { if (nl) it.nl else it.en }
        val line =
            text.second
                .replace("{account}", account)
                .replace("{detail}", detail.orEmpty())
                .replace("{time}", time)
        return text.first to line
    }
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

    /** To the new address: it only counts once this link is used. */
    fun confirmEmail(
        user: UserAccount,
        to: String,
        token: String,
    ) {
        val nl = user.uiLang == "nl"
        val content =
            MailContent(
                heading = if (nl) "Bevestig je e-mailadres" else "Confirm your e-mail address",
                paragraphs =
                    listOf(
                        if (nl) {
                            "Dit wordt het nieuwe adres van je Lijstr-account **${user.username}**. De link werkt 24 uur."
                        } else {
                            "This becomes the new address of your Lijstr account **${user.username}**. The link works for 24 hours."
                        },
                    ),
                button =
                    MailButton(
                        if (nl) "Adres bevestigen" else "Confirm address",
                        properties.link("$CONFIRM_EMAIL_PATH/$token"),
                    ),
                footnote =
                    if (nl) {
                        "Ken je Lijstr niet? Iemand vulde waarschijnlijk per ongeluk jouw adres in. Niks doen is genoeg."
                    } else {
                        "Never heard of Lijstr? Someone probably typed your address by mistake. Just ignore this."
                    },
            )
        send(to, content.heading, content, "email_confirm")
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
        val (heading, line) = SecurityTexts.of(change, nl, "**${user.username}**", detail, time)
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
        const val CONFIRM_EMAIL_PATH = "/email-bevestigen"
        const val ACCOUNT_PATH = "/account"
        private val ZONE: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
