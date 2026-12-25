@file:JvmName("Treadle")

package dev.everydaythings.treadle

import dev.everydaythings.treadle.eval.COLOR_HINT
import dev.everydaythings.treadle.eval.HOST_TAG_RULE
import dev.everydaythings.treadle.eval.Loader
import dev.everydaythings.treadle.eval.canonicalColor
import dev.everydaythings.treadle.eval.isHostTagName
import dev.everydaythings.treadle.eval.requireHostTags
import dev.everydaythings.treadle.host.HostAnswers
import dev.everydaythings.treadle.host.HostCalls
import dev.everydaythings.treadle.host.Importer
import dev.everydaythings.treadle.host.annotations
import dev.everydaythings.treadle.host.defaultsTaken
import dev.everydaythings.treadle.host.definitionAnnotations
import dev.everydaythings.treadle.host.exported
import dev.everydaythings.treadle.host.provenance
import dev.everydaythings.treadle.host.reflectAxes
import dev.everydaythings.treadle.host.reflectContracts
import dev.everydaythings.treadle.host.reflectDefinitions
import dev.everydaythings.treadle.host.reflectType
import dev.everydaythings.treadle.host.schemaMismatches
import dev.everydaythings.treadle.number.DIVISION_BY_ZERO
import dev.everydaythings.treadle.number.Ratio
import dev.everydaythings.treadle.schema.SchemaAxis
import dev.everydaythings.treadle.schema.SchemaDefinition
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.schema.SchemaVersion
import dev.everydaythings.treadle.schema.UnknownNote
import dev.everydaythings.treadle.syntax.COLOR_TAG
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.Lexer
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.Parser
import dev.everydaythings.treadle.syntax.Token
import dev.everydaythings.treadle.syntax.TokenKind
import dev.everydaythings.treadle.syntax.TokenValue
import dev.everydaythings.treadle.syntax.nfc
import dev.everydaythings.treadle.syntax.patternRefusals
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TaggedValue
import dev.everydaythings.treadle.value.Value
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** The standard library's fragments, in load order, for a host that loads them itself (SPEC §12.5). */
@JvmField
public val STANDARD_LIBRARY: List<Fragment> = StandardLibrary.fragments

/** This implementation's version. */
public const val VERSION: String = Build.VERSION

/** The version of the treadle language this implements. */
public const val LANGUAGE_VERSION: String = Build.LANGUAGE_VERSION

/** Load a bundle (SPEC §3.6): [fragments], in order, as one value, behind the standard library as [LoadOptions.standardLibrary] says. */
@JvmOverloads
@Throws(IOException::class, InterruptedException::class)
public fun load(fragments: List<Fragment>, options: LoadOptions = LoadOptions()): Evaluation {
    requireHostTags(options.tags)
    val host = HostCalls(options.imports)
    var loader: Loader? = null
    return withinHostStack(
        attempt = { Loader(fragments, options, host).also { loader = it }.load() },
        isPartial = { it.cutShort },
        overflowed = { (loader ?: Loader(fragments, options, host)).overflowed() },
    )
}

/** One fragment's syntax tree; [Document.errors] holds its syntax errors and its whole patterns' refusals, in the order of their places. */
@UnstableTreadleApi
@JvmOverloads
public fun parse(fragment: Fragment, options: ParseOptions = ParseOptions()): Document {
    var cutShort = false
    return withinHostStack(
        attempt = {
            val errors = Errors()
            val reading = Parser.read(fragment, errors, options.budgets)
            cutShort = reading.cutShort
            // A pattern's refusal is the load's where it reads the pattern; a parse says it of every pattern written whole (SPEC §8.2).
            reading.document.copy(errors = inPlaceOrder(errors.all + patternRefusals(reading.document, options.budgets)))
        },
        isPartial = { cutShort },
        overflowed = {
            val whole = Span(fragment, 0, fragment.source.length)
            Document(emptyList(), whole, listOf(nestedTooDeep("this text", whole)))
        },
    )
}

/** One fragment's tokens, as the parser reads them; past this host's stack, one refused token saying so, and the end. */
@UnstableTreadleApi
public fun lex(fragment: Fragment): List<Token> = withinHostStack(
    { Lexer(fragment).lex().tokens },
    overflowed = {
        val whole = Span(fragment, 0, fragment.source.length)
        val refused = Token(TokenKind.REFUSED, whole, null, TokenValue.Refused(nestedTooDeep("this text", whole)))
        listOf(refused, Token(TokenKind.END, Span(fragment, whole.end, whole.end), ""))
    },
)

/** Plain JVM data as a treadle value (SPEC §12.6), held to [budgets]' `numberBits` and `depth`: how a host hands over an answer. */
@JvmOverloads
public fun fromHost(data: Any?, budgets: Budgets = Budgets.DEFAULT): Value =
    withinHostStack({ Importer(budgets = budgets).convert(data) }, overflowed = { Bottom(nestedTooDeep("the host's value")) })

