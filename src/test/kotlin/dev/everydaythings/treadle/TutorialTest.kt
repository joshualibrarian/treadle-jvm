package dev.everydaythings.treadle

import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** The language's TUTORIAL.md, step 10: its Kotlin host, which is TutorialHost.kt, run as written against the service it builds. */
class TutorialTest {
    /** The tutorial's `kotlin` block, and the output it shows after it. */
    private val written = checkNotNull(HOST_AND_OUTPUT.find(File(examplesDir().parentFile, "TUTORIAL.md").readText())) {
        "TUTORIAL.md has no `kotlin` block with its output after it"
    }

    @Test
    fun `the tutorial's Kotlin host is this suite's TutorialHost, word for word`() {
        assertEquals(written.groupValues[1], File("src/test/kotlin/TutorialHost.kt").readText())
    }

    @Test
    fun `the tutorial's Kotlin host loads the service it builds, and prints what the tutorial shows`(@TempDir directory: Path) {
        examplesDir().resolve("service").copyRecursively(directory.resolve("service").toFile())
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val host = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "TutorialHostKt").directory(directory.toFile())
        host.environment()["CLUSTER_TOKEN"] = "a secret"
        // What it complains of goes to a file, so neither stream waits on the other's reader.
        val complaints = directory.resolve("complaints.txt").toFile()
        val process = host.redirectError(complaints).start()
        val printed = process.inputStream.bufferedReader().readText()
        assertEquals(0 to "", process.waitFor() to complaints.readText())
        assertEquals(written.groupValues[2], printed)
    }

    private companion object {
        val HOST_AND_OUTPUT = Regex("^```kotlin\n(.*?)^```\n\n```\n(.*?)^```$", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL))
    }
}
