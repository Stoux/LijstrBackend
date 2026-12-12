package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.sync.RefreshTier
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.Condition

/** Titles in [tier]; a title without a tier yet counts as monthly. */
internal fun tierIs(tier: RefreshTier): Condition =
    if (tier == RefreshTier.MONTHLY) {
        TITLE.REFRESH_TIER.isNull.or(TITLE.REFRESH_TIER.eq(tier.db))
    } else {
        TITLE.REFRESH_TIER.eq(tier.db)
    }