/** The value as plain JVM data (SPEC §12.1): maps, lists, strings, numbers, booleans, null; [ExportOptions.OMIT] where none crosses. */
@JvmOverloads
public fun Value.toHost(options: ExportOptions = ExportOptions()): Any? {
    val answers = HostAnswers()
    return withinHostStack({ exported(this, options, answers) }, overflowed = { ExportOptions.OMIT })
}

/** The instant [epochMillis] milliseconds from the POSIX epoch, or ⊥ past an instant's range (SPEC §8.3). */
public fun instant(epochMillis: Long): Value = InstantValue.of(epochMillis, Span.SYNTHETIC, "the host's instant, $epochMillis ms,")

/** The colour [text] writes, as a colour's payload does, `#f28c00`, or ⊥ where it writes none (SPEC §8.4, §12.6). */
public fun color(text: String): Value = canonicalColor(text)?.let { TaggedValue(COLOR_TAG, it) }
    ?: Bottom.of(ErrorCode.TYPE_MISMATCH, Span.SYNTHETIC, "the host's text ${stringText(text)} is not a colour — $COLOR_HINT")

/** The value of the host's own [tag] whose canonical text is [text], as its parser gives it, or ⊥ where no host's tag has that name (SPEC §8.1, §12.6). */
public fun tagged(tag: String, text: String): Value = if (isHostTagName(tag)) {
    TaggedValue(tag, text)
} else {
    Bottom.of(ErrorCode.TYPE_MISMATCH, Span.SYNTHETIC, "${stringText(tag)} cannot be a host's tag — $HOST_TAG_RULE")
}

/** [numerator]/[denominator] as an exact number in lowest terms; ⊥ for a zero [denominator] or past the number budget (SPEC §12.6). */
public fun exact(numerator: BigInteger, denominator: BigInteger): Value =
    if (denominator.signum() == 0) DIVISION_BY_ZERO.bottomAt(Span.SYNTHETIC) else fromHost(Ratio.of(numerator, denominator))

/** [value] for a reader of [tag], then of [lastResort], where it is localized; else as it is; null where no key fits (SPEC §6.4). */
@JvmOverloads
public fun resolveLocalized(value: Value, tag: String, lastResort: String? = null): Value? =
    Locales.resolveLocalized(value, tag, lastResort)

/** The text [value] holds for a reader of [tag], then of [lastResort]; a string serves every reader; null for no text (SPEC §6.4). */
@JvmOverloads
public fun resolveText(value: Value, tag: String, lastResort: String? = null): String? = Locales.resolveText(value, tag, lastResort)

/** The locales [value] is written in, where it is localized; none for any other value (SPEC §6.3). */
public fun localeTags(value: Value): List<String> = Locales.localeTags(value)

/** The schema check (SPEC §12.4): one `schema-mismatch` error, or none; `budget-depth` past this host's stack. */
public fun checkSchema(evaluation: Evaluation, expected: SchemaVersion): List<TreadleError> = evaluation.asked {
    withinHostStack({ schemaMismatches(evaluation.root, expected) }, overflowed = { listOf(nestedTooDeep("the bundle")) })
}

/** Whether [path] names a fragment file: its name ends in `.treadle`, exactly (SPEC §2.7). */
public fun isFragment(path: String): Boolean = path.endsWith(".treadle")

/** The fragment name of the file at [path] under [root]: `locale/es.treadle` is `locale/es` (SPEC §2.7). */
@JvmOverloads
public fun fragmentName(path: String, root: String = ""): String {
    val parts = pathParts(within(path.replace('\\', '/'), root.replace('\\', '/').trimEnd('/')))
    val stem = parts.lastOrNull().orEmpty().removeSuffix(".treadle")
    val directory = parts.dropLast(1).lastOrNull()
    return nfc(if (directory == null) stem else "$directory/$stem")
}

/** [path] from [root] on, where it lies under it; any path under no root. */
private fun within(path: String, root: String): String = when {
    root.isEmpty() -> path
    path == root -> ""
    path.startsWith("$root/") -> path.substring(root.length + 1)
    else -> path
}

/** [fragments] in the order a bundle loads them: by name, as UTF-16 code units compare, then by path, `\` read as `/` (SPEC §2.7). */
public fun orderFragments(fragments: List<Fragment>): List<Fragment> =
    fragments.sortedWith(compareBy<Fragment> { it.name }.thenBy(nullsFirst()) { it.path?.replace('\\', '/') })

/** Whether a fragment's root writes `@schema`, malformed or not, which makes its directory a bundle's own (SPEC §2.7). */
public fun writesSchema(source: String): Boolean {
    val fragment = Fragment("", source)
    val reading = withinHostStack<Parser.Reading?>({ Parser.read(fragment, Errors()) }, { it?.cutShort == true }, overflowed = { null })
    return reading?.document?.entries.orEmpty().any { it is Field && it.isAnnotation && (it.key as? NameKey)?.name == "schema" }
}

/**
 * The bundles a tree of files holds, each file's text by its path from the tree's top, and each bundle by its directory, `""` the top's:
 * a file is a fragment of the nearest bundle's own directory above it, else of the top; each bundle's fragments named and in load order (SPEC §2.7).
 */
