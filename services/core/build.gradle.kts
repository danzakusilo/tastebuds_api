plugins {
    id("tastebuds.spring-service")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

// Separate from the main code, so that it still runs when that code already uses tables it has no classes for.
val jooqCodegen = sourceSets.create("jooqCodegen")

dependencies {
    implementation(project(":libs:observability"))
    implementation(platform(libs.findLibrary("spring-modulith-bom").get()))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-jooq")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation(libs.findLibrary("bucket4j-core").get())
    implementation(libs.findLibrary("bucket4j-lettuce").get())
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springframework.modulith:spring-modulith-starter-jdbc")
    implementation("org.springframework.modulith:spring-modulith-events-api")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.springframework.modulith:spring-modulith-events-kafka")
    constraints {
        runtimeOnly(libs.findLibrary("lz4-java").get())
        runtimeOnly(libs.findLibrary("snappy-java").get())
    }

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation(jooqCodegen.output)
    testImplementation("org.jooq:jooq-codegen")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-kafka")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation(libs.findLibrary("archunit-junit5").get())

    "jooqCodegenImplementation"(platform(libs.findLibrary("spring-boot-bom").get()))
    "jooqCodegenImplementation"("org.jooq:jooq-codegen")
    "jooqCodegenImplementation"("org.flywaydb:flyway-core")
    "jooqCodegenImplementation"("org.testcontainers:testcontainers-postgresql")
    "jooqCodegenRuntimeOnly"("org.flywaydb:flyway-database-postgresql")
    "jooqCodegenRuntimeOnly"("org.postgresql:postgresql")
}

val generatedJavaSources = layout.projectDirectory.dir("src/main/java")

// Rewrites the committed jOOQ classes after a new migration. Needs Docker; compiling doesn't.
tasks.register<JavaExec>("generateJooqClasses") {
    // The migrations, and the script that creates the roles they expect.
    classpath = jooqCodegen.runtimeClasspath + files("src/main/resources", "src/test/resources")
    mainClass = "dev.danya.tastebuds.core.JooqClassesKt"
    args(generatedJavaSources.asFile.path)
}

tasks.test {
    // Spring keeps the service running for every combination of settings that a test asks for, which are about 20.
    maxHeapSize = "1g"
    // JooqClassesTest compares these files with the migrations.
    inputs.dir(generatedJavaSources).withPathSensitivity(PathSensitivity.RELATIVE)
}

kover {
    currentProject {
        sources { excludedSourceSets.add("jooqCodegen") }
    }
}
