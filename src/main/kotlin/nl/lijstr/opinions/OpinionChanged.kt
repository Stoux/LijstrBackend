package nl.lijstr.opinions

/** Someone's answer, rating or watches on a title changed. */
data class OpinionChanged(
    val userId: Long,
    val titleId: Long,
)
