package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.codes
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.fromHost
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.loadOne
import dev.everydaythings.treadle.takeDefaults
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a host does with its values: asks what they leave unanswered, takes their defaults, finds where they were written. */
class HostValuesTest {
    private val recipes = loadOne("#recipe: { name: #string, serves: 1..12 }\ntoast: { name: \"Toast\" }").assertClean()
    private val recipe = recipes.definitions.getValue("recipe").value

    @Test
    fun `a host is told the demands its load did not say, at the claim that writes the value, and at no place for a value it built`() {
        val evaluation = loadOne("#recipe: { name: #string, serves: #int }\npancakes: #recipe & { name: \"Pancakes\" }")
        assertEquals(listOf(ErrorCode.MISSING_REQUIRED), evaluation.codes())
        assertEquals(emptyList(), evaluation.unansweredDemands(evaluation.field("pancakes")))
        val met = recipes.meet(recipe, fromHost(mapOf("name" to "Pancakes")))
        assertEquals(
            listOf("missing-required: serves: has no value — its shape requires 1..12"),
            recipes.unansweredDemands(met.value).map { it.format() },
        )
        assertEquals(emptyList(), recipes.unansweredDemands(recipes.meet(recipe, fromHost(mapOf("name" to "Toast", "serves" to 1))).value))
        val toast = recipes.meet(recipe, recipes.field("toast")).value
        assertEquals(
            listOf("2:1: serves: has no value — its shape requires 1..12"),
            recipes.unansweredDemands(toast).map { "${it.span.line}:${it.span.column}: ${it.message}" },
        )
    }

    @Test
    fun `a host's demands walk spends the load's budgets, and says the one that stops it`() {
        var nested: Map<String, Any?> = mapOf("a" to 1)
        repeat(450) { nested = mapOf("a" to nested) }
        val deep = fromHost(nested, Budgets(depth = 4_500))
        assertEquals(emptyList(), loadOne("", options = LoadOptions(budgets = Budgets(depth = 4_500))).unansweredDemands(deep))
        assertEquals(
            listOf(ErrorCode.BUDGET_DEPTH to "evaluation nests deeper than 400 levels"),
            loadOne("").unansweredDemands(deep).map { it.code to it.message },
        )
    }

    @Test
    fun `a pattern in a #pattern field is data and answers, and a bare pattern only constrains`() {
        val evaluation = loadOne("#notation: { shape: #pattern }\niso: #notation & { shape: pattern`[a-z]+` }").assertClean()
        val shape = assertIs<PatternValue>(evaluation.field("iso.shape"))
        assertTrue(shape.isDatum, "a pattern`…` in a #pattern field is data")
        assertTrue(shape.isAnswer)
        assertFalse(loadOne("x: pattern`[a-z]+`").field("x").isAnswer, "a bare pattern constrains; it is not data")
    }

    @Test
    fun `a host takes every default of what has been read, at every depth`() {
        val evaluation = loadOne("size: *\"m\" | \"s\"\nbox: { lid: { colour: *\"red\" | \"blue\" } }").assertClean()
        val taken = assertIs<StructValue>(takeDefaults(evaluation.root))
        assertEquals("m", assertIs<StringValue>(taken.fields.getValue("size").value).value)
        val lid = assertIs<StructValue>(assertIs<StructValue>(taken.fields.getValue("box").value).fields.getValue("lid").value)
        assertEquals("red", assertIs<StringValue>(lid.fields.getValue("colour").value).value)
    }

    @Test
    fun `a field tells where each fragment wrote it, in load order`() {
        val evaluation = loadOf(
            "a" to "kitchen: { pancakes: { serves: 4 } }",
            "b" to "kitchen: { for k in [\"pancakes\"] { (k): { serves: 4 } } }\ntoast: { serves: 1 }",
            "c" to "kitchen: { pancakes: { serves: 4 } }",
        ).assertClean()
        fun writtenAt(path: String): List<String> {
            val container = assertIs<StructValue>(evaluation.field(path.substringBeforeLast(".")))
            return container.fields.getValue(path.substringAfterLast(".")).writtenSpans.map { it.toString() }
        }
        assertEquals(listOf("a:1:12", "b:1:36", "c:1:12"), writtenAt("kitchen.pancakes"), "a generated field among them")
        assertEquals(listOf("a:1:24", "b:1:43", "c:1:24"), writtenAt("kitchen.pancakes.serves"))
        assertEquals(listOf("b:2:10"), writtenAt("toast.serves"))
    }
}
