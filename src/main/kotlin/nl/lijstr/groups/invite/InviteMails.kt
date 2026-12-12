package nl.lijstr.groups.invite

import nl.lijstr.platform.mail.MailButton
import nl.lijstr.platform.mail.MailContent
import nl.lijstr.platform.mail.MailLayout
import nl.lijstr.platform.mail.Mailer
import nl.lijstr.platform.mail.OutgoingMail
import org.springframework.stereotype.Component

/** The invite mail. Always Dutch: the invitee has no language setting yet. */
@Component
class InviteMails(
    private val mailer: Mailer,
) {
    fun invite(
        to: String,
        inviterName: String,
        groupName: String?,
        url: String,
        forExistingUser: Boolean,
    ) {
        val target = groupName?.let { "**$it**" } ?: "Lijstr"
        val content =
            MailContent(
                heading = "Je bent uitgenodigd",
                paragraphs =
                    listOf(
                        "$inviterName nodigt je uit voor $target op Lijstr: " +
                            "films en series bijhouden met je vrienden, en zien wat zij ervan vonden.",
                    ),
                button = MailButton(if (forExistingUser) "Inloggen en lid worden" else "Account maken", url),
                footnote =
                    "De link werkt ${InviteService.VALIDITY.toDays()} dagen. " +
                        "Verwachtte je deze mail niet? Dan kun je hem negeren.",
            )
        val subject = "$inviterName nodigt je uit voor ${groupName ?: "Lijstr"}"
        mailer.send(OutgoingMail(to, subject, MailLayout.html(content), MailLayout.text(content), "invite"))
    }
}
