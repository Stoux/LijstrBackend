package nl.lijstr.integrations.connection

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.integrations.server.ConnectionKind
import nl.lijstr.integrations.server.ServerUser
import nl.lijstr.platform.jooq.Tables.ACCOUNT_MAP
import nl.lijstr.platform.jooq.Tables.APP_USER
import org.jooq.DSLContext
import org.springframework.stereotype.Component

@Schema(enumAsRef = true)
enum class MappingState(
    @get:JsonValue val db: String,
) {
    SUGGESTED("suggested"),
    CONFIRMED("confirmed"),
    REJECTED("rejected"),
    ;

    companion object {
        fun of(db: String) = entries.first { it.db == db }
    }
}

data class AccountMapping(
    val serverUserId: String,
    val serverUserName: String,
    val userId: Long?,
    val state: MappingState,
)

/** Server account to Lijstr user, per owner and server type (shared by all their connections of that type). */
@Component
class AccountStore(
    private val dsl: DSLContext,
) {
    fun list(
        ownerId: Long,
        kind: ConnectionKind,
    ): List<AccountMapping> =
        dsl
            .selectFrom(ACCOUNT_MAP)
            .where(ACCOUNT_MAP.OWNER_ID.eq(ownerId), ACCOUNT_MAP.KIND.eq(kind.db))
            .orderBy(ACCOUNT_MAP.SERVER_USER_NAME)
            .fetch()
            .map { AccountMapping(it.serverUserId!!, it.serverUserName!!, it.userId, MappingState.of(it.state!!)) }

    /**
     * Adds accounts the server has and we don't as suggestions, refreshes names, and re-suggests
     * open ones. Confirmed and rejected mappings stay as the owner left them.
     */
    fun refresh(
        ownerId: Long,
        kind: ConnectionKind,
        accounts: List<ServerUser>,
        candidates: List<Candidate>,
    ) {
        val known = list(ownerId, kind).associateBy { it.serverUserId }
        val taken =
            known.values
                .filter { it.state == MappingState.CONFIRMED }
                .mapNotNull { it.userId }
                .toSet()
        val free = candidates.filter { it.id !in taken }
        accounts.forEach { a ->
            val current = known[a.id]
            val suggestion = AccountMatcher.suggest(a, free)
            if (current == null) {
                dsl
                    .insertInto(ACCOUNT_MAP)
                    .set(ACCOUNT_MAP.OWNER_ID, ownerId)
                    .set(ACCOUNT_MAP.KIND, kind.db)
                    .set(ACCOUNT_MAP.SERVER_USER_ID, a.id)
                    .set(ACCOUNT_MAP.SERVER_USER_NAME, a.name)
                    .set(ACCOUNT_MAP.USER_ID, suggestion)
                    .set(ACCOUNT_MAP.STATE, MappingState.SUGGESTED.db)
                    .execute()
            } else {
                val update = dsl.update(ACCOUNT_MAP).set(ACCOUNT_MAP.SERVER_USER_NAME, a.name)
                val withSuggestion =
                    if (current.state == MappingState.SUGGESTED) update.set(ACCOUNT_MAP.USER_ID, suggestion) else update
                withSuggestion.where(key(ownerId, kind, a.id)).execute()
            }
        }
    }

    fun set(
        ownerId: Long,
        kind: ConnectionKind,
        serverUserId: String,
        userId: Long?,
        state: MappingState,
    ): Boolean =
        dsl
            .update(ACCOUNT_MAP)
            .set(ACCOUNT_MAP.USER_ID, userId)
            .set(ACCOUNT_MAP.STATE, state.db)
            .where(key(ownerId, kind, serverUserId))
            .execute() > 0

    /** Confirmed server account to Lijstr user. */
    fun confirmed(
        ownerId: Long,
        kind: ConnectionKind,
    ): Map<String, Long> =
        list(ownerId, kind).filter { it.state == MappingState.CONFIRMED && it.userId != null }.associate {
            it.serverUserId to
                it.userId!!
        }

    fun serverUserOf(
        ownerId: Long,
        kind: ConnectionKind,
        userId: Long,
    ): String? = confirmed(ownerId, kind).entries.firstOrNull { it.value == userId }?.key

    /** Names and e-mail of these users, read-only, for matching. */
    fun candidates(userIds: Collection<Long>): List<Candidate> =
        dsl
            .select(APP_USER.ID, APP_USER.USERNAME, APP_USER.DISPLAY_NAME, APP_USER.EMAIL)
            .from(APP_USER)
            .where(APP_USER.ID.`in`(userIds), APP_USER.DEACTIVATED_AT.isNull)
            .fetch()
            .map { Candidate(it.value1()!!, it.value2()!!, it.value3()!!, it.value4()) }

    private fun key(
        ownerId: Long,
        kind: ConnectionKind,
        serverUserId: String,
    ) = ACCOUNT_MAP.OWNER_ID
        .eq(ownerId)
        .and(ACCOUNT_MAP.KIND.eq(kind.db))
        .and(ACCOUNT_MAP.SERVER_USER_ID.eq(serverUserId))
}
