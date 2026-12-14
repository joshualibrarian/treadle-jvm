package dev.everydaythings.treadle.eval

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Evaluation
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.LoadOptions
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.StandardLibrary
import dev.everydaythings.treadle.definitionPath
import dev.everydaythings.treadle.host.DEVICE
import dev.everydaythings.treadle.host.HostCalls
import dev.everydaythings.treadle.host.HostCheck
import dev.everydaythings.treadle.host.Importer
import dev.everydaythings.treadle.host.WrittenContract
import dev.everydaythings.treadle.host.chargeExport
import dev.everydaythings.treadle.host.deviceAtLoad
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.lattice.Gathered
import dev.everydaythings.treadle.lattice.Meet
import dev.everydaythings.treadle.lattice.within
import dev.everydaythings.treadle.nestedTooDeep
import dev.everydaythings.treadle.oraclePath
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.syntax.AxisEntry
import dev.everydaythings.treadle.syntax.AxisType
import dev.everydaythings.treadle.syntax.Binary
import dev.everydaythings.treadle.syntax.BuiltIn
import dev.everydaythings.treadle.syntax.Call
import dev.everydaythings.treadle.syntax.ContainerLiteral
import dev.everydaythings.treadle.syntax.ContractEntry
import dev.everydaythings.treadle.syntax.DefaultMark
import dev.everydaythings.treadle.syntax.DisjunctionChain
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.EachItem
import dev.everydaythings.treadle.syntax.Entry
import dev.everydaythings.treadle.syntax.Expr
import dev.everydaythings.treadle.syntax.Field
import dev.everydaythings.treadle.syntax.FloatLiteral
import dev.everydaythings.treadle.syntax.FunctionLiteral
import dev.everydaythings.treadle.syntax.GeneratorEntry
import dev.everydaythings.treadle.syntax.Group
import dev.everydaythings.treadle.syntax.Index
import dev.everydaythings.treadle.syntax.IntegerLiteral
import dev.everydaythings.treadle.syntax.Invalid
import dev.everydaythings.treadle.syntax.KeyRuleEntry
import dev.everydaythings.treadle.syntax.ListLiteral
import dev.everydaythings.treadle.syntax.MeetChain
import dev.everydaythings.treadle.syntax.Member
import dev.everydaythings.treadle.syntax.NameKey
import dev.everydaythings.treadle.syntax.OracleRead
import dev.everydaythings.treadle.syntax.ParsedFragment
import dev.everydaythings.treadle.syntax.Parser
import dev.everydaythings.treadle.syntax.QuantityLiteral
import dev.everydaythings.treadle.syntax.Range
import dev.everydaythings.treadle.syntax.Reference
import dev.everydaythings.treadle.syntax.RequirementEntry
import dev.everydaythings.treadle.syntax.StringLiteral
import dev.everydaythings.treadle.syntax.TaggedLiteral
import dev.everydaythings.treadle.syntax.Ternary
import dev.everydaythings.treadle.syntax.Unary
import dev.everydaythings.treadle.syntax.UseEntry
import dev.everydaythings.treadle.syntax.containerEntries
import dev.everydaythings.treadle.syntax.ungrouped
import dev.everydaythings.treadle.value.Axis
import dev.everydaythings.treadle.value.Bottom
import dev.everydaythings.treadle.value.ConjunctionValue
import dev.everydaythings.treadle.value.Declarations
import dev.everydaythings.treadle.value.Definition
import dev.everydaythings.treadle.value.DisjunctionValue
import dev.everydaythings.treadle.value.FormulaValue
import dev.everydaythings.treadle.value.KeyedValue
import dev.everydaythings.treadle.value.ListValue
import dev.everydaythings.treadle.value.Role
import dev.everydaythings.treadle.value.Scope
import dev.everydaythings.treadle.value.StructValue
import dev.everydaythings.treadle.value.Thunk
import dev.everydaythings.treadle.value.Value
import dev.everydaythings.treadle.value.ValueWalk
import dev.everydaythings.treadle.value.bottom
import dev.everydaythings.treadle.value.liveView
import dev.everydaythings.treadle.value.settlingOf
import dev.everydaythings.treadle.value.spentOn

