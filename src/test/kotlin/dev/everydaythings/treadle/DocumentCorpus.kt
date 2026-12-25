package dev.everydaythings.treadle

import dev.everydaythings.treadle.TagParser
import dev.everydaythings.treadle.eval.Moment
import dev.everydaythings.treadle.eval.canonicalText
import dev.everydaythings.treadle.schema.SchemaAxis
import dev.everydaythings.treadle.schema.SchemaDefinition
import dev.everydaythings.treadle.schema.SchemaKeyRule
import dev.everydaythings.treadle.schema.SchemaShape
import dev.everydaythings.treadle.schema.SchemaType
import dev.everydaythings.treadle.schema.SchemaUnit
import dev.everydaythings.treadle.schema.SchemaVersion
import dev.everydaythings.treadle.syntax.COLOR_TAG
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FunctionValue
import dev.everydaythings.treadle.value.InstantValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.MeasureValue
import dev.everydaythings.treadle.value.PatternValue
import dev.everydaythings.treadle.value.PrimitiveType
import dev.everydaythings.treadle.value.QuantityValue
import dev.everydaythings.treadle.value.RangeValue
import dev.everydaythings.treadle.value.SequenceValue
import dev.everydaythings.treadle.value.StringValue
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.TagTypeValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.TypeValue
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.WaitsForRun
import dev.everydaythings.treadle.value.matches
import java.io.File
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant

/** Reads, runs and compares a conformance case in the conformance suite's own terms (conformance/README.md). */
internal object DocumentCorpus {
    class Case(
        val name: String,
        val directory: File,
        val fragments: List<Fragment>,
        val options: LoadOptions,
        /** The host's constants as the conformance suite writes them, handed over by [handedOver]. */
        val constants: Json.Obj?,
        val runs: List<RunCase>,
        /** The host's schema id and version, for the schema check (SPEC §12.4). */
        val schema: SchemaVersion?,
        /** The names the case asks to reflect, under each part (SPEC §12.3); null when it asks for none. */
        val reflect: Json.Obj?,
    )

    /** A run of a case's bundle: the oracles' answers and what the bundle comes to, or the [call] the host makes with its [arguments]. */
    class RunCase(val answers: Json.Obj, val expected: CaseOutcome, val call: List<String>? = null, val arguments: List<Json> = emptyList())

    /** A load's or a run's export, absent where nothing crosses, and its errors and reflection. */
    data class CaseOutcome(val value: Json?, val errors: List<Recorded>, val reflect: Json? = null) {
        override fun toString(): String =
            "value=${value ?: "—"} errors=${errors.joinToString(prefix = "[", postfix = "]")}" + (reflect?.let { " reflect=$it" } ?: "")
    }

    /** An error by its normative part: its code and the path of its field, or for an error in a source text its fragment, or neither (SPEC §12.2). */
    data class Recorded(val code: String, val path: String? = null, val fragment: String? = null) {
        override fun toString(): String = code + (path?.let { " at ${stringText(it)}" } ?: fragment?.let { " in $it" } ?: "")
    }

    /** Every case of the conformance suite, named by its path below [root] (conformance/README.md). */
    fun cases(root: File = File(conformanceDir(), "documents")): List<Case> =
        caseDirectories(root).map { readCase(it, it.relativeTo(root).invariantSeparatorsPath.ifEmpty { root.name }) }

    /** A case is a directory holding `expected.json` or a fragment; inside it, only a bundle's own directory is another case (SPEC §2.7). */
    private fun caseDirectories(directory: File): List<File> {
        val entries = directory.listFiles().orEmpty()
        if (entries.any { it.isFile && (it.name == "expected.json" || isFragment(it.name)) }) {
            val fragmentFiles = directory.walk().filter { it.isFile && isFragment(it.name) }
            val nested = bundlesIn(fragmentFiles.associate { it.relativeTo(directory).invariantSeparatorsPath to it.readText() }).keys - ""
            return listOf(directory) + nested.map { File(directory, it) }
        }
        return entries.filter { it.isDirectory }.sortedBy { it.name }.flatMap(::caseDirectories)
    }

