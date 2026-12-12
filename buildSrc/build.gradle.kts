plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.build.jooq.codegen)
    implementation(libs.build.flyway.postgresql)
    implementation(libs.build.testcontainers.postgresql)
    implementation(libs.build.postgresql)
}
