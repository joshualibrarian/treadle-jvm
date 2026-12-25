# How treadle-jvm is built, and why

How treadle-jvm keeps the guarantees its [README](README.md) makes, and where each part of it lives.

## Principles

Both implementations of treadle, [treadle-js](https://github.com/joshualibrarian/treadle-js) and treadle-jvm, are built on these:

1. **Hand-written recursive descent.** One parser, one grammar: data and expressions share the token stream, and operators are read by their precedence. Writing it by hand is what buys the error messages and the recovery below.
2. **Error-resilient, every phase — the lexer included.** No phase throws, and none stops at the first problem: lexing gives tokens plus errors, parsing a tree plus errors, evaluation a value plus errors. An editor parses a broken document on every keystroke, so one stray fullwidth colon from an IME costs one message, and every entry around it reads as written. A malformed entry reports its first error, the earliest place its text leaves the grammar, and the parser reads no further into it: it skips to the next newline or comma outside the brackets the entry opens — a bracket left unclosed takes the rest of its container — or to the closer of a bracket around it (SPEC §12.2).
3. **⊥ is a value, not an exception.** A conflict that unwound the stack could not be reported where it was introduced, nor let the rest of the document load.
4. **Role decides the meet.** Every value is either vocabulary — a shape, offered for things to satisfy — or a claim, and its role is decided where it is bound. The meet reads the two roles and asks the one question SPEC §3.3 gives the pair: compose, conform or co-author. Key rules, annotations, disjunctions and demands each follow from that question.
5. **Fields are lazy, with a cycle guard.** A bundle's fragments resolve in one scope, in any order, and a reference cycle is an error, not a stack overflow. What a conditional entry, a comprehension or a computed key adds to a container waits until the container is settled.
6. **A newline is a token.** The lexer keeps it, because an expression does not cross one except inside `( )` or an index's `[ ]`, and inside `{ }` or a list's or a sequence's `[ ]` it separates entries and items as a comma does (SPEC §2.2).
7. **Phases run in order.** Lex, parse, then load: bind every fragment's names into one scope, declare the axes and the oracles' contracts, read the claims under their facets — lazily, merging fragments, meeting shapes, inferring formulas — force the whole, and finish with the sweeps that judge the load once it is whole (closedness, demands, annotations). What only reports — a demand left unanswered, a read no one can tell apart, a shape nothing uses — is verification's: the load keeps what its sweeps found of it, and `verify` runs the rest on the load's budget the first time it is called, so `found` is what the reading found and `verify` everything.
8. **Spans everywhere, and a code on every error.** Every token and node carries its place, every span a host is handed names its fragment, and every error carries a code from SPEC Appendix C, the same in both implementations, so a host acts on a kind of problem without reading prose.
9. **Doc comments live in the tree; other trivia does not.** `///` attaches to the entry after it, whatever its kind, and survives parsing, so reflection can carry it. `//` comments and whitespace are dropped by the lexer: the tree does not round-trip its source.
10. **Untrusted input is the design point, so nothing recurses without a wall.** Documents travel, and a host evaluates a stranger's source. The parser charges a level of `depth` for each bracket and for each link of a chain of operators or members, and the evaluator for each level it nests: one budget, since it is one question asked at two phases (SPEC §11). An interpolation's text spends it too, and a pattern's groups are bounded by it; a chain of `&`, or of `|`, is one node holding its operands, so it nests one level however long. A walk over a value works out each value once however many paths share it — reflection, host data read in, and the export's size, which counts a value once for every path that reaches it, the annotations `annotationsUnder` writes included — and what a run keeps grows linearly in the formulas it reads. Patterns are matched by treadle's own linear-time engine, never the host's regex engine.
11. **Export is charged to the steps.** When the load is whole, the size of what it exports — a value once for every path that reaches it, and each container's annotations as `annotationsUnder` writes them — is charged to its steps, so a load that is clean exports in bounded size, and a load or a run that a budget stops is ⊥ (SPEC §11).
12. **The standard library spends budgets of its own.** What the load reads of the standard library for its own sake — its source, literals, patterns, axes, contracts and bindings — is read under the default budgets and counts of its own, whatever the host gives; what a document evaluates of it spends the document's budgets.
13. **The conformance suite is the test that counts.** The language's conformance suite runs with the tests, and a checkout without it fails, because the suite is the claim that the implementation conforms to the language version it pins. Each way of attacking the evaluator — nesting, doubling, huge ranges, runaway numbers — has a test of its own.
14. **No runtime dependencies.** A host evaluates a stranger's source, and every dependency would be another party to trust with it.

And treadle-jvm's own:

15. **Every public entry point runs inside one stack guard** (`HostStack.kt`). Where the host's thread runs out of stack within the budgets, the work is done again on a thread with a wide stack, while the host's own code — a resolver, a cancellation, an answer — still runs on the thread that called treadle (SPEC §11).
16. **The functions the language fixes to fdlibm are `StrictMath`'s** (`number/Fdlibm.kt`), which is specified as fdlibm: `math.ln`, `math.log10`, `math.exp` and a power that is not exact return the same double as treadle-js's port of fdlibm (SPEC §5.3, §5.4).

## Where things are

Under `src/main/kotlin/dev/everydaythings/treadle/`:

| file or package | what it holds |
|---|---|
| `Treadle.kt` | the functions a host calls: load, parse, toHost, fromHost, describe…, readBundle, pathText |
| `Evaluation.kt` | a loaded bundle, and a host's meet and the demands it is told, read in the load (SPEC §12.6) |
| `Run.kt` | a run of its formulas and the host's calls of its functions, and what one gives, a RunResult |
| `Options.kt` | LoadOptions, ParseOptions, RunOptions, ExportOptions and its export functions |
| `HostCallbacks.kt` | what a host answers: a HostFunction (SPEC §10.2), an ImportResolver (SPEC §2.8), a LoadCancellation |
| `Source.kt` | Fragment, Span and Position |
| `Errors.kt` | ErrorCode, TreadleError, and the Errors a load, a run, a host's question or a parse says: each fault, its code, terms and path, said once, a run's and a host's question's never what their load said |
| `MessageText.kt` | how a message writes things: quoting, listing, counting, a key, a string and a path, a code point |
| `Budgets.kt` | the budgets, what a load or a run spent of them, and the meter it spends them on (SPEC §11) |
| `Locales.kt` | reading a localized value (SPEC §6.4) |
| `HostStack.kt` | the one stack guard every entry point runs in |
| `StandardLibrary.kt` | the standard library, read from the jar |
| `UnicodeEscape.kt` | the `\u` escape, as strings and patterns spell it |
| `DisplayWidth.kt` | the columns text takes in a monospace font, which a rendered error's caret is drawn by; its tables, from Unicode, are DisplayWidthTables.kt |
| `UnstableTreadleApi.kt` | the opt-in that marks the syntax tree as outside the compatibility promise |
| `syntax/` | source to a tree: Characters (what each character is to treadle, and how names compare: `isIdentifier`, `hasNoVisibleForm`, `foldName`), Lexer, Token, UnitText (a unit's spelling), Ast, Syntax (what the evaluator reads off the tree, and the walk over it), and Parser (and `parseUnit`, which reads a unit's spelling as a number's position reads its unit), which reads through a TokenCursor and reports each entry's one error through EntryErrors (SPEC §12.2) |
| `pattern/` | the pattern compiler and its Thompson-simulation matcher, and the PatternOptions it compiles under (SPEC §8.2) |
| `value/` | the values: Value and its kinds, Fields (Binding, the Operands of its chain, a conditional requirement), KeyRules (a key rule, what a closed shape admits, and its refusal), Scope (what a function closes over), Thunk (a field's laziness), Walk (what a thread holds while it reads) and Identity, ContainerFields (a container's fields as they settle), Answers (what answers a demand), Containment (the claims on a ring that holds itself, ⊥ wherever read), Definition, Units, Declarations, Outcome (an answer or why there is none), ValueText (a value as a message writes it) and ValueWalk (a walk of values, each reached once) |
| `number/` | the number tower: Ratio, Numbers, ExactNumber, UnitArithmetic and Conversion (rounded once), and Fdlibm |
| `lattice/` | the meet: Meet (the dispatch by kind) and the MeetContext a lazy meet keeps; Fold (a field's operands, cut at its last edit and met as one chain), Gather (containers of one kind met in one pass, each key's operands joined, and lists item by item), DisjunctionMeet, ScalarMeet; Constraint (what an operand before an edit still constrains); Defaults (a disjunction's default) and ArmComparison (when two arms are one); SequenceOrder; Settling (generated fields, settled on first read); KeyRules (which key rules claim a key, and what a shape requires of it); Placement (the error a meet makes, and where it points); Taking (what a claim takes of what its shapes give) |
| `host/` | the host boundary (SPEC §12): Export, Import, HostCalls (the host asked once each), HostCheck (a host's answers held to their contracts, and the fields a constant leaves out, which wait for a run and are answered there), HostFunctions (the calls a host answers), Device (the device's settings from the platform at load, its week and hours from CLDR by the locale's region, its time at a run, each under what a host answers: SPEC §10.5), SchemaCheck and Reflect |
| `schema/` | what reflection describes a shape as, and the SchemaVersion a host checks a bundle against |
| `eval/` | the load and the run: World (what a load decides once for all its runs), Moment (the load, or one formula at a run, and what it spends, says and keeps), Loader (the load's phases) and Sweep; Binder (with LiteralBinding, one literal's entries as they bind) and Evaluator, with Place (where a container is in the bundle, found once for good where it is fixed), Literals, Operators and Meets (`&` and `\|` as written); Awaiting (what a shape leaves open); Formulas (what waits for a run); Axes, Facets and UnitTable; Comprehensions (and `each`), Arithmetic, Quantities, Instants, Colors, Tags (a host's tags' names and parsers), MathBuiltIn (the `math` built-ins: `ln`, `exact`, `sum` and their kin), Folds (how `math.sum` and `math.fold` evaluate), CallGraph, FunctionPaths (each function by the path that declares it, as a message names it) and RunMemory (what a run keeps of what it computes, and what the runs of one load keep in common, which is treadle-jvm's own: SPEC §11 leaves it to each implementation) |

Seventeen files have no treadle-js module of their name, and treadle-js keeps what each holds elsewhere:

- `eval/World.kt` and `eval/Moment.kt`: the `Evaluator` of `evaluator.ts`, which `loader.ts` builds, holds what a load decides and what the load or a run spends, says and keeps.
- `eval/LiteralBinding.kt`: `binder.ts`.
- `value/ContainerFields.kt`: `fields.ts` and `settling.ts`.
- `value/Identity.kt`: `collections.ts`'s `PathMemo`, which works a value out once as `Judgements` does; JavaScript's `Map` and `Set` key an object by its identity.
- `value/Outcome.kt`: each function's own result, a value or the error that says why there is none.
- `value/Definition.kt`: a definition is a `Binding` of `fields.ts` in its struct's `definitions`.
- `value/Walk.kt`: `thunk.ts`'s `Thunks` and `comprehensions.ts`'s `Comprehensions`, which the `Evaluator` holds.
- `lattice/Constraint.kt`: `edits.ts`.
- `lattice/Gather.kt`: `container-meet.ts`, and the gather of `fold.ts`.
- `lattice/Taking.kt`: `answers.ts`'s `Taken`.
- `number/UnitArithmetic.kt`: `units.ts` and `quantities.ts`.
- `host/HostCalls.kt`: `host-functions.ts`.
- `syntax/Token.kt`: `lexer.ts`.
- `HostCallbacks.kt`: `value.ts`'s `HostFunction`, and the resolver among `treadle.ts`'s `LoadOptions`.
- `Options.kt`: each options type beside what it is for: `treadle.ts`, `parser.ts`, `run.ts` and `export.ts`.
- `UnstableTreadleApi.kt`: none; the parse tree's instability is `PARSE_TREE_FORMAT` in `version.ts`.

The packages are layered, each reading only those before it: `pattern` and `syntax` read text; `value` holds what it means, an exact number as `number`'s Ratio, which reads nothing, and `schema` what reflection says of it; `number` computes on values, `lattice` meets them, `host` carries them across the boundary, and `eval` drives them all. The root package is both the vocabulary every layer speaks — Span, TreadleError, Budgets, MessageText, which read `syntax/Characters.kt` and `value`'s `Binding` — and the API that calls `eval`.