    private fun readCase(directory: File, name: String): Case {
        // Read as a host reads a directory (SPEC §2.7), so the conformance suite judges that too.
        val fragments = readBundle(directory.toPath())
        val file = File(directory, "options.json")
        val options = if (file.isFile) Json.parseObject(file.readText()) else null
        val schema = options?.obj("schema")?.let { schema ->
            SchemaVersion(requiredText(schema.string("id")), requiredNumber(schema.number("version")).longValueExact())
        }
        return Case(
            name = name,
            directory = directory,
            fragments = fragments,
            options = loadOptions(options, directory),
            constants = options?.obj("constants"),
            runs = readRuns(options),
            schema = schema,
            reflect = options?.obj("reflect")?.also { check(it.fields.isNotEmpty()) { "options.json: reflect asks for nothing" } },
        )
    }

    private fun readRuns(options: Json.Obj?): List<RunCase> = options?.objects("runs").orEmpty().map { run ->
        RunCase(
            run.obj("answers") ?: Json.Obj(emptyList()),
            CaseOutcome(run["value"], errorsOf(run.objects("errors"))),
            run.strings("call"),
            run.array("with").orEmpty(),
        )
    }

    private fun loadOptions(options: Json.Obj?, directory: File): LoadOptions {
        if (options == null) return LoadOptions()
        val budgets = options.obj("budgets")?.numbers().orEmpty().fold(Budgets.DEFAULT) { budgets, (key, number) ->
            when (key) {
                "steps" -> budgets.withSteps(number.toLong())
                "stringLength" -> budgets.withStringLength(number.toInt())
                "depth" -> budgets.withDepth(number.toInt())
                "fields" -> budgets.withFields(number.toInt())
                "patternSteps" -> budgets.withPatternSteps(number.toLong())
                "patternProgram" -> budgets.withPatternProgram(number.toInt())
                "numberBits" -> budgets.withNumberBits(number.toInt())
                else -> error("options.json: no budget named $key")
            }
        }
        // Each bundle a `use` may bring in, from the directory in the case that holds it (SPEC §2.8).
        val imports = options.obj("imports")?.let { named ->
            ImportResolver { name -> named.string(name)?.let { readBundle(File(directory, it).toPath()) } }
        }
        // Each of the host's tags, its parser reading the payloads its table lists, and none other (SPEC §8.1).
        val tags = options.obj("tags")?.fields?.associate { (tag, table) -> tag to TagParser { (table as Json.Obj).string(it) } }.orEmpty()
        return LoadOptions(budgets = budgets, bundleName = options.string("self"), imports = imports, tags = tags)
    }

    fun expectedOf(case: Case): CaseOutcome {
        val expected = Json.parseObject(File(case.directory, "expected.json").readText())
        return CaseOutcome(expected["value"], errorsOf(expected.objects("errors")), expected["reflect"])
    }

    /** The errors a case records, which it lists in the conformance suite's order (conformance/README.md). */
    private fun errorsOf(errors: List<Json.Obj>?): List<Recorded> {
        val recorded = errors.orEmpty().map { error ->
            val stated = error.fields.map { it.first }
            check(stated.all { it in RECORDED_KEYS }) { "an error states its code and its path or fragment, not $stated" }
            check(error["path"] == null || error["fragment"] == null) { "an error states a path or a fragment, not both" }
            Recorded(requiredText(error.string("code")), error.string("path"), error.string("fragment"))
        }
        check(recorded == recorded.sortedWith(inCorpusOrder)) {
            "the case lists its errors out of the conformance suite's order: $recorded"
        }
        return recorded
    }

    private val RECORDED_KEYS = setOf("code", "path", "fragment")

    private fun requiredText(text: String?): String = checkNotNull(text) { "the case leaves out a string it needs" }

    private fun requiredNumber(number: BigDecimal?): BigDecimal = checkNotNull(number) { "the case leaves out a number it needs" }

