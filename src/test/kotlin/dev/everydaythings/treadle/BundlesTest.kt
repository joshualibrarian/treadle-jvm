package dev.everydaythings.treadle

import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/** The directory form (SPEC §2.7) where the conformance suite cannot reach it: a host's paths and roots, the order by code unit, and an archive. */
class BundlesTest {
    private fun order(vararg names: String): List<String> = orderFragments(names.map { Fragment(it, "") }).map { it.name }

    @Test
    fun `a directory reads as a bundle, its fragments named and in load order`(@TempDir directory: Path) {
        directory.resolve("locale").createDirectories()
        directory.resolve("recipe.treadle").writeText("x: 1")
        directory.resolve("locale/es.treadle").writeText("y: 2")
        directory.resolve("notes.txt").writeText("not a fragment")
        assertEquals(listOf("locale/es", "recipe"), readBundle(directory).map { it.name })
    }

    @Test
    fun `two files of one name are read in their paths' order, and the first binds`(@TempDir directory: Path) {
        directory.resolve("kitchen/locale").createDirectories()
        directory.resolve("kitchen/extra/locale").createDirectories()
        directory.resolve("kitchen/locale/es.treadle").writeText("name: \"Tortitas\"")
        directory.resolve("kitchen/extra/locale/es.treadle").writeText("name: \"Otra\"")
        val fragments = readBundle(directory.resolve("kitchen"))
        assertEquals(listOf("Otra", "Tortitas"), fragments.map { it.source.substringAfter('"').substringBefore('"') })
        val evaluation = load(fragments)
        assertEquals(listOf(ErrorCode.DUPLICATE_NAME), evaluation.codes())
        assertEquals("Otra", resolveText(evaluation.field("name"), "es"))
    }

    @Test
    fun `the order is by UTF-16 code unit, not by code point`() {
        // U+10000 is the surrogate pair 0xD800 0xDC00, so it sorts before U+FFFD by code unit, after by code point.
        assertEquals(listOf("\uD800\uDC00", "\uFFFD"), order("\uFFFD", "\uD800\uDC00"))
    }

    @Test
    fun `two fragments of one name are ordered by their paths, whatever order they are given in`() {
        val given =
            listOf(Fragment("locale/es", "b", path = "z/locale/es.treadle"), Fragment("locale/es", "a", path = "y/locale/es.treadle"))
        assertEquals(listOf("a", "b"), orderFragments(given).map { it.source })
    }

    @Test
    fun `two fragments of one name are ordered by their paths alike, whichever separator the host writes`() {
        fun paths(separator: String): List<String> = orderFragments(
            listOf("a0", "a").map { root ->
                Fragment("locale/es", root, path = listOf(root, "locale", "es.treadle").joinToString(separator))
            },
        ).map { it.source }
        assertEquals(paths("/"), paths("\\"))
    }

    @Test
    fun `a fragment is named by its stem and the one directory that holds it, whichever separator the path uses`() {
        assertEquals("recipe", fragmentName("recipe.treadle"))
        assertEquals("locale/es", fragmentName("kitchen/locale/es.treadle"), "one level of directory, however deep")
        assertEquals("es", fragmentName("./es.treadle"))
        assertEquals("dir/win", fragmentName("dir\\win.treadle"))
        assertEquals("locale/es", fragmentName("recipes\\pancakes\\locale\\es.treadle"))
    }

    @Test
    fun `a fragment is named from its path below a root, whichever separator the path uses`() {
        assertEquals("recipe", fragmentName("kitchen/recipe.treadle", root = "kitchen"))
        assertEquals("recipe", fragmentName("/some/where/recipe.treadle", root = "/some/where"))
        assertEquals("recipe", fragmentName("/some/where/recipe.treadle", root = "/some/where/"))
        assertEquals("locale/es", fragmentName("recipes\\pancakes\\locale\\es.treadle", root = "recipes\\pancakes"))
    }

    @Test
    fun `a root is stripped only where it ends at a segment`() {
        assertEquals("whereelse/x", fragmentName("/some/whereelse/x.treadle", root = "/some/where"))
    }

    @Test
    fun `a fragment writes @schema where its root writes it, malformed or not, and nowhere else`() {
        assertEquals(true, writesSchema("@schema: { id: \"example.pantry\", version: 1 }"))
        assertEquals(true, writesSchema("@schema: { id: \"example.pantry\" version: 1 }"))
        assertEquals(false, writesSchema("card: { @schema: { id: \"example.card\", version: 1 } }"))
        assertEquals(false, writesSchema("#card: { @schema: { id: \"example.card\", version: 1 } }"))
        assertEquals(false, writesSchema("schema: 1"))
    }

    @Test
    fun `a tree's files are each a fragment of the nearest bundle's own directory above them, else of the top`() {
        val schema = "@schema: { id: \"example.x\", version: 1 }"
        val bundles = bundlesIn(
            mapOf(
                "cookbook.treadle" to "",
                "about/preface.treadle" to "",
                "recipes/pancakes/recipe.treadle" to schema,
                "recipes/pancakes/locale/es.treadle" to "",
                "recipes/pancakes/steps/deep/step.treadle" to schema,
                "recipes/notes.md" to "",
            ),
        )
        assertEquals(
            mapOf(
                "" to listOf("about/preface about/preface.treadle", "cookbook cookbook.treadle"),
                "recipes/pancakes" to listOf("locale/es locale/es.treadle", "recipe recipe.treadle"),
                "recipes/pancakes/steps/deep" to listOf("step step.treadle"),
            ),
            bundles.mapValues { (_, fragments) -> fragments.map { "${it.name} ${it.path}" } },
        )
        assertEquals(listOf("", "recipes/pancakes", "recipes/pancakes/steps/deep"), bundles.keys.toList())
    }

    @Test
    fun `a tree whose top holds no fragment of its own has no bundle at the top`() {
        assertEquals(setOf("a"), bundlesIn(mapOf("a/x.treadle" to "@schema: { id: \"example.a\", version: 1 }")).keys)
    }

    @Test
    fun `a directory's bundle leaves out a directory in it that is a bundle's own`(@TempDir directory: Path) {
        directory.resolve("pantry").createDirectories()
        directory.resolve("main.treadle").writeText("name: \"kitchen\"")
        directory.resolve("pantry/stock.treadle").writeText("@schema: { id: \"example.pantry\", version: 1 }\nflour: 2")
        assertEquals(listOf("main"), readBundle(directory).map { it.name })
        assertEquals(listOf("stock"), readBundle(directory.resolve("pantry")).map { it.name })
    }

    @Test
    fun `an archive holds the bundles its directory would, each read from it as from the directory`(@TempDir directory: Path) {
        // The container form is the directory form (SPEC §12.4): a `mimetype` entry is no fragment.
        val archive = directory.resolve("backup.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            val entries = listOf(
                "mimetype" to "application/x-treadle",
                "recipes/pancakes/recipe.treadle" to "@schema: { id: \"example.recipe\", version: 1 }",
                "backup.treadle" to "@schema: { id: \"example.backup\", version: 1 }",
            )
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        FileSystems.newFileSystem(archive).use { container ->
            assertEquals(listOf("backup"), readBundle(container.getPath("/")).map { it.name })
            assertEquals(listOf("recipe"), readBundle(container.getPath("/recipes/pancakes")).map { it.name })
        }
    }
}
