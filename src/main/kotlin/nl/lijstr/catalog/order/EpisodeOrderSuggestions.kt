package nl.lijstr.catalog.order

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.EPISODE_ORDER_SUGGESTION
import nl.lijstr.platform.jooq.tables.records.EpisodeOrderSuggestionRecord
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import java.time.OffsetDateTime
import java.time.ZoneOffset

data class OrderSuggestion(
    val id: Long,
    val titleId: Long,
    val groupId: String,
    val groupName: String?,
    val suggestedBy: Long,
    val note: String?,
    val createdAt: OffsetDateTime,
    /** null = open, else approved or rejected. */
    val resolved: String?,
)

/**
 * "Afleveringsvolgorde voorstellen": anyone with shows suggests a TMDB group, an admin approves
 * (switches the order for everyone) or rejects. Other open suggestions for the show stay open.
 */
@Service
class EpisodeOrderSuggestions(
    private val dsl: DSLContext,
    private val orders: EpisodeOrders,
) {
    /** The same open suggestion by the same person is returned instead of doubled. */
    fun suggest(
        titleId: Long,
        groupId: String,
        note: String?,
        userId: Long,
    ): OrderSuggestion {
        val group = orders.groups(titleId).firstOrNull { it.id == groupId } ?: throw ApiException(ErrorCode.NOT_FOUND)
        val existing =
            dsl
                .selectFrom(EPISODE_ORDER_SUGGESTION)
                .where(
                    EPISODE_ORDER_SUGGESTION.TITLE_ID.eq(titleId),
                    EPISODE_ORDER_SUGGESTION.EPISODE_GROUP_ID.eq(groupId),
                    EPISODE_ORDER_SUGGESTION.SUGGESTED_BY.eq(userId),
                    EPISODE_ORDER_SUGGESTION.RESOLVED.isNull,
                ).fetchOne()
        val record =
            existing ?: dsl
                .insertInto(EPISODE_ORDER_SUGGESTION)
                .set(EPISODE_ORDER_SUGGESTION.TITLE_ID, titleId)
                .set(EPISODE_ORDER_SUGGESTION.EPISODE_GROUP_ID, groupId)
                .set(EPISODE_ORDER_SUGGESTION.EPISODE_GROUP_NAME, group.name)
                .set(EPISODE_ORDER_SUGGESTION.SUGGESTED_BY, userId)
                .set(EPISODE_ORDER_SUGGESTION.NOTE, note?.trim()?.takeIf { it.isNotEmpty() })
                .returning()
                .fetchSingle()
        return record.toSuggestion()
    }

    /** The admin queue, oldest first. */
    fun open(): List<OrderSuggestion> =
        dsl
            .selectFrom(EPISODE_ORDER_SUGGESTION)
            .where(EPISODE_ORDER_SUGGESTION.RESOLVED.isNull)
            .orderBy(EPISODE_ORDER_SUGGESTION.CREATED_AT, EPISODE_ORDER_SUGGESTION.ID)
            .fetch()
            .map { it.toSuggestion() }

    fun approve(
        id: Long,
        adminId: Long,
    ): EpisodeOrder {
        val s = openOne(id)
        val order = orders.apply(s.titleId, s.groupId)
        resolve(id, APPROVED, adminId)
        return order
    }

    fun reject(
        id: Long,
        adminId: Long,
    ) {
        openOne(id)
        resolve(id, REJECTED, adminId)
    }

    private fun openOne(id: Long): OrderSuggestion =
        dsl
            .selectFrom(EPISODE_ORDER_SUGGESTION)
            .where(EPISODE_ORDER_SUGGESTION.ID.eq(id), EPISODE_ORDER_SUGGESTION.RESOLVED.isNull)
            .fetchOne()
            ?.toSuggestion() ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun resolve(
        id: Long,
        how: String,
        adminId: Long,
    ) {
        dsl
            .update(EPISODE_ORDER_SUGGESTION)
            .set(EPISODE_ORDER_SUGGESTION.RESOLVED, how)
            .set(EPISODE_ORDER_SUGGESTION.RESOLVED_BY, adminId)
            .set(EPISODE_ORDER_SUGGESTION.RESOLVED_AT, OffsetDateTime.now(ZoneOffset.UTC))
            .where(EPISODE_ORDER_SUGGESTION.ID.eq(id))
            .execute()
    }

    private fun EpisodeOrderSuggestionRecord.toSuggestion() =
        OrderSuggestion(id!!, titleId!!, episodeGroupId!!, episodeGroupName, suggestedBy!!, note, createdAt!!, resolved)

    private companion object {
        const val APPROVED = "approved"
        const val REJECTED = "rejected"
    }
}