    /** Where [case] disagrees with the conformance suite, at load and at each run, as what it expects and what treadle-jvm gives. */
    fun disagreements(case: Case): List<Pair<String, String>> {
        val loaded = loadCase(case)
        val atLoad = loadOutcome(case, loaded)
        val expected = expectedOf(case)
        val found = arrayListOf<Pair<String, String>>()
        if (!agrees(atLoad, expected)) found += expected.toString() to atLoad.toString()
        for ((index, run) in runOutcomes(case, loaded).withIndex()) {
            val wanted = case.runs[index].expected
            if (!agrees(run, wanted)) found += "run ${index + 1}: $wanted" to "run ${index + 1}: $run"
        }
        return found
    }

    /** A case expecting a budget exhausted during evaluation, with no path or fragment, is judged by it alone (SPEC §11, §13). */
    private fun agrees(actual: CaseOutcome, expected: CaseOutcome): Boolean {
        val budget = expected.errors.filter { it.path == null && it.fragment == null && ErrorCode.fromText(it.code)?.isBudget == true }
        if (budget.isNotEmpty()) return budget.all { it in actual.errors }
        // Beside errors, a case's value is normative where it states one (SPEC §13).
        val valueAgrees = actual.value == expected.value || expected.value == null && expected.errors.isNotEmpty()
        return valueAgrees && actual.reflect == expected.reflect && actual.errors == expected.errors
    }

    /** The case's bundle, loaded as the conformance suite has a host load it. */
    fun loadCase(case: Case): Evaluation = loadWithConstants(case.fragments, case.constants, case.options)

    /** [fragments] with [constants] as the conformance suite writes them; a first load without them reads the contracts they are handed over by. */
    fun loadWithConstants(fragments: List<Fragment>, constants: Json.Obj?, options: LoadOptions = LoadOptions()): Evaluation {
        constants ?: return load(fragments, options)
        val contracts = load(fragments, options)
        val handed = constants.fields.associate { (key, value) ->
            key to handedOver(value, contracts.declarations.contracts[key], contracts)
        }
        return load(fragments, options.withConstants(handed))
    }

    /** What the case's load comes to: its export and its errors, the schema check's among them by code alone, and the reflection it asks for. */
    private fun loadOutcome(case: Case, loaded: Evaluation): CaseOutcome = CaseOutcome(
        exportOf(loaded.root),
        (loaded.verify().map(::stated) + case.schema?.let { checkSchema(loaded, it) }.orEmpty().map { Recorded(it.code.text) })
            .sortedWith(inCorpusOrder),
        case.reflect?.let { reflected(it, loaded) },
    )

    /** What each of the case's runs comes to, the oracles answering as the run says (SPEC §10.4). */
    private fun runOutcomes(case: Case, loaded: Evaluation): List<CaseOutcome> = case.runs.map { run ->
        val answers = run.answers.fields.associate { (key, value) -> key to handedOver(value, loaded.declarations.contracts[key], loaded) }
        val call = run.call ?: return@map runOutcome(loaded, answers)
        // With no contract to read them by, a number written with a fraction or an exponent is a float, and any other exact (SPEC §13).
        val result = Run(loaded, answers).call(valueAt(loaded.root, call), run.arguments.map { handedOver(it, null, loaded) })
        CaseOutcome(exportOf(result.value), result.errors.map(::stated).sortedWith(inCorpusOrder))
    }

    /** The bundle's export with every formula evaluated on [answers], on the run's one budget (SPEC §11). */
    private fun runOutcome(evaluation: Evaluation, answers: Map<String, Any?>): CaseOutcome {
        val run = Run(evaluation, answers)
        // A formula the run cannot value is left out, as the export leaves out what has no datum (SPEC §12.1).
        val value = evaluation.toHost(
            ExportOptions(formula = { formula ->
                run.evaluate(formula).value.toHost()
            }),
        )
        // Not deduplicated: a run says each error once, so one said twice is a disagreement to see; after a ⊥ load, no value.
        return CaseOutcome(value?.let(Json::of), run.errors.map(::stated).sortedWith(inCorpusOrder))
    }

