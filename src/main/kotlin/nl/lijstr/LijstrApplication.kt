package nl.lijstr

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration

// No in-memory user with a generated password; identity brings the real user store.
@SpringBootApplication(exclude = [UserDetailsServiceAutoConfiguration::class])
class LijstrApplication

fun main(args: Array<String>) {
    runApplication<LijstrApplication>(*args)
}
