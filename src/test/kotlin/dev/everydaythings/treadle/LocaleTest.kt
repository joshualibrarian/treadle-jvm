package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Reading a faceted value in one locale (SPEC §6.4): [Locales] looks a tag up by RFC 4647's lookup. */
class LocaleTest {
    private val labels = loadOf(
        "main" to "box: { w: 1, h: 2 }\nsizes: { en: 1, es: 2 }\nname: { en: \"Pancakes\", es: \"Tortitas\" }",
        standardLibrary = true,
    ).assertClean()

    @Test
    fun `a tag falls back by dropping its last subtag`() {
        fun titled(tags: List<String>) =
            loadOf(*tags.map { "locale/$it" to "title: \"$it\"" }.toTypedArray(), standardLibrary = true).assertClean().field("title")
        // A singleton left last goes with the subtag after it, and an empty subtag is none (RFC 4647 §3.4).
        val chains = listOf(
            "zh-Hant-TW" to listOf("zh-Hant-TW", "zh-Hant", "zh"),
            "de-DE-x-goethe" to listOf("de-DE", "de"),
            "en-" to listOf("en"),
            "zh-Hant-CN-x-private1-private2" to listOf("zh-Hant-CN", "zh-Hant", "zh"),
        )
        for ((tag, chain) in chains) {
            chain.indices.forEach { step -> assertEquals(chain[step], resolveText(titled(chain.drop(step)), tag), tag) }
        }
    }

    @Test
    fun `RFC 4647's lookup, the reader's tag, then shorter and shorter, then the unstamped value`() {
        val evaluation = loadOf(
            "locale/zh" to "cutlery: \"餐具\"",
            "locale/zh-Hant" to "cutlery: \"餐具 (繁)\"",
            "locale/en" to "cutlery: \"Cutlery\"",
            "locale/und" to "cutlery: \"🍴\"",
            "main" to "icon: \"🍴\"",
            standardLibrary = true,
        ).assertClean()
        val cutlery = evaluation.field("cutlery")
        assertEquals("餐具 (繁)", resolveText(cutlery, "zh-Hant-TW"), "zh-Hant-TW → zh-Hant")
        assertEquals("餐具", resolveText(cutlery, "zh-Hans-CN"), "zh-Hans-CN → zh-Hans → zh")
        assertEquals("Cutlery", resolveText(cutlery, "en-x-pirate"), "a private-use singleton goes with its subtag")
        assertEquals("Cutlery", resolveText(cutlery, "EN-gb"), "tags match without regard to case")
        assertNull(resolveText(cutlery, "fr"), "`und` is a tag like any other, not a wildcard")
        assertNull(resolveLocalized(cutlery, "fr"))
        assertEquals("🍴", resolveText(evaluation.field("icon"), "fr"), "the unstamped value serves every reader")
        assertEquals("Cutlery", resolveText(cutlery, "fr", "en"), "a host's own last resort, tried after the reader's tag")
        assertEquals(listOf("zh", "zh-Hant", "en", "und"), localeTags(cutlery), "every locale a value is stamped with")
    }

    @Test
    fun `text written by hand, a string for each locale tag, is read as stamped text is`() {
        val name = labels.field("name")
        assertEquals("Tortitas", resolveText(name, "es-MX"))
        assertEquals(listOf("en", "es"), localeTags(name))
    }

    @Test
    fun `a value that is no text and that no locale stamped is read as it is`() {
        for (path in listOf("box", "sizes")) {
            val value = labels.field(path)
            assertSame(value, resolveLocalized(value, "es"), path)
            assertEquals(emptyList(), localeTags(value), path)
            assertNull(resolveText(value, "es"), path)
        }
    }

    @Test
    fun `resolveText reads a size file's bare value as every locale's`() {
        val declarations = loadOf("main" to "", standardLibrary = true).declarations
        val evaluation = loadOf(
            "main" to "~locale: \"en\"\nbatter: { label: { full: \"Batter\" } }",
            "size/icon" to "batter: { label: \"🥣\" }",
            options = LoadOptions(declarations = declarations),
        ).assertClean()
        val label = assertIs<KeyedValue>(evaluation.field("batter.label"))
        val full = assertIs<KeyedValue>(label.fields.getValue("full").value)
        assertEquals("Batter", assertIs<StringValue>(full.fields.getValue("en").value).value)
        assertEquals("🥣", resolveText(label.fields.getValue("icon").value, "zh"))
    }
}
