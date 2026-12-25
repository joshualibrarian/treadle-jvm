package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.TagParser
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.describeDefinitions
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.load
import dev.everydaythings.treadle.messages
import dev.everydaythings.treadle.runField
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.shape
import dev.everydaythings.treadle.tagged
import dev.everydaythings.treadle.toHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A host's own tags (SPEC §8.1): values of their own type, held by the canonical text their parsers give. */
class TagsTest {
    private val sku =
        TagParser { payload -> payload.uppercase().takeIf { Regex("[a-z]{2}-[0-9]+", RegexOption.IGNORE_CASE).matches(payload) } }

    private fun loadWith(source: String, parser: TagParser = sku, constants: Map<String, Any?> = emptyMap()) =
        load(listOf(Fragment("main", source)), LoadOptions(constants = constants, tags = mapOf("sku" to parser)))

    @Test
    fun `a host's tag writes values of its own type, each its canonical text`() {
        val evaluation = loadWith("a: sku`ab-12`\nb: #sku & sku`AB-12`").assertClean()
        assertEquals("sku`AB-12`", evaluation.field("a").toString())
        assertEquals(mapOf("a" to "AB-12", "b" to "AB-12"), evaluation.toHost())
        assertEquals(listOf("sku`a1` is no payload of the host's tag `sku`"), loadWith("a: sku`a1`").messages())
    }

    @Test
    fun `a host may give no tag a definition may not have`() {
        for (name in listOf("int", "color", "instant", "true", "_", "e\u0301", "a-b", "")) {
            val refused = assertFailsWith<IllegalArgumentException> {
                load(listOf(Fragment("main", "a: 1")), LoadOptions(tags = mapOf(name to sku)))
            }
            assertEquals(
                true,
                refused.message?.endsWith(
                    "cannot be a host's tag — a host's tag is a name a definition may have, in NFC, and no primitive type's",
                ),
            )
        }
    }

    @Test
    fun `a parser that cannot answer fails as a host's function does`() {
        val failing = loadWith("a: sku`ab-12`", TagParser { error("the catalogue is offline") })
        assertEquals(listOf(ErrorCode.HOST_FAILURE), failing.codes())
        assertEquals(listOf("the host could not read sku`ab-12` — the catalogue is offline"), failing.messages())
    }

    @Test
    fun `a payload a run gives is read by the host's parser at the run`() {
        val evaluation = loadWith("\$shelf: { code: #string }\nitem: sku`\${\$shelf.code}-12`").assertClean()
        assertEquals("CD-12", evaluation.runField("item", mapOf("shelf" to mapOf("code" to "cd"))).value.toHost())
    }

    @Test
    fun `a host builds a value of its own tag from its canonical text`() {
        fun handed(value: Any) =
            loadWith("\$stock: { best: #sku }\nbest: \$stock.best", constants = mapOf("stock" to mapOf("best" to value)))
        assertEquals(mapOf("best" to "AB-12"), handed(tagged("sku", "AB-12")).assertClean().toHost())
        assertEquals(
            listOf(
                "\$stock.best: \"color\" cannot be a host's tag — a host's tag is a name a definition may have, in NFC, and no primitive type's",
            ),
            handed(tagged("color", "#fff")).messages(),
        )
        assertEquals(
            listOf("\$stock.best: the host's answer does not satisfy `\$stock` — \"AB-12\" is not a #sku"),
            handed("AB-12").messages(),
        )
    }

    @Test
    fun `a host's tag's type reflects as the tag`() {
        val item = describeDefinitions(loadWith("#item: { code: #sku }").assertClean()).getValue("#item").shape
        assertEquals(SchemaType.Tag("sku"), item.fields.single().type)
    }
}
