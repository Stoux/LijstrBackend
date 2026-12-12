package nl.lijstr.identity.dev

import nl.lijstr.identity.Permission
import nl.lijstr.identity.account.NewAccount
import nl.lijstr.identity.account.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

/**
 * `local` profile only: fictional users with fixed BCrypt hashes (like imported ones), so the
 * frontend E2E suite can log in against a real backend. The group side lives in LocalGroupSeed.
 */
@Component
@Profile("local")
@Order(1)
class LocalUserSeed(
    private val users: UserRepository,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        SEED.forEach { seed ->
            if (users.findByUsername(seed.username) != null) return@forEach
            val id = users.insert(NewAccount(seed.username, seed.displayName, seed.email, seed.passwordHash, "nl"))
            users.replacePermissions(id, seed.permissions, null)
            log.info("Seeded local user {}", seed.username)
        }
    }

    data class SeedUser(
        val username: String,
        val displayName: String,
        val email: String,
        val passwordHash: String,
        val permissions: Set<Permission>,
    )

    companion object {
        val SEED =
            listOf(
                // password: lijstr-admin
                SeedUser(
                    "dev-admin",
                    "Noor de Vries",
                    "dev-admin@lijstr.test",
                    "\$2a\$10\$PQczovJ7kup9khLKFKbFw.TnCY2G59sQG4zxNUpv4PCScq7bsEhg2",
                    setOf(Permission.MOVIES, Permission.SHOWS, Permission.ADMIN),
                ),
                // password: lijstr-member
                SeedUser(
                    "dev-member",
                    "Bram Jansen",
                    "dev-member@lijstr.test",
                    "\$2a\$10\$Xn31vJNv8jMxIZVIDWfThOSYr57M2w7qaKqyeT8xgvF4aylEdM2s2",
                    setOf(Permission.MOVIES),
                ),
            )
    }
}