/** Where a ⊥ that nothing else would report is said. */
internal fun interface Report {
    /** Says [bottom]'s error. */
    fun bottom(bottom: Bottom)
}

/** Loads a bundle once, in the order SPEC §3.6 forces: definitions before axes, axes before facets, facets before claims. */
internal class Loader(private val fragments: List<Fragment>, private val options: LoadOptions, private val host: HostCalls) {
    private val hostAxes: List<Axis> = options.declarations?.axes.orEmpty()

    private val world = World()

    private val errors = Errors(saidAt = world::saidAt)

    /** What only verification reports that the load found, held until the load is verified (SPEC §12.2). */
    private val held = Errors(parent = errors)
    private val budget = Budget(options.budgets, cancellation = options.cancellation)

    /** Once, and never past a latched budget, which is said alone at the end. */
    private val report = Report { bottom -> if (!budget.isExhausted) errors.report(bottom.error) }

    /** One for the whole load: a definition bound by a second would not see the units it writes. */
    private val evaluator: Evaluator = Evaluator(
        world,
        Moment(
            budget,
            errors,
            facets = { world.declarations.facets },
            host = host,
            patterns = world.patterns,
            written = world,
            charged = { evaluator.budget },
        ),
    )

    /** A fragment's parse was cut short by this thread's stack, so the load is worth reading again on a wider one. */
    private var cutShort = false

    /** The root scope views this live, so a reference, asked lazily, resolves against the whole merged bundle. */
    private var merged: Value = StructValue(emptyMap(), role = Role.CLAIM)

    /** The bundle's value, built when first forced: the place a root field's literal reads its names in (SPEC §3.5). */
    private lateinit var bundleRoot: Thunk

    /** The oracles the host hands over at load, and the device's settings under its own: each converted, and held to its contract,
     * only when read (SPEC §10.2, §10.5). */
    private fun constants(): Map<String, Thunk> {
        val readFormula = { formula: FormulaValue -> evaluator.formulas.read(formula, formula.span, FormulaRead.Constraint) }
        val check = HostCheck(
            moment = { evaluator.moment },
            writtenOf = { world.contractsWritten[it].orEmpty() },
            readFormula = readFormula,
            held = world.contractParts,
            declaredFault = evaluator::declaredFault,
        )
        val handed = options.constants.mapValues { (name, raw) ->
            Thunk.lazy { budget.spentOn(Importer(host, options.budgets, path = oraclePath(name)).convert(raw)) }
        }
        val device = Thunk.lazy { deviceAtLoad(handed[DEVICE]?.force()) }
        return (handed + (DEVICE to device)).mapValues { (name, answer) ->
            Thunk.lazy { check.answer(name, world.declarations.contracts[name], answer.force(), constant = true) }
        }
    }

    /** The contract being declared, which a definition's read it refuses notes (SPEC §12.2). */
    private var declaringContract: Span? = null

    /** For the claims and the sweep; others make their own, as a meet carries probe and edit state, but judge what they set aside here. */
    private val meet = evaluator.load.meet.apart { world.declarations.facets }

    private class ParsedBundle(val fragments: List<ParsedFragment>) {
        val documents: List<Document> get() = fragments.map { it.document }
    }

    private class Faceted(val documents: List<Document>, val definitions: Map<String, Definition>)

