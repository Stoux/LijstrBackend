package nl.lijstr.integrations.connection

import nl.lijstr.integrations.ConnectionSummary
import nl.lijstr.integrations.ConnectionsOverview
import nl.lijstr.platform.jooq.Tables.ACCOUNT_MAP
import nl.lijstr.platform.jooq.Tables.CONNECTION
import nl.lijstr.platform.jooq.Tables.CONNECTION_ACCESS
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

@Service
class ConnectionsOverviewService(
    private val db: DSLContext,
    private val clock: Clock,
) : ConnectionsOverview {
    override fun all(): List<ConnectionSummary> {
        val access =
            DSL
                .selectCount()
                .from(CONNECTION_ACCESS)
                .where(
                    CONNECTION_ACCESS.CONNECTION_ID.eq(CONNECTION.ID),
                    CONNECTION_ACCESS.USER_ID.ne(CONNECTION.OWNER_ID),
                ).asField<Int>("access")
        val mapped =
            DSL
                .selectCount()
                .from(ACCOUNT_MAP)
                .where(
                    ACCOUNT_MAP.OWNER_ID.eq(CONNECTION.OWNER_ID),
                    ACCOUNT_MAP.KIND.eq(CONNECTION.KIND),
                    ACCOUNT_MAP.STATE.eq("confirmed"),
                ).asField<Int>("mapped")
        val healthyFrom = OffsetDateTime.now(clock).minusDays(HEALTHY_DAYS)
        return db
            .select(CONNECTION.asterisk(), access, mapped)
            .from(CONNECTION)
            .orderBy(CONNECTION.KIND, CONNECTION.NAME, CONNECTION.ID)
            .fetch { r ->
                val c = r.into(CONNECTION)
                ConnectionSummary(
                    id = c.id!!,
                    kind = c.kind!!,
                    name = c.name!!,
                    ownerId = c.ownerId!!,
                    autoLog = c.autoLog == true,
                    webhook = c.webhookTokenHash != null,
                    access = r.get(access) ?: 0,
                    mappedAccounts = r.get(mapped) ?: 0,
                    lastSyncAt = c.lastSyncAt,
                    lastOkAt = c.lastOkAt,
                    lastEventAt = c.lastEventAt,
                    healthy = c.lastOkAt?.isAfter(healthyFrom) == true,
                )
            }
    }

    private companion object {
        const val HEALTHY_DAYS = 2L
    }
}
