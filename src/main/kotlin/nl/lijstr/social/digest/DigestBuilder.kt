package nl.lijstr.social.digest

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.SocialSettings
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.SocialReads
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import nl.lijstr.platform.mail.MailButton
import nl.lijstr.platform.mail.MailContent
import nl.lijstr.platform.mail.MailLayout
import nl.lijstr.social.calculation.DigestInterval
import nl.lijstr.social.calculation.DigestSchedule
import nl.lijstr.social.calculation.DigestSection
import nl.lijstr.social.calculation.InboxKind
import nl.lijstr.social.calculation.InboxSection
import nl.lijstr.social.feed.FeedItems
import nl.lijstr.social.feed.FeedRows
import nl.lijstr.social.feed.FeedWindow
import nl.lijstr.social.inbox.InboxStore
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A digest ready to send; [empty] = nothing to tell, so no mail. */
data class DigestMail(
    val subject: String,
    val html: String,
    val text: String,
    val empty: Boolean,
)

/**
 * The periodic mail, in the order Leon set (10 Dec): Op jouw dingen, Je loopt achter, Bij je groep,
 * a series line, a quote. Sections without content drop out.
 */
@Component
class DigestBuilder(
    private val db: DSLContext,
    private val inbox: InboxStore,
    private val reads: SocialReads,
    private val rows: FeedRows,
    private val items: FeedItems,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
    private val catalog: Catalog,
    private val properties: LijstrProperties,
) {
    fun build(
        settings: SocialSettings,
        since: OffsetDateTime,
    ): DigestMail {
        val userId = settings.userId
        val en = users.uiLang(userId) == "en"
        val texts = DigestTexts(en)
        val yours = yours(userId, since, texts)
        val behind = reads.behind(userId, POSTERS).takeIf { it.open > 0 }
        val group = group(userId, since, texts)
        val series = series(userId, since, en)
        val sections =
            DigestSchedule.sections(
                mapOf(
                    DigestSection.YOURS to yours.isNotEmpty(),
                    DigestSection.BEHIND to (behind != null),
                    DigestSection.GROUP to group.isNotEmpty(),
                    DigestSection.SERIES to series.isNotEmpty(),
                ),
            )
        val day =
            since
                .atZoneSameInstant(
                    AMSTERDAM,
                ).toLocalDate()
                .format(DateTimeFormatter.ofPattern("d MMMM", texts.locale))
        val body =
            sections.flatMap { section ->
                when (section) {
                    DigestSection.YOURS -> listOf(texts.yoursHeading) + yours
                    DigestSection.BEHIND -> listOf(texts.behindHeading, texts.behind(behind?.open ?: 0))
                    DigestSection.GROUP -> listOf(texts.groupHeading) + group
                    DigestSection.SERIES -> listOf(texts.series(series))
                }
            }
        val paragraphs = listOf(texts.since(day)) + body.ifEmpty { listOf(texts.quiet) }
        val name =
            users
                .refs(listOf(userId))
                .firstOrNull()
                ?.displayName
                .orEmpty()
        val content =
            MailContent(
                heading = texts.hello(name),
                paragraphs = paragraphs,
                button = MailButton(texts.button, properties.publicUrl.resolve("/inbox").toString()),
                footnote = quote(),
            )
        val subject = texts.subject(DigestInterval.of(settings.digestInterval))
        return DigestMail(subject, MailLayout.html(content), MailLayout.text(content), sections.isEmpty())
    }

    private fun yours(
        userId: Long,
        since: OffsetDateTime,
        texts: DigestTexts,
    ): List<String> {
        val records =
            inbox.forDigest(userId, since).filter {
                InboxKind.of(it.kind)?.section in
                    setOf(InboxSection.YOURS, InboxSection.WITH)
            }
        val actors =
            users
                .refs(
                    records
                        .flatMap {
                            it.actorIds
                                .orEmpty()
                                .filterNotNull()
                                .take(1)
                        }.toSet(),
                ).associateBy { it.id }
        val titles = titles(userId, records.mapNotNull { it.titleId })
        val lines =
            records.take(LINES).mapNotNull { record ->
                val kind = InboxKind.of(record.kind) ?: return@mapNotNull null
                val actor =
                    record.actorIds
                        .orEmpty()
                        .firstOrNull()
                        ?.let(actors::get)
                        ?.displayName
                        .orEmpty()
                texts.yours(
                    kind,
                    actor,
                    record.titleId?.let(titles::get).orEmpty(),
                    inbox.refOf(record)["emoji"] as? String,
                )
            }
        return lines + listOfNotNull(texts.more(records.size - LINES).takeIf { records.size > LINES })
    }

    private fun group(
        userId: Long,
        since: OffsetDateTime,
        texts: DigestTexts,
    ): List<String> {
        val lang = Lang.of(users.uiLang(userId))
        val mine =
            groups.groupsOf(userId).mapNotNull {
                visibility.visibleGroup(userId, it.slug)?.takeIf { group ->
                    group.member
                }
            }
        val read = rows.read(userId, mine, HIGHLIGHT_KINDS, FeedWindow(since = since), GROUP_ROWS, lang)
        val highlights = items.of(userId, read.copy(rows = read.rows.filter { it.actorId != userId })).take(LINES)
        val added =
            rows
                .read(
                    userId,
                    mine,
                    setOf(GROUP_TITLE_ADDED),
                    FeedWindow(since = since),
                    GROUP_ROWS,
                    lang,
                ).rows.size
        return highlights.map { texts.highlight(it) } + listOfNotNull(texts.added(added).takeIf { added > 0 })
    }

    private fun series(
        userId: Long,
        since: OffsetDateTime,
        en: Boolean,
    ): List<Pair<String, Int>> {
        val counts = reads.newEpisodes(userId, since.atZoneSameInstant(AMSTERDAM).toLocalDate())
        val names = titles(userId, counts.keys, if (en) Lang.EN else Lang.NL)
        return counts.entries.sortedByDescending { it.value }.take(SHOWS).mapNotNull { (id, n) ->
            names[id]?.let {
                it to
                    n
            }
        }
    }

    private fun titles(
        userId: Long,
        ids: Collection<Long>,
        lang: Lang = Lang.of(users.uiLang(userId)),
    ): Map<Long, String> = catalog.listMeta(ids.toSet(), lang).titles.mapValues { it.value.title }

    private fun quote(): String? =
        db
            .select(MEME_QUOTE.QUOTE)
            .from(MEME_QUOTE)
            .orderBy(DSL.rand())
            .limit(1)
            .fetchOne(MEME_QUOTE.QUOTE)
            ?.let { "“$it”" }

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
        val HIGHLIGHT_KINDS = setOf("rating", "season_rating", "review", "show_finished", "show_started")
        const val GROUP_TITLE_ADDED = "group_title_added"
        const val POSTERS = 6
        const val LINES = 5
        const val SHOWS = 3
        const val GROUP_ROWS = 300
    }
}
