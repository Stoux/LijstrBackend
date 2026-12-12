package nl.lijstr.importer

import nl.lijstr.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import kotlin.test.assertNotNull

@SpringBootTest
@ActiveProfiles(IMPORT_PROFILE)
@Import(TestcontainersConfiguration::class)
class ImporterProfileTest(
    @Autowired private val context: ApplicationContext,
) {
    @Test
    fun `importer is active under the import profile`() {
        assertNotNull(context.getBean(ImporterConfiguration::class.java))
    }
}
