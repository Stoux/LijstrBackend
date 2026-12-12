package nl.lijstr.movienight.session

import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.watching.NewWatch
import nl.lijstr.watching.WatchPrecision
import nl.lijstr.watching.Watches
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.OffsetDateTime

/**
 * "Samen gezien loggen": the one place movienight writes outside its own tables. One watch for
 * you through `watching.Watches` with the others in the room as "Gezien met" (they get an "X denkt
 * dat je 'm zag"), and the film marked seen for you, as a confirmed playback does. Guests have no
 * history, so they're left out.
 */
@Service
class NightLog(
    private val participants: Participants,
    private val store: NightStore,
    private val views: NightViews,
    private val watches: Watches,
    private val db: DSLContext,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    @Transactional
    fun log(
        code: String,
        at: OffsetDateTime?,
        where: String?,
    ) {
        val p = participants.account(code)
        val titleId =
            p.night.chosenTitleId?.takeIf { p.night.status == NightStatus.DONE }
                ?: throw ApiException(ErrorCode.CONFLICT)
        if (!store.markLogged(p.night.id)) throw ApiException(ErrorCode.CONFLICT)
        val me = p.member.userId!!
        val others =
            store
                .members(p.night.id)
                .filter { !it.left }
                .mapNotNull { it.userId }
                .filter { it != me }
        watches.add(
            me,
            titleId,
            NewWatch(at ?: OffsetDateTime.now(clock), WatchPrecision.DAY, whereKind = where, with = others),
            Watches.MOVIE_NIGHT,
        )
        markSeen(me, titleId)
        events.publishEvent(OpinionChanged(me, titleId))
        views.publish(p.night.id)
    }

    private fun markSeen(
        userId: Long,
        titleId: Long,
    ) {
        val now = OffsetDateTime.now(clock)
        db
            .insertInto(TITLE_STATE)
            .set(TITLE_STATE.USER_ID, userId)
            .set(TITLE_STATE.TITLE_ID, titleId)
            .set(TITLE_STATE.ANSWER, "yes")
            .set(TITLE_STATE.WANT_TO_SEE, false)
            .set(TITLE_STATE.ANSWERED_AT, now)
            .onConflict(TITLE_STATE.USER_ID, TITLE_STATE.TITLE_ID)
            .doUpdate()
            .set(TITLE_STATE.ANSWER, "yes")
            .set(TITLE_STATE.WANT_TO_SEE, false)
            .set(TITLE_STATE.ANSWERED_AT, DSL.coalesce(TITLE_STATE.ANSWERED_AT, DSL.value(now)))
            .execute()
    }
}