    fun load(): Evaluation {
        val bundle = parseBundle()
        declareFunctionPaths(bundle.documents, world.functionPaths)
        // From the source before its stamps, for the axes alone: a shape is not stamped (SPEC §6.3).
        lateinit var sizes: Scope
        val definitions = definitionsOf(bundle.documents) { sizes }
        val claimed = claimedNames(bundle.documents)
        sizes = Scope.ofSizes(definitions, claimed)
        declareAxes(bundle.documents, sizes)
        world.constants = constants()
        // A contract reads the definitions apart from any claim (SPEC §10.3).
        lateinit var contractDefinitions: Map<String, Definition>
        // A definition is read as the contract that first reads it has it, which a read it refuses notes (SPEC §12.2).
        val readBy = hashMapOf<Span?, Scope>()
        contractDefinitions = definitionsOf(bundle.documents) {
            readBy.getOrPut(declaringContract) { Scope.ofContracts(contractDefinitions, claimed, declaringContract) }
        }
        world.contractDefinitions = contractDefinitions
        val contracts = Scope.ofContracts(contractDefinitions, claimed)
        world.declarations = world.declarations.withContracts(declareOracles(bundle.documents, contracts))
        readContractsWhole()
        lateinit var claims: Scope
        val faceted = applyFacets(bundle.fragments) { claims }
        declareFunctionPaths(faceted.documents, world.functionPaths)
        world.recursion = CallGraph(errors, budget, world.functionPaths).check(faceted.documents)
        // The root scope reads the merged bundle at force time; that is what makes fragment order irrelevant.
        val mergedFields = liveView(inClaim = true, ofClaim = false, take = meet.taking::of) {
            byName((merged as? StructValue)?.fields.orEmpty())
        }
        claims = Scope(Scope.predeclared(), mergedFields, faceted.definitions)
        world.definitionsWritten = definitionsWritten(faceted.documents)
        world.definitions = faceted.definitions
        world.claims = { merged }
        bundleRoot = bindClaims(faceted.documents, claims, bundle.fragments.map { it.fragment.bundle != null })
        bundleRoot.force()
        val own = LibraryOwn(bundle.fragments)
        val sweep = Sweep(errors, budget, meet, held)
        val swept = sweepBundle(sweep, merged, own)
        // Each read within the load, the library's under the defaults: a host reads a value the load has made (SPEC §11).
        val read = faceted.definitions.onEach { (name, definition) ->
            if (name in own.definitions) budget.underDefaults { definition.thunk.force() } else definition.thunk.force()
        }
        // What a host exports of a whole load is charged to it, so a load within its budgets exports in bounded size (SPEC §11).
        chargeExport(swept, budget)
        budget.reportTo(errors, Span.SYNTHETIC)
        return Evaluation(
            // A load its budget stopped has no value, so nothing a host reads of it is unbounded (SPEC §11).
            root = if (budget.isExhausted) budget.bottom() else swept,
            held = held,
            verification = { verifyBundle(sweep, read, own) },
            declarations = world.declarations,
            definitions = read,
            evaluator = evaluator,
            cutShort = cutShort,
            fragments = world.fragments,
        )
    }

    /** The load as far as it got when the stack gave out (SPEC §11). */
    fun overflowed(): Evaluation {
        budget.exhaust(ErrorCode.BUDGET_DEPTH, nestedTooDeep("the load").message)
        budget.reportTo(errors, Span.SYNTHETIC)
        return Evaluation(
            root = budget.bottom(),
            held = held,
            verification = {},
            declarations = world.declarations,
            definitions = emptyMap(),
            evaluator = evaluator,
            cutShort = false,
            fragments = world.fragments,
        )
    }

    /** Every fragment parsed, the imports spliced in front (SPEC §2.7, §2.8). */
    private fun parseBundle(): ParsedBundle {
        // A bundle that is the library by its fragments' names is the library, its `math` holding the built-ins (SPEC §12.5).
        val isLibrary = StandardLibrary.isExactly(fragments)
        val own = spliceImports(
            distinctlyNamed(fragments).map { ParsedFragment(it, parseGiven(it, isLibrary)) },
            owner = options.bundleName,
            seen = hashSetOf<String>().apply { options.bundleName?.let(::add) },
        )
        // The library's fragments are its own, never the document's, whatever their names (SPEC §12.5).
        val parsed = libraryParsed() + own
        own.forEachIndexed { index, fragment ->
            fragment.fragment.placeInLoad = parsed.size - own.size + index
            fragment.fragment.said = held
        }
        world.fragments = parsed.map { it.fragment.given }
        return ParsedBundle(parsed)
    }

    /** A bundle's fragments, each the load's own copy, [bundle] the import they come from; a second of one name binds nothing. */
    private fun distinctlyNamed(fragments: List<Fragment>, bundle: String? = null): List<Fragment> {
        val named = hashMapOf<String, Fragment>()
        return fragments.map { it.copy(bundle) }.filter { fragment ->
            val first = named.putIfAbsent(fragment.name, fragment) ?: return@filter true
            errors.report(
                ErrorCode.DUPLICATE_NAME,
                Span(first, 0, 0),
                "two fragments are named ${quoted(fragment.name)} — a bundle holds one fragment of each name",
            )
            false
        }
    }

