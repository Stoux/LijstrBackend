package nl.lijstr.identity

import nl.lijstr.identity.account.Initials
import nl.lijstr.identity.account.UserAccount
import nl.lijstr.identity.account.UserRepository
import org.springframework.stereotype.Service

/** Read access to people for other modules. */
@Service
class UserDirectory(
    private val users: UserRepository,
) {
    /** Refs for [ids], with initials made unique among exactly these people. Unknown ids are skipped. */
    fun refs(ids: Collection<Long>): List<UserRef> {
        if (ids.isEmpty()) return emptyList()
        val accounts = users.findAll(ids.toSet())
        val initials = Initials.assign(accounts.map { it.toPerson() })
        return accounts.sortedBy { it.displayName.lowercase() }.map { it.toRef(initials.getValue(it.id)) }
    }

    fun facts(ids: Collection<Long>): Map<Long, UserFacts> {
        if (ids.isEmpty()) return emptyMap()
        val permissions = users.permissionsOf(ids)
        return users.findAll(ids.toSet()).associate {
            it.id to UserFacts(it.id, permissions[it.id].orEmpty(), it.profilePublic, it.active)
        }
    }

    fun exists(id: Long): Boolean = users.findById(id) != null

    /** Everyone not deactivated, for jobs that look at all people. */
    fun activeIds(): Set<Long> = users.findAll().filter { it.active }.mapTo(mutableSetOf()) { it.id }

    fun idOf(username: String): Long? = users.findByUsername(username)?.id

    /** Of [ids], who include specials in series progress by default. */
    fun includingSpecials(ids: Collection<Long>): Set<Long> = users.includingSpecials(ids)

    /** "nl" or "en"; Dutch for unknown people. */
    fun uiLang(id: Long): String = users.findById(id)?.uiLang ?: "nl"

    private fun UserAccount.toPerson() = Initials.Person(id, displayName, initials)

    private fun UserAccount.toRef(initials: String) = UserRef(id, username, displayName, initials, color = color)
}
