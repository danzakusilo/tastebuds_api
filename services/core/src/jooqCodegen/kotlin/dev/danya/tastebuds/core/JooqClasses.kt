package dev.danya.tastebuds.core

import org.flywaydb.core.Flyway
import org.jooq.codegen.GenerationTool
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.nio.file.Path

/**
 * Generates the jOOQ classes from the migrations, with a throwaway database. The classes are committed, so compiling
 * needs no database. `./gradlew :services:core:generateJooqClasses` writes them, and JooqClassesTest fails when they no
 * longer match the migrations.
 */
object JooqClasses {
    /** Also the database of the integration tests. */
    val POSTGRES_IMAGE: DockerImageName =
        DockerImageName.parse("pgvector/pgvector:0.8.7-pg17").asCompatibleSubstituteFor("postgres")

    /** A module owns its tables: their classes live inside its package, out of reach of the other modules. */
    private val tablesByModule =
        mapOf(
            "catalog" to "media|media_entry|media_mention|answered_search|starter_catalog|cover_lookup|cover_service",
            "takes" to "take",
            "vibes" to "media_vibe|llm_month|llm_call|note_reading|take_reading",
            "matching" to "quick_match",
        )

    fun generate(sourceDirectory: Path) {
        PostgreSQLContainer(POSTGRES_IMAGE)
            .withInitScript("testcontainers/postgres-init.sql")
            .use { postgres ->
                postgres.start()
                Flyway
                    .configure()
                    .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                    .defaultSchema("core")
                    .load()
                    .migrate()
                tablesByModule.forEach { (module, tables) ->
                    GenerationTool.generate(configuration(postgres, module, tables, sourceDirectory))
                }
            }
    }

    private fun configuration(
        postgres: PostgreSQLContainer,
        module: String,
        tables: String,
        sourceDirectory: Path,
    ) = Configuration()
        .withJdbc(Jdbc().withUrl(postgres.jdbcUrl).withUser(postgres.username).withPassword(postgres.password))
        .withGenerator(
            Generator()
                .withDatabase(Database().withInputSchema("core").withIncludes(tables))
                .withGenerate(
                    Generate()
                        .withJavadoc(false)
                        .withComments(false)
                        .withImplicitJoinPathsToOne(false)
                        .withImplicitJoinPathsToMany(false)
                        .withImplicitJoinPathsManyToMany(false),
                ).withTarget(
                    Target()
                        .withPackageName("dev.danya.tastebuds.core.$module.db")
                        .withDirectory(sourceDirectory.toString()),
                ),
        )
}

fun main(args: Array<String>) = JooqClasses.generate(Path.of(args.single()))
