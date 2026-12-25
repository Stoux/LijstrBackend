import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import kotlinx.kover.gradle.plugin.dsl.KoverReportFilter
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
}

group = "nl.lijstr"
version = "3.0.0-SNAPSHOT"

val javaVersion = libs.versions.java.get()
val postgresImageName = "postgres:18"
val jooqPackage = "nl.lijstr.platform.jooq"
val jooqOutput = layout.buildDirectory.dir("generated/jooq")
val openApiOutput = layout.buildDirectory.file("openapi.json")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }
}

kotlin {
    jvmToolchain(javaVersion.toInt())
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget(javaVersion)
        freeCompilerArgs.add("-Xjsr305=strict")
        allWarningsAsErrors = true
    }
}

springBoot {
    buildInfo()
}

// Only the boot jar, so the Dockerfile picks up exactly one jar.
tasks.jar {
    enabled = false
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(platform(libs.spring.modulith.bom))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.jooq)
    implementation(libs.spring.boot.starter.session.jdbc)
    implementation(libs.spring.boot.starter.mail)
    implementation(libs.spring.security.webauthn)
    implementation(libs.spring.modulith.starter.core)
    implementation(libs.springdoc.webmvc.api)
    implementation(libs.sentry.spring.boot)
    implementation(libs.sentry.logback)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.kotlin.reflect)
    implementation(libs.caffeine)
    implementation(libs.zxing.core)
    implementation(libs.mysql)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.spring.modulith.starter.test)
    testImplementation(libs.spring.modulith.docs)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.testcontainers.mysql)
    testImplementation(libs.wiremock)
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.mockk)
    testImplementation(libs.webauthn4j.test)
    testRuntimeOnly(libs.junit.launcher)
}

val generateJooq =
    tasks.register<JooqCodegenTask>("generateJooq") {
        description = "Generates jOOQ code from the Flyway-migrated schema in a Testcontainers Postgres."
        group = "build"
        migrations = layout.projectDirectory.dir("src/main/resources/db/migration")
        postgresImage = postgresImageName
        // The Docker build passes its own empty Postgres instead of Testcontainers.
        jdbcUrl = providers.gradleProperty("jooqJdbcUrl")
        packageName = jooqPackage
        outputDirectory = jooqOutput
    }

sourceSets.main {
    java.srcDir(generateJooq)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("lijstr.openapi.output", openApiOutput.get().asFile.absolutePath)
    // Tests call jobs directly, never on a schedule.
    systemProperty("lijstr.jobs.enabled", "false")
    // A throwaway key, so connection API keys can be encrypted in tests.
    systemProperty("LIJSTR_APP_KEY", "test-only-app-key")
    // A dead SMTP port: tests capture mail in memory, so a running Mailpit can't hide a real send.
    systemProperty("spring.mail.port", "1")
    // Every distinct test context stays cached; bound the cache and give metaspace room, or CI runs out.
    systemProperty("spring.test.context.cache.maxSize", "12")
    maxHeapSize = "2g"
    jvmArgs("-XX:MaxMetaspaceSize=1g")
}

val openApiTest = "nl.lijstr.platform.web.OpenApiSpecTest"

tasks.test {
    filter { excludeTestsMatching(openApiTest) }
}

val openApi =
    tasks.register<Test>("openApi") {
        description = "Boots the app against Testcontainers Postgres and writes build/openapi.json."
        group = "documentation"
        testClassesDirs =
            sourceSets.test
                .get()
                .output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        filter { includeTestsMatching(openApiTest) }
        outputs.file(openApiOutput)
    }

tasks.check {
    dependsOn(openApi)
}

ktlint {
    version = libs.versions.ktlint.cli
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("config/detekt/detekt.yml"))
}

val koverExcludes =
    Action<KoverReportFilter> {
        packages(jooqPackage)
        // Modulith marker classes, never instantiated.
        classes("*.ModuleInfo")
    }

kover {
    currentProject {
        // Same classes as the total report, narrowed by filters below to the logic packages.
        createVariant("logic") {
            add("jvm")
        }
    }
    reports {
        filters {
            excludes(koverExcludes)
        }
        // Hard minimum only on the logic packages; everything else is reported, not enforced.
        variant("logic") {
            filters {
                includes {
                    classes("nl.lijstr.importer.*", "*.calculation.*", "*.permission.*")
                }
                excludes(koverExcludes)
            }
            verify {
                rule("Logic packages") {
                    bound {
                        minValue = 80
                        coverageUnits = CoverageUnit.LINE
                    }
                }
            }
        }
    }
}

tasks.check {
    dependsOn("koverVerifyLogic", "koverXmlReport", "koverHtmlReport")
}
