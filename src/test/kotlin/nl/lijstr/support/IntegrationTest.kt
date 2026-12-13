package nl.lijstr.support

import nl.lijstr.TestcontainersConfiguration
import org.jooq.DSLContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc

/**
 * Full app over MockMvc against Testcontainers Postgres. All subclasses share one context (and
 * one database), so every test makes its own users and groups. Private hosts are allowed: the
 * fake media servers (WireMock) run on localhost.
 */
@SpringBootTest(properties = ["lijstr.public-url=https://lijstr.test", "lijstr.integrations.allow-private-hosts=true"])
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, MailCaptureConfiguration::class)
abstract class IntegrationTest {
    @Autowired
    protected lateinit var mockMvc: MockMvc

    @Autowired
    protected lateinit var db: DSLContext

    @Autowired
    protected lateinit var mail: CapturingMailSender

    protected val fixtures by lazy { Fixtures(db) }

    protected fun client(ip: String = "127.0.0.1") = ApiClient(mockMvc, ip).init()

    protected fun loggedIn(user: Fixtures.User): ApiClient =
        client().also {
            val response = it.login(user.username, user.password)
            check(response.status == 200) { "Login failed: $response" }
        }
}