    /** A host's fragment; one of the standard library's that it hands in is read as the library's own is (SPEC §11, §12.5). */
    private fun parseGiven(fragment: Fragment, isLibrary: Boolean): Document = when {
        StandardLibrary.isOwn(fragment) -> StandardLibrary.read(fragment, ::parse)
        isLibrary && fragment.name == StandardLibrary.MATH -> withMathBuiltIns(parse(fragment))
        else -> parse(fragment)
    }

    /** The standard library ahead of a bundle that is not the library (SPEC §12.5), parsed once unless this thread's stack cut it short. */
    private fun libraryParsed(): List<ParsedFragment> {
        if (!options.standardLibrary || StandardLibrary.isExactly(fragments)) return emptyList()
        return StandardLibrary.parsed() ?: StandardLibrary.fragments.map { ParsedFragment(it, StandardLibrary.read(it, ::parse)) }
    }

    /** Each fragment is parsed against its own depth budget: one too deep is refused where written, not the whole load (SPEC §11). */
    private fun parse(fragment: Fragment, budgets: Budgets = budget.budgets): Document {
        val reading = Parser.read(fragment, errors, budgets)
        if (reading.cutShort) cutShort = true
        return reading.document
    }

    /** Imports precede the importer: an edit must follow what it replaces (SPEC §2.8). */
    private fun spliceImports(content: List<ParsedFragment>, owner: String?, seen: MutableSet<String>): List<ParsedFragment> {
        val imported = arrayListOf<ParsedFragment>()
        for (parsed in content) {
            // Only a fragment's root can `use`, as the parser ensures.
            for (entry in parsed.document.entries) {
                if (entry !is UseEntry) continue
                if (entry.bundle == owner) {
                    errors.report(
                        ErrorCode.SELF_IMPORT,
                        entry.span,
                        "${quoted("use ${entry.bundle}")} names the bundle it is in — delete it: its names are already in scope",
                    )
                    continue
                }
                if (!seen.add(entry.bundle)) continue
                if (!host.resolvesImports) {
                    errors.report(
                        ErrorCode.UNRESOLVED_IMPORT,
                        entry.span,
                        "${quoted(entry.bundle)} cannot be imported — this host resolves no imports",
                    )
                    continue
                }
                val found = host.fragmentsOf(entry.bundle)
                if (found == null) {
                    errors.report(ErrorCode.UNRESOLVED_IMPORT, entry.span, "this host has no bundle named ${quoted(entry.bundle)}")
                    continue
                }
                val bundle = distinctlyNamed(found, entry.bundle)
                imported += spliceImports(bundle.map { ParsedFragment(it, parse(it)) }, entry.bundle, seen)
            }
        }
        return imported + content
    }

    /** One name from several fragments composes, so no one owns a whole schema; annotation-only braces pool alike; read in [scope]. */
    private fun definitionsOf(documents: List<Document>, scope: () -> Scope): Map<String, Definition> {
        val contributors = linkedMapOf<String, MutableList<Definition>>()
        val rootFields by lazy {
            documents.flatMap { it.entries.filterIsInstance<Field>() }.withIndex().associateBy { it.value.value.span }
        }
        // A definition is a place too: a literal in one reads the definition as every fragment has it, and writes it.
        val place = { name: String ->
            object : Place {
                override fun value(): Value? = Place.valueUnlessBuilding(scope().definition(name)?.thunk)
                override val path: String get() = definitionPath("", name)
                override val written: WrittenContainer by lazy {
                    WrittenContainer(definitionEntries(rootFields, contributors[name].orEmpty()))
                }

                override fun operands(): List<Thunk> = contributors[name].orEmpty().map { it.thunk }
            }
        }
        for (document in documents) {
            for ((name, definition) in evaluator.binder.collectDefinitions(document.entries, place, scope = scope)) {
                contributors.getOrPut(name) { arrayListOf() }.add(definition)
            }
        }
        val definitionMeet = meetApart()
        // A declaration that names its own definition adds nothing to the others (SPEC §3.2).
        val namingItself = documents.flatMapTo(hashSetOf()) { document ->
            document.entries.mapNotNull { entry ->
                val field = entry as? Field
                val key = field?.takeUnless { it.isAnnotation }?.key as? NameKey
                val named = (field?.value?.ungrouped as? Reference)?.takeIf {
                    key?.isDefinition == true && it.isDefinition &&
                        it.name == key.name
                }
                named?.span
            }
        }
        return contributors.mapValues { (_, declarations) ->
            definitionMeet.composed(declarations.filter { it.valueSpan !in namingItself }.ifEmpty { declarations })
        }
    }

