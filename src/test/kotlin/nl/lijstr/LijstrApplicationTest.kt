package nl.lijstr

import nl.lijstr.importer.ImporterConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
@Import(TestcontainersConfiguration::class)
class LijstrApplicationTest(
    @Autowired private val context: ApplicationContext,
    @Autowired private val jdbc: JdbcClient,
) {
    @Test
    fun `baseline migration installs the shared conventions`() {
        val extensions =
            jdbc
                .sql("select extname from pg_extension")
                .query(String::class.java)
                .list()
                .toSet()
        assertTrue(extensions.containsAll(setOf("citext", "pg_trgm")), "extensions: $extensions")

        val touch =
            jdbc
                .sql("select count(*) from pg_proc where proname = 'touch_updated_at'")
                .query(Int::class.java)
                .single()
        assertEquals(1, touch)
    }

    @Test
    fun `importer stays off without the import profile`() {
        val importerBeans =
            context.beanDefinitionNames
                .mapNotNull { context.getType(it) }
                .filter { it.packageName.startsWith(ImporterConfiguration::class.java.packageName) }
        assertEquals(emptyList(), importerBeans)
    }
}
