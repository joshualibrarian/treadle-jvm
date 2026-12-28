# treadle-jvm

The JVM implementation of [treadle](https://github.com/joshualibrarian/treadle), a data format like JSON, in which any value can also compute, constrain, or refer to another. treadle-jvm is written in Kotlin, runs on Java 21 or later, and depends on nothing but the Kotlin standard library.

treadle is four repositories:

- [treadle](https://github.com/joshualibrarian/treadle): the language, with its specification, tutorial and conformance suite.
- [treadle-js](https://github.com/joshualibrarian/treadle-js): the TypeScript implementation, on npm as `treadle-js`, with the [playground](https://joshualibrarian.github.io/treadle-js/).
- [treadle-jvm](https://github.com/joshualibrarian/treadle-jvm): the Kotlin implementation for the JVM, on Maven Central as `dev.everydaythings:treadle`.
- [heddle](https://github.com/joshualibrarian/heddle): the plugin for IntelliJ-based IDEs, listed in the IDE as **Treadle**.

The language itself — what it is for, how a document is written, what one means — lives in the treadle repository: its README introduces it, its TUTORIAL.md teaches it, and its SPEC.md specifies it. A § below is a section of that specification. treadle-jvm is versioned with the language to the minor: treadle-jvm 0.13 implements treadle 0.13, and for every case in that version's conformance suite gives the value and the errors the case expects, as treadle-js does. Its patch number is its own.

treadle-jvm is a library, with no command line. To check or export a document from a shell, use the `treadle` command that comes with treadle-js (`npm install --global treadle-js`).

## Quick start

treadle-jvm is on Maven Central, as `dev.everydaythings:treadle`:

```kotlin
dependencies { implementation("dev.everydaythings:treadle:0.13.4") }
```

Here is a document, `kitchen.treadle`: a shape for a recipe, and a recipe written against it.

```treadle
#recipe: {
  name:   #text
  serves: #int & 1..12
  prep:   ~duration
  cook:   ~duration
  total:  prep + cook
}

pancakes: #recipe & {
  name:   "Pancakes"
  serves: 4
  prep:   10min
  cook:   15min
}
```

Load it, report what it says is wrong, and read its value:

```kotlin
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.load
import java.io.File

fun main() {
    val evaluation = load(listOf(Fragment("kitchen", File("kitchen.treadle").readText())))
    evaluation.verify().forEach { System.err.println(it.render()) }

    val data = evaluation.toHost() ?: return   // null where a budget stopped the load
    val pancakes = data["pancakes"] as Map<*, *>
    println(pancakes["total"])   // {value=25, unit=min}
}
```

`#int` is built into the language, and `#text` and `~duration` come from treadle's standard library, which `load` puts in front of the document. A mistake in a document is an error, never an exception: misspell `serves` as `srves`, and the loop prints

```
error[missing-required]: pancakes.serves: has no value — its shape requires #int & 1..12
  --> kitchen:9:1
  |
9 | pancakes: #recipe & {
  | ^^^^^^^^^^^^^^^^^^^^^
  note: the demand (kitchen:3:3)
error[field-not-allowed]: pancakes.srves: its shape has no such field — it admits only `name`, `serves`, `prep`, `cook`, `total`
  --> kitchen:11:3
   |
11 |   srves: 4
   |   ^^^^^^^^
  note: the shape (kitchen:1:10)
```

From Java, the functions are static methods of `Treadle`, the options are built with withers, `load` declares the `IOException` and the `InterruptedException` your resolver or your cancellation may throw, and an error's code is an enum:

```java
List<Fragment> fragments = List.of(new Fragment("kitchen", Files.readString(Path.of("kitchen.treadle"))));
Evaluation evaluation = Treadle.load(fragments, new LoadOptions().withBudgets(Budgets.GENEROUS));
for (TreadleError error : evaluation.verify()) {
    System.err.println(error.render());
    switch (error.getCode()) {
        case FIELD_NOT_ALLOWED -> System.err.println("a field is misspelt");
        default -> System.err.println("something else is wrong");
    }
}
Map<String, Object> data = evaluation.toHost();   // null where a budget stopped the load
```

## Embedding

SPEC §12 says what an implementation owes the program that embeds it, the host; this is how treadle-jvm provides it. Everything a host calls is in the package `dev.everydaythings.treadle`, except the pattern engine, which is in `dev.everydaythings.treadle.pattern`; the values a document comes to are in `dev.everydaythings.treadle.value`, an exact number's `Ratio` in `dev.everydaythings.treadle.number`, and what reflection describes them as in `dev.everydaythings.treadle.schema`, with the `SchemaVersion` a host checks a bundle against.

### Loading

**`load(fragments, options)`** loads a bundle — a list of `Fragment(name, source)` — as one value, with the standard library in front, unless its fragments are, by name, exactly the library's four. A fragment's name is what an error names it by, a name such as `locale/es` selects a facet key (§6.3), and fragments load in the order they are given (§2.7) — for a directory, the order of their names, as `readBundle` and `orderFragments` give it.

For a directory of files, **`readBundle(directory)`** reads every `.treadle` file under it, names each as §2.7 says and puts them in that order, two files of one name by their paths under it. It leaves out a directory in it that is a bundle's own, where a fragment writes `@schema` at its root, wherever that directory lies (§2.7); `readBundle` of that directory reads it. A `directory` may be a path in a ZIP's file system, the container form (§12.4). **`bundlesIn(files)`** sorts a tree of files the host reads itself, each file's text by its path from the tree's top, into the bundles it holds, by their directories, `""` the top's: a file is a fragment of the nearest bundle's own directory above it, else of the top. `isFragment`, `fragmentName`, `orderFragments` and `writesSchema` are the same rules one at a time, for a host whose files are not in a directory of its own: `fragmentName(path, root)` names the file at `path` as it lies under `root`, and `orderFragments(fragments)` puts fragments in load order, by name, two of one name by the `path` a `Fragment(name, source, path)` keeps, and `writesSchema(source)` says whether a fragment makes its directory a bundle's own. A `Fragment`'s name is used as you give it, in NFC, so two spellings of one name are one name: `locale/es` selects the key `es` of `~locale`, and `locale/es.treadle` would ask for a key `es.treadle`.

```kotlin
// kitchen/ holds recipe.treadle, locale/es.treadle, and pantry/stock.treadle, which writes @schema
val kitchen = load(readBundle(Path.of("kitchen")))          // locale/es and recipe
val pantry = load(readBundle(Path.of("kitchen/pantry")))    // stock
```

`load` returns an `Evaluation`, read whole, its values settled (§12.2); **`verify()`** gives every error it finds, reading what only reports too — a demand nothing answers, a shape nothing uses — on the load's budget the first time it is asked, the same every time after, and is the only word that a load is clean. Verify a document where you take it in, from its author or from anywhere else; its values read the same before and after. A host's question of it — `meet`, `unansweredDemands`, reflection, `checkSchema` — verifies it first, so it answers alike whether or not you called `verify()`. Its members:

| member | what it holds |
|---|---|
| `root` | the bundle's value; ⊥ where a budget stopped the load or its verification |
| `found` | what the load found reading the bundle: the parser's errors, the imports' and the evaluation's; `verify()` gives these and every other error |
| `definitions` | the bundle's definitions, by name without the `#`, each a `Definition` with its `name`, its `value` and its `span`; none where a budget stopped the load |
| `declarations` | the bundle's measures, facets and oracle contracts, with the host's; none where a budget stopped the load |
| `formulas()` | each formula left in what the value exports, once, at the first path in field order that reaches it: each a `FormulaAt`, its `path` and its `formula` |
| `toHost(options)` | the root as plain JVM data; null where the root is ⊥ |
| `inBaseUnits(quantity)` | where a quantity lies in its dimension's base units, `90s` as 90000 (ms) |
| `inUnit(quantity, unit)` | the quantity in a unit of its dimension this load declares, `90min` in `h` being `3/2h`, converted as `+` converts (§6.2): exact where its number and the units' sizes are, a point to a point and a level to a level; null where the unit is no unit of its dimension, or the quantity has no value there |
| `meet(left, right)` | `left & right` as a document of this load would write it (§3.3, §12.6), read in the load: a `MeetResult`, its `value` and its `errors`, each fault once and none the load said. A value met with a shape it was written against is that value, unchanged; the meet spends the load's budgets on counters of its own, so `budget` does not move, and a meet a budget stops is ⊥, its `errors` saying once which budget stopped it; and an error is said where the value it judges was written, or at no place beside a value the host built, and offers no edit |
| `unansweredDemands(value)` | the demands a value leaves unanswered (§4.3), as the load says them, each where the claim that writes its container was written, and none the load said; where a budget stops the walk, the error that says why |
| `fragments` | every fragment the load read, in load order, the standard library's first, each the very object you gave: a span's `fragmentIndex` is its place here |
| `budget` | what the load spent of its budgets, a `BudgetSpent`: its steps taken and left, and the error that says which ran out, where one did |

and takes a `LoadOptions`:

- `budgets` — the budgets of §11, `Budgets.DEFAULT` unless given. Raise them for a document you wrote (`Budgets.GENEROUS`); leave them alone for one that arrived. They judge your documents: the standard library's source is read and checked under the defaults, and what a document evaluates of it spends the document's budgets.
- `constants` — the oracles answered at load (§10.2, and [Formulas and oracles](#formulas-and-oracles) below).
- `imports` — the shelf: given a bundle's name, its fragments, or null where there is no such bundle, which is how `use` finds them (§2.8). An `IOException` it throws, `load` throws.
- `bundleName` — this bundle's own name, so that a `use` of itself is refused.
- `declarations` — declarations the host adds to the bundle's own: another load's, such as those of a fragment `~environment: ["dev", "prod"]` that the host keeps for itself.
- `standardLibrary` — `false` to load the fragments alone, or with `STANDARD_LIBRARY` in front of them, which loads as the library does.
- `tags` — the host's own tags (§8.1), each by its name, with a `TagParser` that gives a payload's canonical text, or null where the text is no payload of the tag. The load's runs read them too, so `mapOf("sku" to TagParser { … })` makes `` sku`ab-12` `` a `#sku`; a tag with a name no definition may have, or a primitive type's, makes `load` throw an `IllegalArgumentException`.
- `cancellation` — a `LoadCancellation`, asked now and then as the load spends its steps whether to go on: return to let it go on, or throw to cancel it, an `InterruptedException` or an unchecked exception, and `load` throws what yours threw. An editor passes its own check, such as IntelliJ's `ProgressManager::checkCanceled`, so typing interrupts a long load.

An `Evaluation` and its runs are used from one thread at a time. Your own code — the `imports` resolver, the `cancellation`, a `Lazy`, a `Supplier` or a `HostFunction` among the constants or a run's answers, and `ExportOptions`' functions — runs on the thread that called treadle, and each call of it is made once, even where treadle does the work again on a thread with a wider stack (§11): a resolver may read what its thread holds, such as an IDE's read lock. Where your thread is interrupted while treadle works on the wider stack, that work stops, and the call throws your `InterruptedException` with the thread's interrupt flag still set.

### Reading the value

**`value.toHost(options)`** is export (§12.1): the value as plain JVM data — `Map`, `List`, `String`, `Long` or `BigInteger`, `Double`, `Boolean` and `null` — with what describes left behind, defaults taken, and exact numbers kept exact: a fraction crosses as its text, `"1/3"`. A quantity crosses as `{value, unit}`, an axis's key as its text, `"mmHg"`, an instant as its POSIX milliseconds, and a colour as its canonical text, `"#ff8800"`. To take any of these through a function of your own, give `ExportOptions` an `exact`, a `quantity` (which also receives the power of each of its units, `{km=1, h=-1}`) or an `instant`; `sequence` receives a sequence's fields in order; `formula` decides what a formula exports as. Each is a `fun interface` (`ExactExport`, `QuantityExport`, `InstantExport`, `SequenceExport`, `FormulaExport`), so a lambda gives one in Kotlin or Java. A `Map` keeps a struct's order, so a struct needs no function of its own. `annotationsUnder` exports each struct's and sequence's annotations under a key you name, and a function of yours returns `ExportOptions.OMIT` to leave its part out. A value nothing of which crosses, a shape or ⊥, exports as `ExportOptions.OMIT` itself; `evaluation.toHost()` gives the root's map, or null where the root is ⊥.

What the `locale/` fragments write is stamped with their locales (§6.3), and crosses as its variants side by side — `name={en=Pancakes, es=Tortitas}`. A host reads the one for its reader with **`resolveText(value, tag)`**, or `resolveLocalized` for a value that is not text, by the lookup §6.4 requires: `zh-Hant-TW`, then `zh-Hant`, then `zh`, then a `lastResort` tag where one is given; where none of a value's locales fits, null. Text is what `#text` says it is: a string, which serves every reader; a value `~locale` stamped; or a struct written by hand with a string for each `#localeTag`, `{ en: "Pancakes", es: "Tortitas" }`. Any other value, `{ w: 1, h: 2 }` among them, `resolveLocalized` gives as it is. Both read a treadle `Value`, which knows what `~locale` stamped, so a host resolves before it exports. `localeTags(value)` lists the locales a value is written in, none for any other:

```kotlin
val pancakes = (evaluation.root as StructValue).fields.getValue("pancakes").value as StructValue
resolveText(pancakes.fields.getValue("name").value, "es-MX")   // Tortitas
```

A value's types are in `dev.everydaythings.treadle.value`, each read-only. Among them:

- `NumberValue`: its `exact` ratio, or a float.
- `StringValue`: its `value`.
- `QuantityValue`: its `number`, and its `unit` as treadle writes it, `km/h`.
- `AxisKeyValue`: an axis's key, `~pressure.mmHg`: its `axis`, and its `key` as treadle writes it.
- `StructValue`: its `fields`, and its `definitions` apart, by name without the `#`, each a `Definition` with its `name`, its `value` and its `span`. Each field is a `Binding`: its `value`, read on first use; `isRequired`, where a shape demands it and nothing has answered; `isUnfilled`, where only shapes wrote it and no claim fills it; `writtenSpans`, where each fragment wrote it, at its key, in load order; and its `docs`, its `///` comments.
- `Awaiting`: a definition's field computed from names the definition leaves open (`total: prep + cook`), which has no value until a struct it is met into gives them (§3.5).

`Value` is a sealed interface, so a `when` over it needs no `else`.

### Errors

A **`TreadleError`** is a value, never thrown:

| member | what it holds |
|---|---|
| `code` | an `ErrorCode`, one of SPEC Appendix C's (`ErrorCode.FIELD_NOT_ALLOWED`, …): its `text` the code as the conformance suite spells it, `ErrorCode.fromText` the other way, and `isBudget` true for a budget's exhaustion; treadle-js gives the same code for every case of the conformance suite, so a host can act on a kind of problem without reading the message |
| `path` | the field it is about, as a reference writes it, `pancakes.serves`, `#recipe.tags[0]`, `x.@label`, `$site.port`, and `""` for the root; null for an error in a source text — a character, a literal, the grammar, an import — which its span's fragment stands in for, and for an exhausted budget, a schema check and what is wrong with a call the host makes (§12.2); treadle-js gives the same path for every case of the conformance suite |
| `message` | what is wrong; one about a field starts with the field's path, `pancakes.serves: …` |
| `span` | where: its `fragment`, the very `Fragment` you gave, so the errors of two loads of one text are equal; its `line` and `column`, the column counting code points; `start` and `end`, offsets into the source in UTF-16 units; its `fragmentIndex`, its fragment's place in `evaluation.fragments`, `Span.HOST_FRAGMENT_INDEX` for a fragment of another load whose value was handed to this one; and its `bundle` and `placeName`, `B:main` for the fragment `main` of the bundle `use B` imports |
| `related` | notes on the other places it involves, each a `message` and a `span`: a conflict's other value, the shape that refuses a field, the demand left unanswered |

**`format()`** writes an error on one line, its code first, as `code: fragment:line:column: message` (`code: message` for one with no place, which `formatWithoutPlace()` writes of any error, for a reader that shows the place itself, as an editor does), and **`render()`** as above, with its source line, a tab shown as four spaces and a character no one can see by its code point, `\u{202E}`, the caret measured on that line. The code and the path are the normative part, or for an error in a source text the code and the fragment (§12.2). A load's errors come in the order of their places: those said of another load's fragment first, then by fragment in load order, then by line and column, those at one place in the order of their fields, and those with no place last. `pathText(path)` writes a path, each step a field's name or an item's index, as an error writes it, and `fragment.positionOf(offset)` gives the `Position`, a line and a column, of a UTF-16 offset into its source.

### Formulas and oracles

An **oracle** is a name the host answers, read with `$` (§10). One answered at load is a constant, handed to `load` in `LoadOptions.constants`, and a field its contract requires that the constant leaves out waits for a run. A value that reads an oracle answered only at a run — the time, a reader's choice — is a **formula**, which stays in the value until the host runs it. A **`Run(evaluation, answers)`** is one run (§10.4): `run.evaluate(formula)` evaluates each formula the host asks for, as often as it likes, with what that run's oracles answer. Either way, an answer is checked against the `$` contract that names it when the document reads it, and a refusal is said at the contract:

```treadle
// app.treadle
$site: { host: #string, port: #int & 1..65535 }
url:   "http://${$site.host}:${$site.port}/"
```

```kotlin
val evaluation = load(
    listOf(Fragment("app", File("app.treadle").readText())),
    LoadOptions(constants = mapOf("site" to mapOf("host" to "localhost", "port" to 8080))),
)
evaluation.toHost()   // {url=http://localhost:8080/} — a port of 80800 is out-of-range
```

The device is built in (§10.5): `load` answers `$device`'s settings from the platform — `zone` the IANA name of `ZoneId.systemDefault()`, or `UTC` where it is named by an offset alone; `locale` the BCP 47 tag of the default format `Locale`, less its extensions; and `region`, its `code` the locale's region, and its `firstDay`, `weekend` and `hours` that region's, from CLDR — and a run answers `now` from the system clock. A host answers any part itself, a setting in `LoadOptions(constants = mapOf("device" to mapOf("zone" to "Europe/Paris")))`, the time in a run's `mapOf("device" to mapOf("now" to now))`; the region's code follows the locale it answers, and the region's conventions its code. A run reads the host's time only where the document reads `$device.now`. With `ready: $device.now + pancakes.total` in the kitchen bundle, export can run each formula it meets:

```kotlin
val run = Run(evaluation)
evaluation.toHost(ExportOptions(formula = { formula ->
    run.evaluate(formula).value.toHost(ExportOptions(instant = Instant::ofEpochMilli))
}))
// {pancakes={…}, ready=<an Instant twenty-five minutes from now>}
```

`run.evaluate` returns a `RunResult`: the formula's `value`, ⊥ where the run's budget stopped it, and the `errors` evaluating it raised, each about a field named by its path from the root, as the formula's field is read (`c.n: 9 is outside 1..5`); `run.errors` holds everything the run has said, each once, and `run.budget` what it has spent. A run has one budget for everything it evaluates (§11), the load's unless its `RunOptions` give others. A run computes each formula once, and each call once for the same arguments; a call that reads nothing a run answers may be kept for every run of its evaluation, so that the next run reads it without computing it again. A value the host builds for an answer is **`evaluation.quantity(90, "km/h")`**, a quantity in a unit the bundle declares, **`instant(epochMillis)`**, an instant, or **`exact(numerator, denominator)`**, an exact number in lowest terms, such as `1/3`, which no host number writes; it is ⊥, `out-of-range` for a zero denominator and `budget-number-bits` past the number budget.

A constant or an answer is plain data, read as §12.6 says: a `Map` whose keys are strings is a struct, a `List` or an array a list; a `Lazy` or a `Supplier` is read only if the document reads it. A **`HostFunction`** among them is a function the host answers (§10.2). A contract declares one, `$fx: { rate(from, to): #number }`: its parameters say how many arguments a call passes, and its body is the shape each answer is held to. Each call's arguments arrive as `toHost` exports them, except an instant, which arrives as an `Instant`. A load or a run asks once for each set of arguments, a sequence's order part of them, and a function no contract declares takes whatever a call passes:

```kotlin
val rate = HostFunction { (from, to) -> rates.getValue("$from/$to") }
Run(evaluation, mapOf("fx" to mapOf("rate" to rate)))   // total: 40 * $fx.rate("EUR", "USD")
```

A `Lazy`, a `Supplier` or a `HostFunction` that throws is a host that cannot answer: what reads it is ⊥, a `host-failure` whose reason is the exception's message. A `BigDecimal` is held to the number budget of the load or run that reads it, by its digits, before it is built.

The host may call a function the document holds, too (§10.4): **`run.call(function, arguments)`** is what the call written in the document would be, its arguments read as answers are, and returns a `RunResult` as `evaluate` does. A call that reads nothing a run answers, with arguments that are scalars, may be kept for every run, as a call the document makes may. A host's answer cannot ask the run it answers: `call` or `evaluate` from inside it throws an `IllegalStateException`, and the answer fails.

```kotlin
// later(t, minutes): t + minutes * 1min
val later = (evaluation.root as StructValue).fields.getValue("later").value
run.call(later, listOf(instant(0), 90)).value   // instant`1970-01-01T01:30:00Z`
```

A value one load gave — a table, a function — may be handed to other loads and runs as a constant or an answer, and is read as it is: never copied or evaluated again (§12.6). So one evaluation of a large table serves every bundle that reads it:

```kotlin
val nutrition = load(nutritionFragments)
val table = listOf("table", "caloriesOf").associateWith { (nutrition.root as StructValue).fields.getValue(it).value }
load(fragments, LoadOptions(constants = mapOf("food" to table)))   // $food: { _: _ }   eggs: $food.caloriesOf("egg")
```

What in it reads an oracle reads the run that evaluates it, and an error in it names its own fragment. A document that writes such a value into a field of its own, `table: $food.table`, makes it part of its export, and its load walks it as its own; one that reads through the name reads only what it reads.

### Reflection

- **`describeDefinitions(evaluation)`** — the bundle's definitions as data (§12.3), the root's and each one written inside a container, a map by path (§12.2), `#recipe` or `menu.#course`, in the order the tree holds them: each one's `path`, its `scope`, the path of the container it is written in, its `name`, doc comment, annotations and type. A type is a `SchemaType`: `AnyValue`, `Scalar`, `Literal`, `Quantity`, `Range`, `Pattern`, `Measure`, `Key` (an axis's key, `~pressure.mmHg`: its `axis` and `key`), `Keys` (any key of an `axis`, `~pressure._`), `Formula`, `Reference` (a definition, by its `path`), `Struct`, `Sequence`, `ListOf` (its items, and its tail), `Union`, `All`, or `Unknown`, whose `note` says why: a shape met again inside itself, a range of quantities or instants, a function, or ⊥. A value that is a definition but for what annotations say is an `All` of the `Reference` and an open `Struct` of the fields they describe, each optional and `AnyValue`, carrying what they say; a union holds each definition it is written with as one `Reference` arm, a union one too. A struct's or a sequence's type carries its shape: whether it is closed (`isClosed`), each field, whether it is required, what it admits, its doc comment and annotations, and the shape's key rules, each its `pattern` or the `axis` whose keys it passes, with the type an admitted field must have, `AnyValue` for `_: _`, and conditional requirements. Annotations are data, each as `toHost` exports it. A schema-driven form or editor reads it at run time. `describeType(value, evaluation)` describes one value's shape the same way, a definition of the evaluation's by its path.
- **`annotationsOf(value, field)`** — a struct's own annotations, or those at one of its fields (§4.4); `annotationsOf(evaluation, "#recipe")` a definition's, by its path, whatever its value is; **`provenanceOf(value)`** — the paths of the definitions a struct was written against (§4.5).
- **`describeAxes(evaluation)`** — every axis as data (§12.3, §6.1), in declaration order, which for facets is nesting order (§6.4): a measure with its units, each unit's kind and its size in the measure's base — and an offset unit's zero, a logarithmic unit's decade — which is what a host converts with (§6.2); a facet with its keys, or the pattern they match.
- **`describeContracts(evaluation)`** — every oracle's contract as a shape (§12.3, §10.3), for a host that generates a contract from the oracles it provides or checks an answer before a load refuses it.

A load a budget stopped reflects nothing: no definition, contract, axis or annotation.

### Everything else

- **`checkSchema(evaluation, SchemaVersion(id, version))`** — the schema check (§12.4): one `schema-mismatch` error, or none.
- **`Pattern.compile(source, options)`** — treadle's pattern engine on its own (§8.2): a `Pattern`, compiled within `PatternOptions`' budgets, or a thrown `PatternException` (an `IllegalArgumentException`) saying what the portable subset refuses, with its `code` and the `offset` in the source where it is, null where the whole pattern is at fault. `pattern.matches(subject)` is `true` or `false`, or throws a `PatternException` whose `code` is `budget-pattern-steps` where matching takes more than the `patternSteps` the pattern was compiled within; two patterns of one source and one `patternSteps` are equal.
- **`takeDefaults(value)`** — the value with every default taken (§3.4), at every depth of what has been read; **`value.isAnswer`** — whether a value answers a demand (§4.3): a value, rather than a shape still waiting for one.
- **`fromHost(data, budgets)`** — plain data, as treadle reads a constant or an answer, within `budgets` (`Budgets.DEFAULT` unless given): a `BigDecimal` or a `Ratio` within its number budget, and data nested no deeper than its `depth`.
- **`STANDARD_LIBRARY`** — the standard library's fragments, in load order, for a host that loads them itself with `standardLibrary = false`: they load as the library does, `math`'s built-ins included.
- **`VERSION`** and **`LANGUAGE_VERSION`** — this implementation's version, and the language's it implements.
- **`parse(fragment, ParseOptions(budgets))`** and **`lex(fragment)`** — the syntax tree and the tokens, for an editor; a parse's `errors`, in the order of their places, also say where each pattern written whole is refused, which a load says only of a pattern it reads. `Expr.children()` and `Entry.expressions()` give what each node holds, in the order written. They are marked `@UnstableTreadleApi`: the tree is treadle-jvm's own representation, changes with the language, and is outside the compatibility promise below.

### treadle-js's names

Some things have other names or shapes in SPEC or in treadle-js, and each implementation has some the other has not:

| treadle-jvm | SPEC | treadle-js |
|---|---|---|
| `value.toHost(options)`, `evaluation.toHost()` | export (§12.1) | `toHost(value, options)` |
| `ExportOptions.OMIT`, since a Kotlin `null` crosses as JSON's `null` | — | `undefined`, where nothing crosses |
| none: a struct crosses as a `Map` that keeps its keys' order | — | `toHost`'s `struct` hook |
| `fromHost(data, budgets)`, a `Bottom` holding its `error` | what the host hands in (§12.6) | `fromHost(data, { budgets })`, a ⊥ holding its `error` where the data has no value |
| by its type: an `Int`, a `Long`, a `BigInteger` or a `BigDecimal` exact, a `Double` or a `Float` a float | what the host hands in (§12.6) | a JavaScript number exact where it is whole, `-0` as 0 and `2 ** 53` among them, unless its contract asks for `#float`, and a float where it has a fraction; a `bigint` exact |
| a `Lazy` or a `Supplier`, read only if the document reads it | an answer (§10.2) | a getter, read only where the document reads its name |
| `evaluation.quantity(value, unit)` | a quantity the host makes (§12.6) | `quantity(value, unit)`, which needs no evaluation |
| `color(text)` | a colour the host makes (§8.4, §12.6) | `color(text)` |
| `LoadOptions.tags`, each a `TagParser` | the host's own tags (§8.1) | `declarations.tags`, each parser a function |
| `tagged(tag, text)` | a value of its own tag the host makes, from its canonical text (§8.1, §12.6) | `tagged(tag, text)` |
| `Budgets.DEFAULT` | the default budgets (§11) | `DEFAULT_BUDGETS` |
| `Budgets.GENEROUS` | — | none: raise the budgets you need |
| `LoadOptions.cancellation` | — | none: a JavaScript host stops a load by ending the worker it runs in |
| `readBundle(directory)`, `isFragment(path)` | the directory form (§2.7) | none: the package reads no files, so it runs in a browser; a host reads them and `bundlesIn` sorts them into bundles |
| `bundlesIn(files)`, a `Map` of each path to its text | the bundles a tree of files holds (§2.7) | `bundlesIn(files)`, a list of `{ path, source }` |
| `Pattern.compile(source, PatternOptions(budgets))` | the pattern engine (§8.2) | `compilePattern(source, { budgets })` |
| `PatternException`, with `code` and `offset` | — | `PatternError`, with `code` and `offset` |
| `ErrorCode`, an enum: its `text`, `ErrorCode.fromText`, `isBudget` | the codes (Appendix C) | `ERROR_CODES`, each code a string |
| `error.format()`, `error.render()` | — | `formatError(error)`, `renderError(error, fragments)` |
| `error.formatWithoutPlace()` | — | none: `formatError` of an error with no place |
| `Span.HOST_FRAGMENT_INDEX` | a fragment another load read (§12.6) | `HOST_FRAGMENT_INDEX` |
| `fragment.positionOf(offset)` | — | none: a span carries its line and column |
| `pathText(path)` | — | none: a message names a field by its path |
| `evaluation.definitions` | — | the root struct's `definitions` map |
| `checkSchema(evaluation, SchemaVersion(id, version))` | the schema check (§12.4) | `checkSchema(evaluation, { id, version })` |
| `evaluation.verify()` | verification (§12.2) | `verify(evaluation)` |
| `evaluation.meet(left, right)`, which gives a `MeetResult` | the meet (§3.3) | `meet(evaluation, left, right)`, which gives a `MeetResult` |
| none | — | `LoadOptions.base`, a load built over one made before |
| `evaluation.unansweredDemands(value)` | the demands (§4.3) | `unansweredDemands(evaluation, value)` |
| `binding.isUnfilled`, `value.isAnswer` | the demands (§4.3) | `isUnfilled(binding)`, `isAnswer(value)` |
| `binding.writtenSpans` | load order (§2.7) | `writtenSpans(binding)` |
| none | scope (§3.5) | `bindingNamed(binding, name, { definition })` |
| none | scope (§3.5) | `namesRead(binding)` |
| `evaluation.formulas()` | — | none: `toHost`'s `formula` hook reaches each formula where export does |
| `evaluation.inUnit(quantity, unit)` | a quantity in a unit of its choosing (§6.2) | `inUnit(evaluation, quantity, unit)` |
| `evaluation.inBaseUnits(quantity)` | — | none: a quantity's exact number and the sizes `describeAxes` gives |
| `run.evaluate(formula)`, which takes a `FormulaValue` | a run (§10.4) | `run.evaluate(value)`, which gives a value that is no formula as it is |
| `run.errors` | — | none: each `RunResult` carries the errors of what it evaluated |
| `parse(fragment, ParseOptions(budgets))` and `lex(fragment)`, marked `@UnstableTreadleApi`: the tree is treadle-jvm's own | — | `parse(source, { budgets })`, `PARSE_TREE_FORMAT`, `ParseTreeFormatError`: a tree a host may hand back to `load` |
| none: each value's `toString()` | — | `inspect(value)` |
| none: they write and check a JavaScript host's TypeScript | — | `emitTypeScript(definitions, options)`, `compareShapes(definitions, mirror)` |
| none: one command line serves both implementations | — | `format(source)` and the `treadle` command |

## What it guarantees

- **Nothing a document says throws or hangs.** Malformed, hostile or merely expensive input is an error, never an exception or a `StackOverflowError`, on any thread: every resource a document could exhaust has its budget (§11), the parser reads on past a malformed entry (§12.2), and work a host thread's stack cannot hold is done again on a thread whose stack can, while your own code still runs on yours. What a load's or a run's value exports to, each container's annotations as `annotationsUnder` writes them included, is charged to its steps, so a value within its budgets exports in bounded size, its annotations too, and one its budget stopped has no value but ⊥. Your own code and its own mistakes do throw: what your resolver, cancellation or export functions throw comes back as it was thrown, an interrupted thread gets its `InterruptedException`, and a call the API refuses throws (a `PatternException`, an `IllegalArgumentException` for a budget below 0, an `IllegalStateException` for a run asked from its own answer).
- **Its own patterns.** A `` pattern`…` `` runs on treadle's own matcher, in time linear in the text it matches, never on `java.util.regex`, which answers `` pattern`(a+)+b` `` against forty `a`s by not returning (§8.2).
- **The same answers as treadle-js**: for every case of the conformance suite, the same value — exact numbers exact, and every float the same double — and the same errors, by code and path.
- **No runtime dependencies** but the Kotlin standard library. A host evaluates a stranger's source, and every dependency would be another party to trust with it. treadle's standard library ships inside the jar.
- **An API the build checks.** `api/treadle-jvm.api` records the public API, everything but what is marked `@UnstableTreadleApi`, and the build checks it; from 1.0, it changes only compatibly within a major version.

## Building and testing

```sh
git clone --recurse-submodules https://github.com/joshualibrarian/treadle-jvm.git
cd treadle-jvm
./gradlew build                  # compiles, runs the tests and the conformance suite, and checks the API and the formatting
./gradlew publishToMavenLocal    # dev.everydaythings:treadle from this tree, into ~/.m2
```

[CONTRIBUTING.md](CONTRIBUTING.md) says how to build, test and change treadle-jvm, how it moves to a new language version, and how it is released; [ARCHITECTURE.md](ARCHITECTURE.md) how it is built, and where each part lives; [SECURITY.md](SECURITY.md) how to report a way to break its guarantees.

## Licence

MIT — see [LICENSE](LICENSE).