    /** What the literals of a definition's [declarations] write, in every fragment, in written order; [rootFields] holds each root field by its value's span: a duplicate binds nothing (SPEC §2.2). */
    private fun definitionEntries(rootFields: Map<Span, IndexedValue<Field>>, declarations: List<Definition>): List<List<Entry>> =
        declarations.mapNotNull { rootFields[it.valueSpan] }.sortedBy { it.index }.flatMap { containerEntries(it.value.value) }

    /** Each unit resolves when first read, since a size may be in units declared anywhere: `ft: 12in`; the host's axes while they do. */
    private fun declareAxes(documents: List<Document>, scope: Scope) {
        val units = UnitTable(errors, evaluator, report, hostAxes)
        world.units = units
        val declared = Axes(errors, evaluator, report, units).declare(documents, hostAxes, scope)
        world.declarations = Declarations(hostAxes)
        val axes = hostAxes + declared.map { axis ->
            when (axis) {
                is Declared.Facet -> axis.axis
                // The standard library's own measures are read under the default budgets (SPEC §11).
                is Declared.Measure -> budget.readingAt(axis.entry.span) { units.measure(axis) }
            }
        }
        units.keep(axes.filterIsInstance<Axis.Measure>())
        world.declarations = Declarations(axes)
    }

    /** After the axes, so a contract's `~duration` resolves (SPEC §10.3); two fragments' contracts for one name compose. */
    private fun declareOracles(documents: List<Document>, scope: Scope): Map<String, Value> {
        val contracts = LinkedHashMap<String, Value>(options.declarations?.contracts.orEmpty())
        val contractMeet = meetApart()
        for (document in documents) {
            val written = hashSetOf<String>()
            for (entry in document.entries) {
                if (entry !is ContractEntry) continue
                // A second in one fragment is a duplicate, which declares nothing (SPEC §2.2).
                if (!written.add(entry.name)) {
                    val at = Span(entry.span.placed, entry.span.start, entry.nameSpan.end)
                    evaluator.duplicate("$" + keyText(entry.name), oraclePath(entry.name), at)
                    continue
                }
                // The library's own contract, `$device`, is read under the default budgets (SPEC §11).
                val declared = declaring(entry.span) { budget.readingAt(entry.span) { declareOracle(entry, scope) } } ?: continue
                // A contract says where it was written, so a host value it refuses is said there.
                val contract = if (declared.span.isWritten) declared else ConjunctionValue(listOf(declared), span = entry.span)
                world.contractsWritten.getOrPut(entry.name) { arrayListOf() } += WrittenContract(entry.span, contract)
                contracts[entry.name] = contracts[entry.name]?.let { contractMeet.meet(it, contract) } ?: contract
            }
        }
        return contracts
    }

    /** Reads each contract whole once all are declared: what a definition one names reads, that contract reads (SPEC §10.3, §12.2). */
    private fun readContractsWhole() {
        for (written in world.contractsWritten.values.flatten()) {
            declaring(written.span) { budget.readingAt(written.span) { readWhole(written.shape) } }
        }
    }

    /** [block] while the contract written at [contract] is declared, which a definition's read it refuses notes. */
    private inline fun <T> declaring(contract: Span, block: () -> T): T {
        declaringContract = contract
        try {
            return block()
        } finally {
            declaringContract = null
        }
    }

    private fun readWhole(contract: Value) {
        val walk = ValueWalk(budget = null)
        fun read(value: Value?) {
            if (value == null) return
            walk.into(value) { reached ->
                when (reached) {
                    is KeyedValue -> reached.fields.values.forEach { read(meet.readToCompare(it.thunk)) }
                    is ListValue -> (reached.itemThunks + listOfNotNull(reached.tailThunk)).forEach { read(meet.readToCompare(it)) }
                    is DisjunctionValue -> reached.arms.forEach { read(meet.readToCompare(it.thunk)) }
                    is ConjunctionValue -> reached.parts.forEach(::read)
                    else -> Unit
                }
            }
        }
        read(contract)
    }

