package nl.lijstr.opinions.series

import nl.lijstr.catalog.Lang
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.jooq.Tables.CALENDAR_FEED
import nl.lijstr.platform.security.Tokens
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The personal iCal feed: a secret URL per user (stored plain so Settings can show it again; a new
 * one replaces the old, deleting it revokes) with the upcoming episodes of the shows you watch.
 */
@Service
class CalendarFeeds(
    private val db: DSLContext,
    private val schedule: SeriesSchedule,
    private val users: UserDirectory,
    private val properties: LijstrProperties,
    private val clock: Clock,
) {
    fun url(userId: Long): String? =
        db
            .select(CALENDAR_FEED.TOKEN)
            .from(CALENDAR_FEED)
            .where(CALENDAR_FEED.USER_ID.eq(userId))
            .fetchOne(CALENDAR_FEED.TOKEN)
            ?.let(::link)

    fun rotate(userId: Long): String {
        val token = Tokens.random()
        db
            .insertInto(CALENDAR_FEED)
            .set(CALENDAR_FEED.USER_ID, userId)
            .set(CALENDAR_FEED.TOKEN, token)
            .set(CALENDAR_FEED.CREATED_AT, OffsetDateTime.now(clock))
            .onConflict(CALENDAR_FEED.USER_ID)
            .doUpdate()
            .set(CALENDAR_FEED.TOKEN, token)
            .set(CALENDAR_FEED.CREATED_AT, OffsetDateTime.now(clock))
            .execute()
        return link(token)
    }

    fun revoke(userId: Long) {
        db.deleteFrom(CALENDAR_FEED).where(CALENDAR_FEED.USER_ID.eq(userId)).execute()
    }

    /** The feed for [token]; null for an unknown or revoked one, or once the account can't watch shows. */
    fun ics(token: String): String? {
        val userId =
            db
                .select(CALENDAR_FEED.USER_ID)
                .from(CALENDAR_FEED)
                .where(CALENDAR_FEED.TOKEN.eq(token))
                .fetchOne(CALENDAR_FEED.USER_ID)
                ?.let { users.facts(listOf(it))[it] }
                ?.takeIf { it.active && Permission.SHOWS in it.permissions }
                ?.id ?: return null
        val lang = if (users.uiLang(userId) == "en") Lang.EN else Lang.NL
        val today = LocalDate.now(clock)
        val items =
            schedule
                .calendar(
                    userId,
                    today.minusDays(PAST_DAYS),
                    today.plusDays(FUTURE_DAYS),
                    setOf(Layer.WATCHING),
                    false,
                    lang,
                ).items
        val stamp = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC).format(UTC)
        val events =
            items.flatMap { item ->
                val ep = item.ep ?: return@flatMap emptyList()
                val name = ep.name?.let { " · $it" }.orEmpty()
                val start =
                    item.at?.let { "DTSTART:${it.withOffsetSameInstant(ZoneOffset.UTC).format(UTC)}" }
                        ?: "DTSTART;VALUE=DATE:${item.date.format(DateTimeFormatter.BASIC_ISO_DATE)}"
                listOf(
                    "BEGIN:VEVENT",
                    "UID:episode-${ep.id}@lijstr.nl",
                    "DTSTAMP:$stamp",
                    start,
                    "SUMMARY:${escape("${item.show.title} S${ep.s}E${ep.e}$name")}",
                    "URL:${properties.link("/series/${item.show.id}/aflevering/${ep.id}")}",
                    "END:VEVENT",
                )
            }
        val lines =
            listOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Lijstr//Series//NL",
                "CALSCALE:GREGORIAN",
                "X-WR-CALNAME:Lijstr",
            ) +
                events + "END:VCALENDAR"
        return lines.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    private fun link(token: String) = properties.link("/api/v1/ical/$token.ics")

    private companion object {
        const val PAST_DAYS = 7L
        const val FUTURE_DAYS = 60L
        const val LINE_MAX = 75
        val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        fun escape(text: String) =
            text
                .replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replace("\n", "\\n")

        /** RFC 5545: lines longer than 75 octets continue on the next line after a space. */
        fun fold(line: String): String {
            val bytes = line.toByteArray()
            if (bytes.size <= LINE_MAX) return line
            val out = StringBuilder()
            var count = 0
            line.codePoints().forEach { cp ->
                val size = String(Character.toChars(cp)).toByteArray().size
                if (count + size > LINE_MAX) {
                    out.append("\r\n ")
                    count = 1
                }
                out.appendCodePoint(cp)
                count += size
            }
            return out.toString()
        }
    }
}
