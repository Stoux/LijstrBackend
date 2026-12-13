package nl.lijstr.movienight.session

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.movienight.calculation.Answers
import nl.lijstr.movienight.calculation.Source
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_DECK
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_MEMBER
import nl.lijstr.platform.jooq.Tables.MOVIE_NIGHT_VOTE
import nl.lijstr.platform.jooq.tables.records.MovieNightMemberRecord
import nl.lijstr.platform.jooq.tables.records.MovieNightRecord
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Component
import tools.jackson.databind.DeserializationFeature
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.OffsetDateTime

@Schema(enumAsRef = true)
enum class NightStatus(
    @get:JsonValue val code: String,
) {
    LOBBY("lobby"),
    QUESTIONS("questions"),
    SWIPING("swiping"),
    DONE("done"),
    ;

    companion object {
        fun of(code: String): NightStatus = entries.first { it.code == code }
    }
}

data class NightRow(
    val id: Long,
    val code: String,
    val hostId: Long,
    val groupId: Long?,
    val status: NightStatus,
    val combined: Answers?,
    val widened: Int,
    val exhausted: Boolean,
    val chosenTitleId: Long?,
    val logged: Boolean,
    val endedAt: OffsetDateTime? = null,
)

data class MemberRow(
    val id: Long,
    val nightId: Long,
    val userId: Long?,
    val guestName: String?,
    val answers: Answers?,
    val left: Boolean,
)