    /** A meet apart from the claims': its own probe and edit state, and what it sets aside judged with theirs (SPEC §12.2). */
    private fun meetApart(): Meet = meet.apart { world.declarations.facets }

    /** A contract's literals declare but do not close (SPEC §10.3); `$x` and `~x` are separate namespaces. */
    private fun declareOracle(entry: ContractEntry, scope: Scope): Value? {
        markContractLiterals(entry.shape)
        // A contract's fields are named by its path, `$site.port` (SPEC §12.2).
        val place = object : Place {
            override fun value(): Value? = null
            override val path: String = oraclePath(entry.name)
        }
        val contract = evaluator.evaluate(entry.shape, scope, Role.VOCABULARY, place)
        if (contract is Bottom) {
            report.bottom(contract)
            return null
        }
        return contract
    }

    /** Each literal a contract writes as a value, at any depth: not what a read, a call or a condition reads. */
    private fun markContractLiterals(contract: Expr) {
        when (contract) {
            is ContainerLiteral -> {
                world.contractLiterals += contract
                contract.entries.forEach(::markContractLiterals)
            }
            is Binary -> {
                markContractLiterals(contract.left)
                markContractLiterals(contract.right)
            }
            is Range -> listOfNotNull(contract.low, contract.high).forEach(::markContractLiterals)
            is MeetChain -> contract.operands.forEach(::markContractLiterals)
            is DisjunctionChain -> contract.arms.forEach(::markContractLiterals)
            is Ternary -> {
                markContractLiterals(contract.then)
                markContractLiterals(contract.otherwise)
            }
            is DefaultMark -> markContractLiterals(contract.operand)
            is Unary -> markContractLiterals(contract.operand)
            // A contract's function's body is the shape of each answer, a contract's too (SPEC §10.3).
            is FunctionLiteral -> markContractLiterals(contract.body)
            is ListLiteral -> {
                contract.items.forEach(::markContractLiterals)
                contract.tail?.let(::markContractLiterals)
            }
            is EachItem -> markContractLiterals(contract.body)
            is Group -> markContractLiterals(contract.inner)
            is IntegerLiteral, is FloatLiteral, is QuantityLiteral, is StringLiteral, is TaggedLiteral, is Reference, is OracleRead,
            is AxisType, is Invalid, is Member, is Index, is Call, is BuiltIn,
            -> Unit
        }
    }

    private fun markContractLiterals(entry: Entry) {
        when (entry) {
            // An annotation's value is a claim, but `@name?:` declares what it holds, which is shape (SPEC §4.4).
            is Field -> if (!entry.isAnnotation || entry.isOptional) markContractLiterals(entry.value)
            is KeyRuleEntry -> entry.shape?.let(::markContractLiterals)
            is RequirementEntry -> markContractLiterals(entry.shape)
            // A template's fields are the container's own.
            is GeneratorEntry -> entry.body.entries.forEach(::markContractLiterals)
            is AxisEntry, is ContractEntry, is UseEntry -> Unit
        }
    }

    /** Before anything binds, definitions too, since annotations are stamped (SPEC §6.3). */
    private fun applyFacets(fragments: List<ParsedFragment>, scope: () -> Scope): Faceted {
        val selector = FacetSelector(errors, world.declarations, budget)
        val documents = fragments.map { FacetTransform(selector.stampsFor(it.document, it.fragment), world.stamps).apply(it.document) }
        return Faceted(documents, definitionsOf(documents, scope))
    }

