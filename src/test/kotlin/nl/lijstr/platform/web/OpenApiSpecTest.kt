package nl.lijstr.platform.web

import nl.lijstr.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs as the `openApi` Gradle task: checks the spec and writes it to build/openapi.json for the frontend. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class OpenApiSpecTest(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `spec documents ping and the error contract`() {
        val spec =
            mockMvc
                .get("/api/v1/openapi.json")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val tree = JsonMapper.builder().build().readTree(spec)

        assertEquals("ping", tree["paths"]["/api/v1/ping"]["get"]["operationId"].asString())
        val paths = tree["paths"].propertyNames()
        assertTrue(paths.all { it.startsWith("/api/v1/") && "/test/" !in it }, "paths: $paths")
        val schemas = tree["components"]["schemas"]
        assertNotNull(schemas["ProblemDetail"]["properties"]["errorCode"])
        assertNotNull(schemas["ProblemDetail"]["properties"]["fieldErrors"])
        val codes = schemas["ErrorCode"]["enum"].values().map { it.asString() }
        assertTrue(codes.containsAll(listOf("validation_failed", "internal_error", "unauthenticated")), "codes: $codes")

        System.getProperty("lijstr.openapi.output")?.let { output ->
            val path = Path.of(output)
            Files.createDirectories(path.parent)
            Files.writeString(path, spec)
        }
    }
}