/** Nights and who's in them; the deck and votes are in [NightCards]. */
@Component
class NightStore(
    private val db: DSLContext,
    private val clock: Clock,
) {
    private val json = jacksonMapperBuilder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build()

    fun create(
        code: String,
        hostId: Long,
        groupId: Long?,
    ): Long =
        db
            .insertInto(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.CODE, code)
            .set(MOVIE_NIGHT.HOST_ID, hostId)
            .set(MOVIE_NIGHT.GROUP_ID, groupId)
            .set(MOVIE_NIGHT.CREATED_AT, now())
            .returning(MOVIE_NIGHT.ID)
            .fetchSingle()
            .id!!

    fun codeTaken(code: String): Boolean = db.fetchExists(MOVIE_NIGHT, MOVIE_NIGHT.CODE.eq(code))

    fun byCode(code: String): NightRow? =
        db
            .selectFrom(MOVIE_NIGHT)
            .where(MOVIE_NIGHT.CODE.eq(code))
            .fetchOne()
            ?.let(::night)

    fun byId(id: Long): NightRow = night(db.selectFrom(MOVIE_NIGHT).where(MOVIE_NIGHT.ID.eq(id)).fetchSingle())

    fun status(
        id: Long,
        status: NightStatus,
    ) {
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.STATUS, status.code)
            .set(MOVIE_NIGHT.ENDED_AT, if (status == NightStatus.DONE) now() else null)
            .where(MOVIE_NIGHT.ID.eq(id))
            .execute()
    }

    fun combined(
        id: Long,
        answers: Answers,
    ) {
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.COMBINED, jsonb(answers))
            .where(MOVIE_NIGHT.ID.eq(id))
            .execute()
    }

    fun widened(
        id: Long,
        widened: Int,
        exhausted: Boolean,
    ) {
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.WIDENED, widened.toShort())
            .set(MOVIE_NIGHT.EXHAUSTED, exhausted)
            .where(MOVIE_NIGHT.ID.eq(id))
            .execute()
    }

    fun pick(
        id: Long,
        titleId: Long?,
    ) {
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.CHOSEN_TITLE_ID, titleId)
            .set(MOVIE_NIGHT.STATUS, NightStatus.DONE.code)
            .set(MOVIE_NIGHT.ENDED_AT, now())
            .where(MOVIE_NIGHT.ID.eq(id))
            .execute()
    }

    /** True for the one call that flips it, so a night is logged once. */
    fun markLogged(id: Long): Boolean =
        db
            .update(MOVIE_NIGHT)
            .set(MOVIE_NIGHT.LOGGED, true)
            .where(MOVIE_NIGHT.ID.eq(id), MOVIE_NIGHT.LOGGED.isFalse)
            .execute() == 1

    fun members(nightId: Long): List<MemberRow> =
        db
            .selectFrom(MOVIE_NIGHT_MEMBER)
            .where(MOVIE_NIGHT_MEMBER.NIGHT_ID.eq(nightId))
            .orderBy(MOVIE_NIGHT_MEMBER.ID)
            .fetch(::member)

    fun member(id: Long): MemberRow? =
        db
            .selectFrom(MOVIE_NIGHT_MEMBER)
            .where(MOVIE_NIGHT_MEMBER.ID.eq(id))
            .fetchOne()
            ?.let(::member)

    /** Joins [userId], or brings them back after leaving; returns the member id. */
    fun join(
        nightId: Long,
        userId: Long,
    ): Long =
        db
            .insertInto(MOVIE_NIGHT_MEMBER)
            .set(MOVIE_NIGHT_MEMBER.NIGHT_ID, nightId)
            .set(MOVIE_NIGHT_MEMBER.USER_ID, userId)
            .set(MOVIE_NIGHT_MEMBER.JOINED_AT, now())
            .onConflict(MOVIE_NIGHT_MEMBER.NIGHT_ID, MOVIE_NIGHT_MEMBER.USER_ID)
            .where(MOVIE_NIGHT_MEMBER.USER_ID.isNotNull)
            .doUpdate()
            .setNull(MOVIE_NIGHT_MEMBER.LEFT_AT)
            .returning(MOVIE_NIGHT_MEMBER.ID)
            .fetchSingle()
            .id!!

    fun addGuest(
        nightId: Long,
        name: String,
    ): Long =
        db
            .insertInto(MOVIE_NIGHT_MEMBER)
            .set(MOVIE_NIGHT_MEMBER.NIGHT_ID, nightId)
            .set(MOVIE_NIGHT_MEMBER.GUEST_NAME, name)
            .set(MOVIE_NIGHT_MEMBER.JOINED_AT, now())
            .returning(MOVIE_NIGHT_MEMBER.ID)
            .fetchSingle()
            .id!!

    fun leave(memberId: Long) {
        db
            .update(
                MOVIE_NIGHT_MEMBER,
            ).set(MOVIE_NIGHT_MEMBER.LEFT_AT, now())
            .where(MOVIE_NIGHT_MEMBER.ID.eq(memberId))
            .execute()
    }

    fun answers(
        memberId: Long,
        answers: Answers,
    ) {
        db
            .update(MOVIE_NIGHT_MEMBER)
            .set(MOVIE_NIGHT_MEMBER.ANSWERS, jsonb(answers))
            .where(MOVIE_NIGHT_MEMBER.ID.eq(memberId))
            .execute()
    }

    /** Votes, guests and decks of nights started before [before]; the nights and account members stay. */
    fun purge(before: OffsetDateTime): Map<String, Int> {
        val old = db.select(MOVIE_NIGHT.ID).from(MOVIE_NIGHT).where(MOVIE_NIGHT.CREATED_AT.lt(before))
        val votes = db.deleteFrom(MOVIE_NIGHT_VOTE).where(MOVIE_NIGHT_VOTE.NIGHT_ID.`in`(old)).execute()
        val decks = db.deleteFrom(MOVIE_NIGHT_DECK).where(MOVIE_NIGHT_DECK.NIGHT_ID.`in`(old)).execute()
        val guests =
            db
                .deleteFrom(MOVIE_NIGHT_MEMBER)
                .where(MOVIE_NIGHT_MEMBER.NIGHT_ID.`in`(old), MOVIE_NIGHT_MEMBER.GUEST_NAME.isNotNull)
                .execute()
        val closed =
            db
                .update(MOVIE_NIGHT)
                .set(MOVIE_NIGHT.STATUS, NightStatus.DONE.code)
                .set(MOVIE_NIGHT.ENDED_AT, now())
                .where(MOVIE_NIGHT.ID.`in`(old), MOVIE_NIGHT.STATUS.ne(NightStatus.DONE.code))
                .execute()
        return mapOf("votes" to votes, "decks" to decks, "guests" to guests, "closed" to closed)
    }

    private fun night(r: MovieNightRecord) =
        NightRow(
            id = r.id!!,
            code = r.code!!,
            hostId = r.hostId!!,
            groupId = r.groupId,
            status = NightStatus.of(r.status!!),
            combined = r.combined?.let { json.readValue<Answers>(it.data()) },
            widened = r.widened!!.toInt(),
            exhausted = r.exhausted == true,
            chosenTitleId = r.chosenTitleId,
            logged = r.logged == true,
            endedAt = r.endedAt,
        )

    private fun member(r: MovieNightMemberRecord) =
        MemberRow(
            id = r.id!!,
            nightId = r.nightId!!,
            userId = r.userId,
            guestName = r.guestName,
            answers = r.answers?.let { json.readValue<Answers>(it.data()) },
            left = r.leftAt != null,
        )

    private fun jsonb(value: Any) = JSONB.valueOf(json.writeValueAsString(value))

    private fun now() = OffsetDateTime.now(clock)
}