    /** Fragments in host order, the only order an edit can rely on. An [imported] fragment's root annotations describe its bundle,
     *  which this one's root does not meet (SPEC §2.8). */
    private fun bindClaims(documents: List<Document>, scope: Scope, imported: List<Boolean>): Thunk {
        val bound = ArrayList<Value>(documents.size)
        // The bundle is a place (SPEC §3.5): what is read while it is built reads its own fragment, and again once it is whole.
        val place = object : Place {
            override fun value(): Value? = Place.valueUnlessBuilding(bundleRoot)
            override fun fixed(): Value? = Place.fixedIn(bundleRoot)
            override val written = WrittenContainer(documents.map { it.entries })

            override fun operands(): List<Thunk> = bound.map(Thunk::of)
        }
        return Thunk.lazy {
            for ((index, document) in documents.withIndex()) {
                val entries = if (imported[index]) document.entries.filterNot { it is Field && it.isAnnotation } else document.entries
                // The library's own fragments are read under the default budgets (SPEC §11).
                bound += budget.readingAt(document.span) {
                    evaluator.binder.bindStruct(Literal(entries, document.span), scope, Role.CLAIM, place, LiteralSite.ROOT)
                }
            }
            // The root is a chain of fragments: each field gathered across those that write it, in their order (SPEC §2.7).
            val roots = listOf(merged) + bound
            merged = roots.firstOrNull { it !is StructValue } ?: meet.gather.of(roots.map { Gathered(it as StructValue) })
            merged
        }
    }

    /** The names the bundle's claims bind at its root: every fragment's fields. */
    private fun claimedNames(documents: List<Document>): Set<String> =
        documents.flatMapTo(hashSetOf()) { document -> document.entries.mapNotNull { (it as? Field)?.plainName } }

    private fun definitionsWritten(documents: List<Document>): Map<String, List<Span>> {
        val written = linkedMapOf<String, MutableList<Span>>()
        for (document in documents) {
            for (field in document.entries.filterIsInstance<Field>()) {
                val key = field.key as? NameKey ?: continue
                if (key.isDefinition) written.getOrPut(definitionPath("", key.name)) { arrayListOf() } += field.span
            }
        }
        return written
    }

    /** The fields, definitions and contracts only the standard library writes, checked by the load under the default budgets (SPEC §11). */
    private class LibraryOwn(fragments: List<ParsedFragment>) {
        private val library = fragments.filter { StandardLibrary.isOwn(it.fragment) }
        private val bundle = fragments.filterNot { StandardLibrary.isOwn(it.fragment) }
        val definitions: Set<String> =
            names(library) { declared(it, definition = true) } - names(bundle) { declared(it, definition = true) }
        val fields: Set<String> = names(library) { declared(it, definition = false) } - names(bundle) { declared(it, definition = false) }
        val contracts: Set<String> = names(library) { (it as? ContractEntry)?.name } - names(bundle) { (it as? ContractEntry)?.name }

        private fun declared(entry: Entry, definition: Boolean): String? =
            ((entry as? Field)?.takeUnless { it.isAnnotation }?.key as? NameKey)?.takeIf { it.isDefinition == definition }?.name

        private fun names(of: List<ParsedFragment>, name: (Entry) -> String?): Set<String> =
            of.flatMapTo(hashSetOf()) { parsed -> parsed.document.entries.mapNotNull(name) }
    }

    /** What is knowable only once every fragment has contributed; what the library [own]s is read under the defaults (SPEC §11). */
    private fun sweepBundle(sweep: Sweep, value: Value, own: LibraryOwn): Value {
        val root = value as? StructValue
        // What the root's generators give is decided under the host's budgets, as all the bundle's text is (SPEC §11).
        root?.let { settlingOf(it.fields)?.settle() }
        // The library's own fields, `math` among them, are read under the defaults (SPEC §11).
        if (root != null) budget.underDefaults { sweep.sweep(StructValue(root.fields.filterKeys { it in own.fields }, role = Role.CLAIM)) }
        sweep.sweep(root?.copy(fields = root.fields.filterKeys { it !in own.fields }) ?: value, setAside = true)
        return value
    }

    /** What only verification reports, once the load is whole: every definition and contract checked, the library's own under the
     * defaults, and what the load found that only reports (SPEC §11, §12.2). */
    private fun verifyBundle(sweep: Sweep, definitions: Map<String, Definition>, own: LibraryOwn) {
        val contracts = world.declarations.contracts
        budget.underDefaults {
            sweep.verify(definitions.filterKeys { it in own.definitions }, contracts.filterKeys { it in own.contracts })
        }
        sweep.verify(
            definitions.filterKeys { it !in own.definitions },
            contracts.filterKeys { it !in own.contracts },
            selectedFrom = world.definitionsSelectedFrom,
        )
        held.all.forEach(errors::report)
    }
}
