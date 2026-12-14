package dev.everydaythings.treadle.host

import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Run
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.assertClean
import dev.everydaythings.treadle.field
import dev.everydaythings.treadle.formula
import dev.everydaythings.treadle.loadOf
import dev.everydaythings.treadle.toHost
import kotlin.test.Test
import kotlin.test.assertEquals

/** A value one load gave, handed to another as a constant or an answer: read as it is (SPEC §12.6). */
class HandedOverTest {
    private val diet = "\$diet: { food: #string }\n"
    private val reader = "$diet\$nutrition: { _: _ }\n"

    /** A nutrition table of eggs, oats and [foods] more, which a diet reads. */
    private fun nutritionOf(foods: Int): String = diet +
        "table: { egg: 78, oat: 68, ${(0 until foods).joinToString(", ") { "food$it: $it" }} }\n" +
        "caloriesHere: table[\$diet.food]\n" +
        "withSide(calories): calories + table[\$diet.food]\n" +
        "perServing(calories, servings): calories / servings"

    /** The table evaluated once, its values as a host hands them over. */
    private fun nutrition(foods: Int = 24): Map<String, Any?> {
        val shared = loadOf("nutrition" to nutritionOf(foods), standardLibrary = true).assertClean()
        return listOf("table", "caloriesHere", "withSide", "perServing").associateWith { shared.field(it) }
    }

    private fun readerOf(source: String, foods: Int = 24): Evaluation =
        loadOf("reader" to reader + source, options = LoadOptions(constants = mapOf("nutrition" to nutrition(foods))))

    /** Each error's code, message, fragment, line and fragment index. */
    private fun placed(errors: List<TreadleError>): List<List<Any?>> =
        errors.map { listOf(it.code, it.message, it.span.fragment?.name, it.span.line, it.span.fragmentIndex) }

    @Test
    fun `a value another load gave is read as it is, not evaluated again`() {
        val stepsWith = { foods: Int -> readerOf("eggs: \$nutrition.table.egg", foods).assertClean().budget.stepsTaken }
        assertEquals(stepsWith(2), stepsWith(2000), "a load reads two thousand foods for what it reads of two")
    }

    @Test
    fun `what in it reads an oracle reads the run that evaluates it`() {
        val evaluation = readerOf("here: \$nutrition.caloriesHere\nmeal: \$nutrition.withSide(30)").assertClean()
        assertEquals(
            listOf(listOf(78L, 108L), listOf(68L, 98L)),
            listOf("egg", "oat").map { food ->
                val run = Run(evaluation, mapOf("diet" to mapOf("food" to food)))
                listOf("here", "meal").map { run.evaluate(evaluation.formula(it)).value.toHost() }
            },
        )
    }

    @Test
    fun `an error that arises in it is said of its own load's fragment, by name, at no place in this load or its runs`() {
        val evaluation = readerOf("none: \$nutrition.perServing(1, 0)\nlate: \$nutrition.perServing(\$nutrition.caloriesHere, 0)")
        val said = listOf(listOf(ErrorCode.OUT_OF_RANGE, "division by zero", "nutrition", 5, Span.HOST_FRAGMENT_INDEX))
        assertEquals(said, placed(evaluation.verify()))
        val late = Run(evaluation, mapOf("diet" to mapOf("food" to "egg"))).evaluate(evaluation.formula("late"))
        assertEquals(said, placed(late.errors))
    }

    @Test
    fun `an error said of another load's fragment comes before this load's own, whichever is written first`() {
        val own = "bad: 1 & 2"
        val handedOver = "none: \$nutrition.perServing(1, 0)"
        for (source in listOf("$own\n$handedOver", "$handedOver\n$own")) {
            assertEquals(listOf("nutrition", "reader"), readerOf(source).verify().map { it.span.fragment?.name }, source)
        }
    }

    @Test
    fun `a function another load gave says its own errors of that load's fragment, and this load's argument of this load's`() {
        val lender = loadOf("nutrition" to "perGram(food): food.calories / 100\nlabel(n): n + \" kcal\"").assertClean()
        val borrower = loadOf(
            "first" to "egg: 78",
            "main" to "y: \$perGram({ calories: 1 & 2 })\nz: \$label(1)",
            options = LoadOptions(constants = listOf("perGram", "label").associateWith { lender.field(it) }),
        )
        assertEquals(
            listOf(
                listOf(ErrorCode.TYPE_MISMATCH, "nutrition", 2, Span.HOST_FRAGMENT_INDEX),
                listOf(ErrorCode.CONFLICT, "main", 1, borrower.fragments.lastIndex),
            ),
            borrower.verify().map { listOf(it.code, it.span.fragment?.name, it.span.line, it.span.fragmentIndex) },
        )
    }

    @Test
    fun `a ⊥ its own load said is read as ⊥, and said no more`() {
        val source = loadOf("nutrition" to "bad: { a: 1 } & { a: 2 }\nlazyBad: 1 + \"x\"\nok: 3")
        assertEquals(2, source.verify().size)
        val evaluation = loadOf(
            "reader" to "\$nutrition: { _: _ }\nb: \$nutrition.bad\nl: \$nutrition.lazyBad\nk: \$nutrition.ok",
            options = LoadOptions(constants = mapOf("nutrition" to source.root)),
        )
        assertEquals(emptyList(), evaluation.verify())
        assertEquals(mapOf("k" to 3L), evaluation.toHost())
    }
}
