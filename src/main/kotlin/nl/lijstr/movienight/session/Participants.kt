package nl.lijstr.movienight.session

import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.movienight.calculation.Codes
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.security.Signer
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/** Someone in a night: a logged-in member or a guest with a signed token. */
data class Participant(
    val night: NightRow,
    val member: MemberRow,
) {
    val host: Boolean get() = member.userId == night.hostId
}

/**
 * Who's asking. Account members by their session; guests by `X-Guest-Token` (or `?guest=` on the
 * stream), `{nightId}.{memberId}` signed with the app key. Anyone else gets a 404, also when the
 * code exists, so codes can't be probed.
 */
@Component
class Participants(
    private val store: NightStore,
    private val currentUsers: CurrentUsers,
    private val signer: Signer,
    private val guard: NightGuard,
    private val clock: Clock,
) {
    fun night(code: String): NightRow {
        guard.lookup()
        return store.byCode(Codes.normalize(code)) ?: guard.miss()
    }

    /** A night that still takes people; a closed one answers like an unknown code. */
    fun open(code: String): NightRow = night(code).takeIf { it.status != NightStatus.DONE } ?: guard.miss()

    fun of(
        code: String,
        guestToken: String?,
    ): Participant {
        val night = night(code)
        val member = byUser(night) ?: guestToken?.let { byToken(night, it) }
        return member?.let { Participant(night, it) } ?: throw ApiException(ErrorCode.NOT_FOUND)
    }

    /** A logged-in member of the night; guests can't do this. */
    fun account(code: String): Participant {
        val night = night(code)
        val member = byUser(night) ?: throw ApiException(ErrorCode.NOT_FOUND)
        return Participant(night, member)
    }

    fun host(code: String): Participant = account(code).also { if (!it.host) throw ApiException(ErrorCode.FORBIDDEN) }

    /** The logged-in user with films access. */
    fun user(): Long = currentUsers.requirePermission(Permission.MOVIES).id

    fun token(
        nightId: Long,
        memberId: Long,
    ): String = signer.sign("$nightId-$memberId")

    private fun byUser(night: NightRow): MemberRow? {
        val user = currentUsers.current() ?: return null
        return store.members(night.id).firstOrNull { it.userId == user.id && !it.left }
    }

    private fun byToken(
        night: NightRow,
        token: String,
    ): MemberRow? {
        val ids = signer.verify(token)?.split('-')?.mapNotNull { it.toLongOrNull() }
        val memberId = ids?.takeIf { it.size == 2 && it[0] == night.id && !expired(night) }?.get(1)
        return memberId?.let(store::member)?.takeIf { it.nightId == night.id && it.guestName != null && !it.left }
    }

    /** Guest tokens work until a day after the night ended. */
    private fun expired(night: NightRow): Boolean =
        night.endedAt?.let { OffsetDateTime.now(clock).isAfter(it.plus(GUEST_GRACE)) } ?: false

    private companion object {
        val GUEST_GRACE: Duration = Duration.ofDays(1)
    }
}
