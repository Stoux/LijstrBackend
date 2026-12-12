package nl.lijstr.importer

import nl.lijstr.catalog.CatalogSync
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Run the import once with
 * `./gradlew bootRun --args='--spring.profiles.active=local,import --lijstr.import.run=true'`.
 */
@ConfigurationProperties("lijstr.import")
data class ImportProperties(
    val mysqlUrl: String = "jdbc:mysql://127.0.0.1:3306/lijstr",
    val mysqlUser: String = "root",
    val mysqlPassword: String = "",
    val reportDir: Path = Path.of("build/import"),
    /** Fetch every movie from TMDB again, also the ones already in the catalog. */
    val refreshCatalog: Boolean = false,
    val parallelism: Int = 16,
)

/** Every bean in this module carries `@Profile(IMPORT_PROFILE)`; `ImporterProfileTest` enforces it. */
@Configuration(proxyBeanMethods = false)
@Profile(IMPORT_PROFILE)
@EnableConfigurationProperties(ImportProperties::class)
class ImporterConfiguration {
    @Bean
    fun legacyImporter(
        properties: ImportProperties,
        sync: CatalogSync,
        dsl: DSLContext,
    ): LegacyImporter {
        val mapper = jacksonObjectMapper()
        return LegacyImporter(
            dump = { LegacyDump(properties.mysqlUrl, properties.mysqlUser, properties.mysqlPassword).read() },
            matcher = MovieMatcher(sync, dsl, properties.refreshCatalog, properties.parallelism),
            store = ImportStore(dsl) { mapper.writeValueAsString(it) },
            dsl = dsl,
            reportDir = properties.reportDir,
        )
    }

    /** `lijstr.import.run=true`: import, then exit (non-zero when the report isn't clean). */
    @Bean
    @ConditionalOnBooleanProperty("lijstr.import.run")
    fun importRunner(
        importer: LegacyImporter,
        context: ApplicationContext,
    ) = ApplicationRunner {
        val clean =
            runCatching { importer.run().clean }
                .onFailure { log.error("Import failed", it) }
                .getOrDefault(false)
        exitProcess(SpringApplication.exit(context, { if (clean) 0 else 1 }))
    }

    private companion object {
        val log = LoggerFactory.getLogger(ImporterConfiguration::class.java)
    }
}

const val IMPORT_PROFILE = "import"
