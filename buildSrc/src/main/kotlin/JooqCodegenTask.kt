import org.flywaydb.core.Flyway
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.ForcedType
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Logging
import org.jooq.meta.jaxb.Target
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Migrates a throwaway Testcontainers Postgres with the Flyway scripts and generates jOOQ code
 * from the result, so the generated code always matches the real migrated schema. With
 * [jdbcUrl] (`-PjooqJdbcUrl`) it uses that empty database instead: the Docker image build runs
 * its own Postgres, so building needs no Docker socket.
 */
@CacheableTask
abstract class JooqCodegenTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val migrations: DirectoryProperty

    @get:Input
    abstract val postgresImage: Property<String>

    @get:Input
    @get:Optional
    abstract val jdbcUrl: Property<String>

    @get:Input
    abstract val packageName: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()

        // Flyway and jOOQ look up drivers and plugins through the context class loader.
        val thread = Thread.currentThread()
        val previousLoader = thread.contextClassLoader
        thread.contextClassLoader = javaClass.classLoader
        try {
            val url = jdbcUrl.orNull
            if (url != null) {
                generate(Db(url, "postgres", ""), output.absolutePath)
            } else {
                PostgreSQLContainer(DockerImageName.parse(postgresImage.get())).use { db ->
                    db.start()
                    generate(Db(db.jdbcUrl, db.username, db.password), output.absolutePath)
                }
            }
        } finally {
            thread.contextClassLoader = previousLoader
        }
    }

    private data class Db(val url: String, val user: String, val password: String)

    private fun generate(db: Db, directory: String) {
        Flyway.configure(javaClass.classLoader)
            .dataSource(db.url, db.user, db.password)
            .locations("filesystem:${migrations.get().asFile.absolutePath}")
            .load()
            .migrate()
        GenerationTool.generate(configuration(db, directory))
    }

    private fun configuration(db: Db, directory: String): Configuration =
        Configuration()
            .withLogging(Logging.WARN)
            .withJdbc(
                Jdbc()
                    .withDriver("org.postgresql.Driver")
                    .withUrl(db.url)
                    .withUser(db.user)
                    .withPassword(db.password),
            ).withGenerator(
                Generator()
                    .withDatabase(
                        Database()
                            .withName("org.jooq.meta.postgres.PostgresDatabase")
                            .withInputSchema("public")
                            // Spring Session owns its tables and talks to them itself.
                            .withExcludes("flyway_schema_history|spring_session.*")
                            // Extension functions (citext, pg_trgm) would flood the generated code.
                            .withIncludeRoutines(false)
                            .withTableValuedFunctionsAsTables(false)
                            .withForcedTypes(ForcedType().withName("VARCHAR").withIncludeTypes("citext")),
                    ).withGenerate(
                        Generate()
                            .withJavaTimeTypes(true)
                            .withPojos(false)
                            .withDaos(false)
                            .withFluentSetters(true),
                    ).withTarget(
                        Target()
                            .withPackageName(packageName.get())
                            .withDirectory(directory),
                    ),
            )
}
