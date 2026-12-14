package dev.everydaythings.treadle

import dev.everydaythings.treadle.schema.SchemaDefinition
import dev.everydaythings.treadle.schema.SchemaShape
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.NumberValue
import dev.everydaythings.treadle.value.Outcome
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.Value
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** A contract the run tests answer: `site.n`. */
internal const val SITE = "\$site: { n: #int }\n"

/** Named fragments loaded as one bundle under [options], behind the standard library only where [standardLibrary] asks for it. */
internal fun loadOf(
    vararg sources: Pair<String, String>,
    standardLibrary: Boolean = false,
    options: LoadOptions = LoadOptions(),
): Evaluation = load(sources.map { (name, source) -> Fragment(name, source) }, options.withStandardLibrary(standardLibrary))

/** One fragment, named `t`, loaded as [loadOf] loads one. */
internal fun loadOne(source: String, standardLibrary: Boolean = false, options: LoadOptions = LoadOptions()): Evaluation =
    loadOf("t" to source, standardLibrary = standardLibrary, options = options)

/** Several fragments, `f0`, `f1`, … in order. */
internal fun loadMany(vararg sources: String): Evaluation =
    loadOf(*sources.mapIndexed { index, source -> "f$index" to source }.toTypedArray())

/** One fragment, `main`, behind the standard library, which loads clean. */
internal fun loadedClean(source: String): Evaluation = loadOf("main" to source, standardLibrary = true).assertClean()

/** What a parse of [source] says. */
internal fun messagesOf(source: String): List<String> = parse(Fragment("t", source)).errors.map { it.message }

/** The struct or sequence a definition is. */
internal val SchemaDefinition.shape: SchemaShape
    get() = when (val type = type) {
        is SchemaType.Struct -> type.shape
        is SchemaType.Sequence -> type.shape
        else -> fail("#$name is $type, no struct or sequence")
    }

/** The value at a dotted [path] through structs and sequences. */
internal fun Evaluation.field(path: String): Value {
    var current: Value = root
    for (part in path.split(".")) {
        val binding = (current as? KeyedValue)?.fields?.get(part)
            ?: fail("no field \"$part\" in $current (looking for \"$path\")")
        current = binding.value
    }
    return current
}

/** The formula at [path]. */
internal fun Evaluation.formula(path: String): FormulaValue = assertIs<FormulaValue>(field(path), path)

/** The exact integer at [path], one a `Long` holds. */
internal fun Evaluation.int(path: String): Long {
    val number = assertIs<NumberValue>(field(path))
    assertTrue(number.isInteger, "$path is $number")
    return assertNotNull(number.exact).numerator.longValueExact()
}

internal fun Evaluation.string(path: String): String = assertIs<StringValue>(field(path)).value

/** The text of this source that [span] covers. */
internal fun String.at(span: Span): String = substring(span.start, span.end)

/** The answer an [Outcome] holds, failing where it holds a refusal. */
internal fun <T> Outcome<T>.ok(): T = assertIs<Outcome.Ok<T>>(this).value

/** A quantity as it crosses to the host by default. */
internal fun exportedQuantity(value: Any, unit: String): Map<String, Any> = mapOf("value" to value, "unit" to unit)

internal fun Evaluation.codes(): List<ErrorCode> = verify().map { it.code }

internal fun Evaluation.messages(): List<String> = verify().map { it.message }

internal fun Evaluation.assertClean(): Evaluation {
    assertEquals(emptyList(), verify().map { it.format() }, verify().joinToString("\n") { it.render() })
    return this
}

/** The formula at [path], run with the oracles answering [answers]. */
internal fun Evaluation.runField(path: String, answers: Map<String, Any?> = emptyMap(), options: RunOptions = RunOptions()): RunResult =
    Run(this, answers, options).evaluate(formula(path))

/** [body] on a thread of its own, with a stack of [bytes] (by default far below the JVM's); what it throws is thrown here. */
internal fun <T> onStack(bytes: Long = 256L * 1024, body: () -> T): T {
    var result: Result<T>? = null
    val thread = Thread(null, { result = runCatching(body) }, "stack-of-$bytes", bytes)
    thread.start()
    thread.join()
    return checkNotNull(result).getOrThrow()
}

/** The conformance suite the tests run: spec/'s, or that of the working tree `-PspecDir` names. */
internal fun conformanceDir(): File = languageDirectory("conformance")

/** The language's examples, which the tests load as its README runs them. */
internal fun examplesDir(): File = languageDirectory("examples")

/** The language's standard library, as its `core/` writes it. */
internal fun coreDir(): File = languageDirectory("core")

/** The language's directory [name]: spec/'s, or that of the working tree `-PspecDir` names. */
private fun languageDirectory(name: String): File {
    val directory = System.getProperty("treadle.$name")?.let { File(it) } ?: File(System.getProperty("user.dir"), "spec/$name")
    assertTrue(directory.isDirectory, "$directory is missing: run `git submodule update --init`")
    return directory
}
