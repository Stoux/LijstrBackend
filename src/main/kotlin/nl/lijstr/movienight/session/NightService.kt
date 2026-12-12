package nl.lijstr.movienight.session

import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.movienight.calculation.Answers
import nl.lijstr.movienight.calculation.Codes
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.sse.SseHub
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

data class GuestJoin(
    /** Send as `X-Guest-Token` (or `?guest=` on the stream). */
    val token: String,
    val night: Night,
)

/** Starting, joining and leaving a night, the questions and the live stream. */
@Service
class NightService(
    private val store: NightStore,
    private val participants: Participants,
    private val views: NightViews,
    private val groups: UserGroupsLookup,
    private val hub: SseHub,
) {
    /** A new night hosted by you; [groupId] (one of yours, default your first) feeds the deck. */
    @Transactional
    fun create(groupId: Long?): Night {
        val host = participants.user()
        val mine = groups.groupsOf(host)
        val asked = groupId?.let { id -> mine.firstOrNull { it.id == id } ?: throw ApiException(ErrorCode.NOT_FOUND) }
        val group = asked ?: mine.firstOrNull()
        val code =
            generateSequence { Codes.random() }.take(TRIES).firstOrNull { !store.codeTaken(it) }
                ?: throw ApiException(ErrorCode.CONFLICT)
        val id = store.create(code, host, group?.id)
        val member = store.join(id, host)
        return views.view(store.byId(id), member)
    }

    fun view(
        code: String,
        guestToken: String?,
    ): Night = participants.of(code, guestToken).let { views.view(it.night, it.member.id) }

    /** Anyone with an account and the code may join, until the night is done. */
    @Transactional
    fun join(code: String): Night {
        val user = participants.user()
        val night = open(code)
        val member = store.join(night.id, user)
        views.publish(night.id)
        return views.view(night, member)
    }

    @Transactional
    fun guest(
        code: String,
        name: String,
    ): GuestJoin {
        val night = open(code)
        val member = store.addGuest(night.id, name.trim())
        views.publish(night.id)
        return GuestJoin(participants.token(night.id, member), views.view(night, member))
    }

    @Transactional
    fun leave(
        code: String,
        guestToken: String?,
    ) {
        val p = participants.of(code, guestToken)
        store.leave(p.member.id)
        views.publish(p.night.id)
    }

    /** Your answers; once swiping started they no longer change the deck. */
    @Transactional
    fun answer(
        code: String,
        guestToken: String?,
        answers: Answers,
    ): Night {
        val p = participants.of(code, guestToken)
        if (p.night.status == NightStatus.DONE) throw ApiException(ErrorCode.CONFLICT)
        store.answers(p.member.id, answers)
        views.publish(p.night.id)
        return views.view(p.night, p.member.id)
    }

    /** One stream per tab: the night now, then again on every change. */
    fun stream(
        code: String,
        guestToken: String?,
    ): SseEmitter {
        val p = participants.of(code, guestToken)
        val nightId = p.night.id
        views.opened(p.member.id)
        val emitter =
            hub.subscribe(views.topic(nightId), NightViews.EVENT, views.view(p.night, p.member.id)) {
                views.closed(p.member.id)
                views.publish(nightId)
            }
        views.publish(nightId)
        return emitter
    }

    private fun open(code: String): NightRow =
        participants.night(code).also { if (it.status == NightStatus.DONE) throw ApiException(ErrorCode.CONFLICT) }

    private companion object {
        const val TRIES = 20
    }
}