    /** What [value] exports to, absent where nothing crosses (conformance/README.md). */
    private fun exportOf(value: Value): Json? = value.toHost().takeIf { it !== ExportOptions.OMIT }?.let(Json::of)

    /** The value at [path] from [root], a field at each step. */
    private fun valueAt(root: Value, path: List<String>): Value = path.fold(root) { value, key ->
        (value as? KeyedValue)?.fields?.get(key)?.value ?: error("the case calls ${path.joinToString(".")}, and the bundle has no $key")
    }

    /** An error by its normative part: its code and its path, else the fragment of the source text it is in, else neither (SPEC §12.2). */
    private fun stated(error: TreadleError): Recorded =
        error.path?.let { Recorded(error.code.text, path = it) } ?: Recorded(error.code.text, fragment = error.span.placeName)

    /** The conformance suite's order: by path, then fragment, then code, an absent one first, text by UTF-16 code unit. */
    private val inCorpusOrder: Comparator<Recorded> =
        compareBy<Recorded, String?>(nullsFirst()) { it.path }.thenBy(nullsFirst()) { it.fragment }.thenBy { it.code }

    /** A value the conformance suite writes, handed over as its [contract] asks, else by the number convention (conformance/README.md). */
    private fun handedOver(json: Json, contract: Value?, evaluation: Evaluation): Any? {
        val shape = contract?.let(::singleArm)
        if (shape is FunctionValue && json is Json.Arr) return answering(json.items.map { it as Json.Obj }, shape, evaluation)
        return when (json) {
            is Json.Obj -> {
                val unit = json.string("unit")
                val value = json["value"] as? Json.Num
                if (asksForQuantity(shape) && unit != null && value != null) {
                    quantity(evaluation, value, unit)
                } else {
                    json.fields.associateTo(LinkedHashMap()) { (key, field) -> key to handedOver(field, part(shape, key), evaluation) }
                }
            }
            is Json.Arr -> json.items.mapIndexed { index, item -> handedOver(item, item(shape, index), evaluation) }
            is Json.Str -> handedText(json.value, shape, evaluation)
            is Json.Bool -> json.value
            is Json.Num -> handedNumber(json, shape)
            Json.Null -> null
        }
    }

    /** A string where its contract asks for a tag's values, admitting no string, is the value it writes, read as a payload of the first of
     * those tags it is one of; refused, as a colour, where it is none (SPEC §13). */
    private fun handedText(text: String, shape: Value?, evaluation: Evaluation): Any {
        val hostTags = evaluation.evaluator.world.tags
        val tags = buildList {
            asks(shape) {
                if (it is TypeValue && it.type == PrimitiveType.COLOR) add(COLOR_TAG)
                if (it is TagTypeValue && it.tag in hostTags) add(it.tag)
                false
            }
        }
        if (tags.isEmpty() || admitsText(shape)) return text
        for (tag in tags) {
            val canonical = canonicalText(tag, text, hostTags) ?: continue
            return if (tag == COLOR_TAG) color(canonical) else tagged(tag, canonical)
        }
        return if (COLOR_TAG in tags) color(text) else text
    }

    /** A JSON number as the host hands it over: a float where only `#float` is admitted, an instant where no number is (SPEC §12.6). */
    private fun handedNumber(json: Json.Num, shape: Value?): Any {
        val number = json.value
        val admitsExact = admits(shape, PrimitiveType.INT) || admits(shape, PrimitiveType.RATIONAL)
        return when {
            admits(shape, PrimitiveType.FLOAT) && !admitsExact -> asDouble(number)
            admits(shape, PrimitiveType.INSTANT) && !admitsExact ->
                // A host value with no treadle meaning is ⊥ (SPEC §12.6): an instant is whole milliseconds.
                if (number.stripTrailingZeros().scale() <= 0) {
                    instant(number.toBigIntegerExact().toLong())
                } else {
                    Bottom.of(
                        ErrorCode.TYPE_MISMATCH,
                        Span.SYNTHETIC,
                        "the host's instant, ${number.toPlainString()} ms, is not a whole number of milliseconds",
                    )
                }
            else -> exactOrFloat(json)
        }
    }

