package dev.danya.tastebuds.core

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.walk
import kotlin.test.assertEquals

class JooqClassesTest {
    @Test
    fun `the committed jOOQ classes match the migrations`(
        @TempDir generated: Path,
    ) {
        JooqClasses.generate(generated)

        assertEquals(
            sources(generated),
            sources(Path.of("src/main/java")),
            "run ./gradlew :services:core:generateJooqClasses and commit the result",
        )
    }

    private fun sources(directory: Path): Map<String, String> =
        directory.walk().associate { it.relativeTo(directory).toString() to it.readText() }.toSortedMap()
}
