package nl.lijstr.groups

/** A title went onto a group list. */
data class GroupTitleAdded(
    val groupId: Long,
    val titleId: Long,
    val userId: Long,
)

/** Someone joined a group (invite or admin). */
data class MemberJoined(
    val groupId: Long,
    val userId: Long,
)