    /** The function a [contract] declares, answered by its call table (conformance/README.md): no row, or a `fails` row, fails a call. */
    private fun answering(calls: List<Json.Obj>, contract: FunctionValue, evaluation: Evaluation): HostFunction {
        // Each call is answered by the first row no call has taken whose arguments are the call's, written as `value` writes them.
        val taken = BooleanArray(calls.size)
        return HostFunction { arguments ->
            val written = canonical(Json.of(arguments.map(::asWritten)))
            val row =
                calls.indices.firstOrNull { !taken[it] && calls[it]["with"]?.let(::canonical) == written }
                    ?: error("no call answers $written")
            taken[row] = true
            calls[row].string("fails")?.let { error(it) }
            handedOver(
                checkNotNull(calls[row]["answer"]) { "a call's row gives no answer" },
                shapeOf(contract, arguments, evaluation),
                evaluation,
            )
        }
    }

    /** The shape [contract]'s body gives [arguments], read apart from the load or run that asks; none where it reads an oracle. */
    private fun shapeOf(contract: FunctionValue, arguments: List<Any?>, evaluation: Evaluation): Value? {
        val bindings = contract.parameters.zip(arguments).associate { (parameter, argument) -> parameter to Thunk.of(fromHost(argument)) }
        val evaluator = evaluation.evaluator
        return try {
            evaluator.within(Moment(Budget(), Errors())) {
                evaluator.evaluate(contract.body, contract.scope.child(bindings), contract.role)
            }
        } catch (_: WaitsForRun) {
            null
        }
    }

    /** An argument as `value` writes it: an instant as its POSIX milliseconds. */
    private fun asWritten(argument: Any?): Any? = when (argument) {
        is Instant -> argument.toEpochMilli()
        is Map<*, *> -> argument.entries.associate { (key, value) -> key.toString() to asWritten(value) }
        is List<*> -> argument.map(::asWritten)
        else -> argument
    }

    /** [json] with each object's keys in order, so two values are equal exactly when their JSON is. */
    private fun canonical(json: Json): Json = when (json) {
        is Json.Obj -> Json.Obj(json.fields.map { (key, value) -> key to canonical(value) }.sortedBy { it.first })
        is Json.Arr -> Json.Arr(json.items.map(::canonical))
        else -> json
    }

    /** The double nearest a JSON number's text, infinity past the largest (SPEC §13). */
    private fun asDouble(number: BigDecimal): Double = number.toString().toDouble()

    /** A JSON number as SPEC §13 hands one over: written with a fraction or an exponent a float, the double nearest it, else exact. */
    private fun exactOrFloat(json: Json.Num): Any = if (json.isWrittenAsFloat) asDouble(json.value) else json.value.toBigIntegerExact()

    /** A quantity as SPEC §13 hands one over, its number read as [exactOrFloat] reads one. */
    private fun quantity(evaluation: Evaluation, number: Json.Num, unit: String): Value = when (val read = exactOrFloat(number)) {
        is BigInteger -> evaluation.quantity(read, unit)
        else -> evaluation.quantity(read as Double, unit)
    }

    private fun singleArm(value: Value): Value = if (value is DisjunctionValue && value.arms.size == 1) value.arms[0].value else value

    private fun asks(shape: Value?, test: (Value) -> Boolean): Boolean = when (shape) {
        null -> false
        is ConjunctionValue -> shape.parts.any { asks(it, test) }
        is DisjunctionValue -> shape.arms.any { asks(it.value, test) }
        else -> test(shape)
    }

    /** A measure's quantities, admitting no struct (SPEC §13). */
    private fun asksForQuantity(shape: Value?): Boolean =
        asks(shape) { it is MeasureValue || it is RangeValue && it.low is QuantityValue } && !asks(shape) { it is StructValue }

