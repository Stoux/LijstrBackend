package nl.lijstr.importer

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.importer.site2014.Site2014Dump
import nl.lijstr.importer.site2014.Site2014Importer
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * `lijstr.import.*`. Bound by hand in [ImporterConfiguration]: the app scans `@ConfigurationProperties`,
 * and this module must leave no bean outside the import profile.
 */
data class ImportProperties(
    val mysqlUrl: String = "jdbc:mysql://127.0.0.1:3306/lijstr",
    val mysqlUser: String = "root",
    val mysqlPassword: String = "",
    val reportDir: Path = Path.of("build/import"),
    /** Fetch every movie from TMDB again, also the ones already in the catalog. */
    val refreshCatalog: Boolean = false,
    val parallelism: Int = 16,
    /** Only match and fetch the films, no user data (pre-warming production before cutover). */
    val catalogOnly: Boolean = false,
    /** The 2014 PHP site's dump, loaded into its own MySQL database (same user and password). */
    val site2014Url: String = "jdbc:mysql://127.0.0.1:3306/lijstr2014",
    /** 2014 table prefix (the person) to Lijstr user id, for a table that doesn't match a user by name. */
    val site2014People: Map<String, Long> = emptyMap(),
    /** 2014 table prefixes to leave out (people no longer in the group); give them at run time. */
    val site2014Skip: Set<String> = emptySet(),
)

/**
 * Every bean in this module carries `@Profile(IMPORT_PROFILE)`; `ImporterProfileTest` enforces it.
 * Run the import once with
 * `./gradlew bootRun --args='--spring.profiles.active=local,import --lijstr.import.run=true'`.
 */
@Configuration(proxyBeanMethods = false)
@Profile(IMPORT_PROFILE)
class ImporterConfiguration {
    @Bean
    fun legacyImporter(
        environment: Environment,
        sync: CatalogSync,
        dsl: DSLContext,
    ): LegacyImporter {
        val properties = properties(environment)
        val mapper = jacksonObjectMapper()
        return LegacyImporter(
            dump = { LegacyDump(properties.mysqlUrl, properties.mysqlUser, properties.mysqlPassword).read() },
            matcher = MovieMatcher(sync, dsl, properties.refreshCatalog, properties.parallelism),
            store = ImportStore(dsl) { mapper.writeValueAsString(it) },
            dsl = dsl,
            reportDir = properties.reportDir,
            catalogOnly = properties.catalogOnly,
        )
    }

    @Bean
    fun site2014Importer(
        environment: Environment,
        sync: CatalogSync,
        dsl: DSLContext,
    ): Site2014Importer {
        val p = properties(environment)
        return Site2014Importer(
            dump = { Site2014Dump(p.site2014Url, p.mysqlUser, p.mysqlPassword).read() },
            sync = sync,
            dsl = dsl,
            explicit = p.site2014People,
            skip = p.site2014Skip,
            reportDir = p.reportDir,
        )
    }

    /** `lijstr.import.run2014=true`: the 2014 series on top of an imported database, then exit. */
    @Bean
    @ConditionalOnBooleanProperty("lijstr.import.run2014")
    fun site2014Runner(
        importer: Site2014Importer,
        context: ApplicationContext,
    ) = ApplicationRunner { exitWith(context) { importer.run().clean } }

    /** `lijstr.import.run=true`: import, then exit (non-zero when the report isn't clean). */
    @Bean
    @ConditionalOnBooleanProperty("lijstr.import.run")
    fun importRunner(
        importer: LegacyImporter,
        context: ApplicationContext,
    ) = ApplicationRunner { exitWith(context) { importer.run().clean } }

    private fun properties(environment: Environment): ImportProperties =
        Binder.get(environment).bindOrCreate("lijstr.import", ImportProperties::class.java)

    /** Runs [run], then exits: 0 when its report is clean. */
    private fun exitWith(
        context: ApplicationContext,
        run: () -> Boolean,
    ): Nothing {
        val clean =
            runCatching(run)
                .onFailure { log.error("Import failed", it) }
                .getOrDefault(false)
        exitProcess(SpringApplication.exit(context, { if (clean) 0 else 1 }))
    }

    private companion object {
        val log = LoggerFactory.getLogger(ImporterConfiguration::class.java)
    }
}

const val IMPORT_PROFILE = "import"