public fun bundlesIn(files: Map<String, String>): Map<String, List<Fragment>> {
    val fragments = files.map { (path, source) -> pathParts(path).joinToString("/") to source }.filter { (path) -> isFragment(path) }
    val bundleDirectories = fragments.filter { (_, source) -> writesSchema(source) }.mapTo(HashSet()) { (path) -> directoryOf(path) }
    val bundles = fragments.groupBy { (path) -> nearestOf(bundleDirectories, directoryOf(path)) }
    return bundles.toSortedMap().mapValuesTo(LinkedHashMap()) { (directory, files) ->
        orderFragments(files.map { (path, source) -> within(path, directory).let { Fragment(fragmentName(it), source, path = it) } })
    }
}

/** Every fragment file under [directory] but those of a bundle of their own, named, read as UTF-8 and in load order, two of one name by their paths (SPEC §2.7). */
@Throws(IOException::class)
public fun readBundle(directory: Path): List<Fragment> {
    val files = Files.walk(directory).use { paths ->
        paths.filter { it.isRegularFile() && isFragment(it.toString()) }
            .map { directory.relativize(it).toString() }
            .toList()
    }
    return bundlesIn(files.associateWith { directory.resolve(it).readText(Charsets.UTF_8) })[""].orEmpty()
}

/** The steps of [path], `\` read as `/`, with no empty step and no `.`. */
private fun pathParts(path: String): List<String> = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }

/** The directory that holds the file at [path], `""` at the top. */
private fun directoryOf(path: String): String = path.substringBeforeLast('/', "")

/** The nearest of [directories] from [directory] up, [directory] included; the top where none is. */
private fun nearestOf(directories: Set<String>, directory: String): String =
    generateSequence(directory) { at -> if (at.isEmpty()) null else directoryOf(at) }.firstOrNull { it in directories } ?: ""

/** Each definition the bundle holds, the root's and each one written inside a container, once, by its path, `#recipe` or `menu.#course`,
 * as data (SPEC §12.3); none for a load a budget stopped. */
public fun describeDefinitions(evaluation: Evaluation): Map<String, SchemaDefinition> = withinHostStack(
    { reflectDefinitions(evaluation.definitionsHeld, evaluation.budgets.steps, evaluation.definitionsRead) },
    overflowed = { emptyMap() },
)

/** Each oracle's contract, by the name it declares (SPEC §12.3, §10.3); none for a load a budget stopped. */
public fun describeContracts(evaluation: Evaluation): Map<String, SchemaType> = evaluation.asked {
    withinHostStack(
        {
            reflectContracts(
                evaluation.declarations.contracts,
                evaluation.shapes,
                evaluation.contractShapes,
                evaluation.budgets.steps,
                evaluation.definitionsRead,
            )
        },
        overflowed = { emptyMap() },
    )
}

/** Every axis, in declaration order, which for facets is nesting order (SPEC §12.3, §6.4); none for a load a budget stopped. */
public fun describeAxes(evaluation: Evaluation): List<SchemaAxis> = evaluation.asked {
    withinHostStack({ reflectAxes(evaluation.declarations) }, overflowed = { emptyList() })
}

/** One value's shape, described as a definition's fields are; a definition of [evaluation]'s, where it is one, by its path. */
@JvmOverloads
public fun describeType(value: Value, evaluation: Evaluation? = null): SchemaType = withinHostStack(
    {
        reflectType(
            value,
            evaluation?.shapes.orEmpty(),
            (evaluation?.budgets ?: Budgets.DEFAULT).steps,
            evaluation?.definitionsRead.orEmpty(),
        )
    },
    overflowed = { SchemaType.Unknown(UnknownNote.ERROR) },
)

/** A struct's or a sequence's own annotations, or, given [field], what describes that field of it (SPEC §4.4); null where none. */
@JvmOverloads
public fun annotationsOf(value: Value, field: String? = null): StructValue? =
    withinHostStack({ annotations(value, field) }, overflowed = { null })

/** What the definition at [path], `#recipe` or `menu.#course`, says of itself (SPEC §4.4), whatever its value is; null where it says nothing,
 * or a budget stopped the load. */
public fun annotationsOf(evaluation: Evaluation, path: String): StructValue? = withinHostStack(
    { evaluation.definitionsHeld[path]?.let(::definitionAnnotations) },
    overflowed = { null },
)

/** [path] from the root, each step a field's name or a list item's index, as an error writes it: `steps[2].time`, `label."en-us"`. */
public fun pathText(path: List<Any>): String =
    path.fold("") { written, step -> if (step is Int) itemPath(written, step) else pathJoin(written, step.toString()) }

/** The definitions a struct was written against, each by its path, in the meet's order (SPEC §4.5); empty for anything else. */
public fun provenanceOf(value: Value): List<String> = provenance(value)

/** [value] with every default taken (SPEC §3.4), at every depth of what has been read. */
public fun takeDefaults(value: Value): Value =
    withinHostStack({ defaultsTaken(value) }, overflowed = { Bottom(nestedTooDeep("this value")) })
