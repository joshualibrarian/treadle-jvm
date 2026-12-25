package dev.everydaythings.treadle

import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.QuantityValue
import java.math.BigInteger

/** How [load] reads a bundle. */
public class LoadOptions(
    /** The budgets of SPEC §11. */
    public val budgets: Budgets = Budgets.DEFAULT,
    /** The oracles answered at load, plain data read as [fromHost] reads it, a `Lazy` or `Supplier` on the calling thread (SPEC §10.2). */
    public val constants: Map<String, Any?> = emptyMap(),
    /** Where `use name` finds that bundle's fragments (SPEC §2.8); with none, every `use` is unresolved. */
    public val imports: ImportResolver? = null,
    /** This bundle's own name, so that a `use` of itself is refused. */
    public val bundleName: String? = null,
    /** Declarations the host adds to the bundle's own: its axes and oracles' contracts, read from another load. */
    public val declarations: Declarations? = null,
    /** False to load the fragments without the standard library in front; fragments that are the library have none (SPEC §12.5). */
    public val standardLibrary: Boolean = true,
    /** Asked now and then whether to go on, where the host may cancel a load it no longer needs. */
    public val cancellation: LoadCancellation? = null,
    /** The host's own tags, each by its name, with its parser, which the load's runs read too (SPEC §8.1). */
    public val tags: Map<String, TagParser> = emptyMap(),
) {
    /** These options with [budgets]. */
    public fun withBudgets(budgets: Budgets): LoadOptions = copy(budgets = budgets)

    /** These options with [constants]. */
    public fun withConstants(constants: Map<String, Any?>): LoadOptions = copy(constants = constants)

    /** These options with [imports]. */
    public fun withImports(imports: ImportResolver?): LoadOptions = copy(imports = imports)

    /** These options with [bundleName]. */
    public fun withBundleName(bundleName: String?): LoadOptions = copy(bundleName = bundleName)

    /** These options with [declarations]. */
    public fun withDeclarations(declarations: Declarations?): LoadOptions = copy(declarations = declarations)

    /** These options with [standardLibrary]. */
    public fun withStandardLibrary(standardLibrary: Boolean): LoadOptions = copy(standardLibrary = standardLibrary)

    /** These options with [cancellation]. */
    public fun withCancellation(cancellation: LoadCancellation?): LoadOptions = copy(cancellation = cancellation)

    /** These options with [tags]. */
    public fun withTags(tags: Map<String, TagParser>): LoadOptions = copy(tags = tags)

    private fun copy(
        budgets: Budgets = this.budgets,
        constants: Map<String, Any?> = this.constants,
        imports: ImportResolver? = this.imports,
        bundleName: String? = this.bundleName,
        declarations: Declarations? = this.declarations,
        standardLibrary: Boolean = this.standardLibrary,
        cancellation: LoadCancellation? = this.cancellation,
        tags: Map<String, TagParser> = this.tags,
    ): LoadOptions = LoadOptions(budgets, constants, imports, bundleName, declarations, standardLibrary, cancellation, tags)

    override fun toString(): String =
        "LoadOptions(budgets=$budgets, constants=${constants.keys}, imports=${imports != null}, bundleName=$bundleName, " +
            "declarations=${declarations != null}, standardLibrary=$standardLibrary, cancellation=${cancellation != null}, tags=${tags.keys})"
}

/** A host's tag's parser: the canonical text of the value [payload] writes, or null where it is no payload of the tag (SPEC §8.1). */
public fun interface TagParser {
    public fun parse(payload: String): String?
}

/** How [parse] reads a fragment. */
@UnstableTreadleApi
public class ParseOptions(
    /** The budgets of SPEC §11; a parse reads `depth`. */
    public val budgets: Budgets = Budgets.DEFAULT,
) {
    /** These options with [budgets]. */
    public fun withBudgets(budgets: Budgets): ParseOptions = ParseOptions(budgets)

    override fun toString(): String = "ParseOptions(budgets=$budgets)"
}

/** How a [Run] evaluates. */
public class RunOptions(
    /** The run's budgets (SPEC §11); null for the load's. */
    public val budgets: Budgets? = null,
) {
    /** These options with [budgets]. */
    public fun withBudgets(budgets: Budgets?): RunOptions = RunOptions(budgets)

    override fun toString(): String = "RunOptions(budgets=$budgets)"
}

/** How [toHost] writes what has no single JVM form, through a function of the host's where one is given, on its thread (SPEC §12.1). */
public class ExportOptions(
    /** An exact number; by default a [Long], a [BigInteger] or `"n/d"`. */
    public val exact: ExactExport? = null,
    /** An instant; by default its POSIX milliseconds. */
    public val instant: InstantExport? = null,
    /** A quantity; by default `{value, unit}`. */
    public val quantity: QuantityExport? = null,
    /** A sequence; by default an insertion-ordered [Map]. */
    public val sequence: SequenceExport? = null,
    /** A formula, which has no value until a run; by default [OMIT]. */
    public val formula: FormulaExport? = null,
    /** Where given, each struct's and sequence's annotations are written under this key. */
    public val annotationsUnder: String? = null,
) {
    /** These options with [exact]. */
    public fun withExact(exact: ExactExport?): ExportOptions = copy(exact = exact)

    /** These options with [instant]. */
    public fun withInstant(instant: InstantExport?): ExportOptions = copy(instant = instant)

    /** These options with [quantity]. */
    public fun withQuantity(quantity: QuantityExport?): ExportOptions = copy(quantity = quantity)

    /** These options with [sequence]. */
    public fun withSequence(sequence: SequenceExport?): ExportOptions = copy(sequence = sequence)

    /** These options with [formula]. */
    public fun withFormula(formula: FormulaExport?): ExportOptions = copy(formula = formula)

    /** These options with [annotationsUnder]. */
    public fun withAnnotationsUnder(annotationsUnder: String?): ExportOptions = copy(annotationsUnder = annotationsUnder)

    private fun copy(
        exact: ExactExport? = this.exact,
        instant: InstantExport? = this.instant,
        quantity: QuantityExport? = this.quantity,
        sequence: SequenceExport? = this.sequence,
        formula: FormulaExport? = this.formula,
        annotationsUnder: String? = this.annotationsUnder,
    ): ExportOptions = ExportOptions(exact, instant, quantity, sequence, formula, annotationsUnder)

    override fun toString(): String =
        "ExportOptions(exact=${exact != null}, instant=${instant != null}, quantity=${quantity != null}, sequence=${sequence != null}, " +
            "formula=${formula != null}, annotationsUnder=$annotationsUnder)"

    public companion object {
        /** What a host function returns for a part that does not cross; distinct from a treadle `null`. */
        @JvmField
        public val OMIT: Any = object {
            override fun toString(): String = "<omitted>"
        }
    }
}

/** An exact number as the host takes it, given its reduced numerator and denominator. */
public fun interface ExactExport {
    public fun export(numerator: BigInteger, denominator: BigInteger): Any?
}

/** An instant as the host takes it, given its POSIX milliseconds. */
public fun interface InstantExport {
    public fun export(epochMillis: Long): Any?
}

/** A quantity as the host takes it, given it and each of its units' power, `{km=1, h=-1}`. */
public fun interface QuantityExport {
    public fun export(quantity: QuantityValue, powers: Map<String, Int>): Any?
}

/** A sequence as the host takes it, given its fields in order. */
public fun interface SequenceExport {
    public fun export(entries: List<Map.Entry<String, Any?>>): Any?
}

/** A formula as the host takes it, which has no value until a run. */
public fun interface FormulaExport {
    public fun export(formula: FormulaValue): Any?
}
