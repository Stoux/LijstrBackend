package nl.lijstr.stats.service

import nl.lijstr.platform.jooq.Tables.YIR_SNAPSHOT
import nl.lijstr.stats.calculation.YirGroup
import nl.lijstr.stats.calculation.YirMe
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Component
import tools.jackson.databind.DeserializationFeature
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class Snapshot<T>(
    val cards: T,
    val frozen: Boolean,
)

/** `yir_snapshot`: the cards as generated, per person or group and year. */
@Component
class YirSnapshots(
    private val db: DSLContext,
) {
    private val json = jacksonMapperBuilder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build()

    fun me(
        userId: Long,
        year: Int,
    ): Snapshot<YirMe>? =
        db
            .selectFrom(YIR_SNAPSHOT)
            .where(YIR_SNAPSHOT.USER_ID.eq(userId), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
            .fetchOne()
            ?.let { Snapshot(json.readValue<YirMe>(it.cards!!.data()), it.frozen == true) }

    fun group(
        groupId: Long,
        year: Int,
    ): Snapshot<YirGroup>? =
        db
            .selectFrom(YIR_SNAPSHOT)
            .where(YIR_SNAPSHOT.GROUP_ID.eq(groupId), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
            .fetchOne()
            ?.let { Snapshot(json.readValue<YirGroup>(it.cards!!.data()), it.frozen == true) }

    fun saveMe(
        userId: Long,
        year: Int,
        cards: YirMe,
        frozen: Boolean,
    ) {
        db
            .deleteFrom(
                YIR_SNAPSHOT,
            ).where(YIR_SNAPSHOT.USER_ID.eq(userId), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
            .execute()
        insert(cards, frozen, year) { it.set(YIR_SNAPSHOT.USER_ID, userId) }
    }

    fun saveGroup(
        groupId: Long,
        year: Int,
        cards: YirGroup,
        frozen: Boolean,
    ) {
        db
            .deleteFrom(
                YIR_SNAPSHOT,
            ).where(YIR_SNAPSHOT.GROUP_ID.eq(groupId), YIR_SNAPSHOT.YEAR.eq(year.toShort()))
            .execute()
        insert(cards, frozen, year) { it.set(YIR_SNAPSHOT.GROUP_ID, groupId) }
    }

    private fun insert(
        cards: Any,
        frozen: Boolean,
        year: Int,
        owner: (
            org.jooq.InsertSetStep<nl.lijstr.platform.jooq.tables.records.YirSnapshotRecord>,
        ) -> org.jooq.InsertSetMoreStep<nl.lijstr.platform.jooq.tables.records.YirSnapshotRecord>,
    ) {
        owner(db.insertInto(YIR_SNAPSHOT))
            .set(YIR_SNAPSHOT.YEAR, year.toShort())
            .set(YIR_SNAPSHOT.CARDS, JSONB.valueOf(json.writeValueAsString(cards)))
            .set(YIR_SNAPSHOT.FROZEN, frozen)
            .set(YIR_SNAPSHOT.GENERATED_AT, OffsetDateTime.now(ZoneOffset.UTC))
            .execute()
    }
}
