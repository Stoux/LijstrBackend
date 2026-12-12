package nl.lijstr.stats

/**
 * A Year in Review is ready for the first time: the December nightly run wrote the first snapshot of
 * [year] for a person ([userId]) or a group ([groupId]), exactly one of the two. Social sends "je jaar
 * staat klaar" on it. Not sent for re-runs, the 1 January freeze or past years opened later.
 */
data class YirSnapshotReady(
    val userId: Long?,
    val groupId: Long?,
    val year: Int,
)