    /** A range of instants admits instants, but a range of numbers says nothing of a number's kind. */
    private fun admits(shape: Value?, kind: PrimitiveType): Boolean = asks(shape) {
        it is TypeValue && it.type == kind ||
            it is RangeValue && kind == PrimitiveType.INSTANT && it.low is InstantValue
    }

    private fun admitsText(shape: Value?): Boolean = asks(shape) {
        it is TypeValue && it.type == PrimitiveType.STRING || it is PatternValue || it is StringValue
    }

    private fun part(shape: Value?, key: String): Value? = when (shape) {
        is StructValue -> shape.fields[key]?.value
            ?: shape.keyRules.firstOrNull { it.predicate.matches(key, Budget()) }?.shape
        is SequenceValue -> shape.fields[key]?.value
        // A shape written as several literals asks what each of them asks of the field.
        is ConjunctionValue -> joined(shape.parts.mapNotNull { part(it, key) })
        else -> null
    }

    private fun item(shape: Value?, index: Int): Value? = when (shape) {
        is ListValue -> (shape.itemThunks.getOrNull(index) ?: shape.tailThunk)?.force()
        is ConjunctionValue -> joined(shape.parts.mapNotNull { item(it, index) })
        else -> null
    }

    private fun joined(parts: List<Value>): Value? = if (parts.size > 1) ConjunctionValue(parts) else parts.singleOrNull()

    /** The reflection [asked] names, as SPEC §12.3 owes it to a host rather than in treadle-jvm's own spelling. */
    private fun reflected(asked: Json.Obj, evaluation: Evaluation): Json.Obj = Json.Obj(
        buildList {
            fun names(part: String): List<String>? = asked.strings(part)

            names("axes")?.let { wanted ->
                val axes = describeAxes(evaluation).associateBy { it.name }
                add("axes" to Json.Arr(wanted.map { statedAxis(axes[it] ?: missing(it)) }))
            }
            names("contracts")?.let { wanted ->
                val contracts = describeContracts(evaluation)
                add("contracts" to Json.Obj(wanted.map { it to statedShape(contracts[it] ?: missing(it)) }))
            }
            val definitions by lazy { describeDefinitions(evaluation) }
            names("definitions")?.let { wanted ->
                add("definitions" to Json.Obj(wanted.map { it to statedShape((definitions[it] ?: missing(it)).type) }))
            }
            names("annotations")?.let { wanted ->
                add("annotations" to Json.Obj(wanted.map { it to annotationsStated(definitions[it] ?: missing(it)) }))
            }
        },
    )

    private fun missing(name: String): Nothing = error("the case asks to reflect $name, which the bundle does not declare")

    /** A definition's annotations as the conformance suite states them: as [describeDefinitions] gives them, or `null` where it has none. */
    private fun annotationsStated(definition: SchemaDefinition): Json =
        if (definition.annotations.isEmpty()) Json.Null else Json.of(definition.annotations)

    /** An axis as the conformance suite states it (SPEC §6.1): a measure with its units' sizes, or a facet's keys or pattern. */
    private fun statedAxis(axis: SchemaAxis): Json.Obj = when (axis) {
        is SchemaAxis.Facet -> Json.Obj(
            listOf("axis" to Json.Str(axis.name), "kind" to Json.Str("facet")) +
                (axis.keys?.let { listOf("keys" to Json.Arr(it.map(Json::Str))) } ?: listOf("pattern" to Json.of(axis.pattern))),
        )
        is SchemaAxis.Measure -> Json.Obj(
            listOf(
                "axis" to Json.Str(axis.name),
                "kind" to Json.Str("measure"),
                "dimension" to Json.Obj(axis.dimension.map { (measure, power) -> measure to Json.of(power) }),
                "derived" to Json.Bool(axis.isDerived),
                "base" to Json.of(axis.base),
                "units" to Json.Arr(axis.units.map(::statedUnit)),
            ),
        )
    }

