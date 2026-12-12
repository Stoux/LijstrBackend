package nl.lijstr.groups.seed

import nl.lijstr.groups.group.GroupChanges
import nl.lijstr.groups.group.GroupRepository
import nl.lijstr.identity.UserDirectory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

/** `local` profile only: puts the seeded dev users in De Lijstr OG (created when missing). */
@Component
@Profile("local")
@Order(2)
class LocalGroupSeed(
    private val groups: GroupRepository,
    private val users: UserDirectory,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val group =
            groups.findBySlug(LEGACY_SLUG)?.id
                ?: groups.insert(
                    GroupChanges(
                        "De Lijstr OG",
                        LEGACY_SLUG,
                        public = false,
                        moviesEnabled = true,
                        showsEnabled = true,
                    ),
                )
        listOf("dev-admin", "dev-member").mapNotNull(users::idOf).forEach { groups.addMember(group, it) }
    }

    companion object {
        /** The legacy group every imported user lands in. */
        const val LEGACY_SLUG = "de-lijstr-og"
    }
}