    /** A unit as the conformance suite states it: its kind and size, and a point's zero or a level's decade (SPEC §6.2). */
    private fun statedUnit(unit: SchemaUnit): Json.Obj = Json.Obj(
        buildList {
            add("unit" to Json.Str(unit.name))
            add("kind" to Json.Str(unit.kind.name.lowercase()))
            add("size" to Json.of(unit.size))
            unit.zero?.let { add("zero" to Json.of(it)) }
            unit.decade?.let { add("decade" to Json.Obj(listOf("number" to Json.of(it.number), "unit" to Json.Str(it.unit)))) }
        },
    )

    /** A shape as stated: a struct or sequence by what it declares, a definition it names by path (SPEC §10.3), a union by its arms, an
     * intersection by its parts, anything else by kind. */
    private fun statedShape(type: SchemaType): Json.Obj = when (type) {
        is SchemaType.Reference -> Json.Obj(listOf("names" to Json.Str(type.path)))
        is SchemaType.Struct -> statedContainer("struct", type.shape)
        is SchemaType.Sequence -> statedContainer("sequence", type.shape)
        is SchemaType.Union -> Json.Obj(listOf("kind" to Json.Str("union"), "arms" to Json.Arr(type.arms.map(::statedShape))))
        is SchemaType.All -> Json.Obj(listOf("kind" to Json.Str("all"), "parts" to Json.Arr(type.parts.map(::statedShape))))
        else -> Json.Obj(listOf("kind" to Json.Str(kindOf(type))))
    }

    /** What SPEC §12.3 owes a host of a struct or a sequence, of [kind]. */
    private fun statedContainer(kind: String, shape: SchemaShape): Json.Obj = Json.Obj(
        buildList {
            add("kind" to Json.Str(kind))
            add("fields" to Json.Obj(shape.fields.map { it.name to Json.Str(if (it.isRequired) "required" else "optional") }))
            add("closed" to Json.Bool(shape.isClosed))
            if (shape.keyRules.isNotEmpty()) add("keyRules" to Json.Arr(shape.keyRules.map { rule -> Json.Str(writtenTest(rule)) }))
            if (shape.conditionals.isNotEmpty()) {
                val required = shape.conditionals.map { rule -> rule.whenPresent to Json.Arr(rule.requires.map { Json.Str(it.name) }) }
                add("conditionals" to Json.Obj(required))
            }
            val documented = shape.fields.filter { it.docs.isNotEmpty() }
            if (documented.isNotEmpty()) add("docs" to Json.Obj(documented.map { it.name to Json.Str(it.docs.joinToString("\n")) }))
        },
    )

    /** A key rule's test as written: `_`, `` pattern`p` ``, `` !pattern`p` `` or `(~f)`. */
    private fun writtenTest(rule: SchemaKeyRule): String = when {
        rule.axis != null -> "(~${rule.axis})"
        rule.pattern != null -> "${if (rule.isNegated) "!" else ""}pattern`${rule.pattern}`"
        else -> "_"
    }

    /** A shape's kind in the conformance suite's spelling, which need not be the name of its [SchemaType] case. */
    private fun kindOf(type: SchemaType): String = when (type) {
        is SchemaType.AnyValue -> "any"
        is SchemaType.Scalar -> "scalar"
        is SchemaType.Function -> "function"
        is SchemaType.Tag -> "tag"
        is SchemaType.Literal, is SchemaType.Quantity -> "literal"
        is SchemaType.Range -> "range"
        is SchemaType.Pattern -> "pattern"
        is SchemaType.Measure -> "measure"
        is SchemaType.Key -> "key"
        is SchemaType.Keys -> "keys"
        is SchemaType.Formula -> "formula"
        is SchemaType.ListOf -> "list"
        is SchemaType.Unknown -> "unknown"
        is SchemaType.Reference, is SchemaType.Struct, is SchemaType.Sequence, is SchemaType.Union, is SchemaType.All ->
            error("$type is stated by statedShape")
    }
}
