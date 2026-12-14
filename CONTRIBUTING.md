# Contributing to treadle-jvm

treadle-jvm implements a language that is decided elsewhere. A change to how treadle-jvm does something — a bug fixed, a message made clearer, a faster path — is a pull request here. A change to what a document means starts as an issue on the [treadle repository](https://github.com/joshualibrarian/treadle), is made there in SPEC.md and the conformance suite, and reaches treadle-jvm when a version of the language that makes it is tagged.

A contribution comes in under the MIT licence, as everything here is; there is nothing to sign.

## Building and testing

With JDK 21 or later (Gradle fetches a 21 toolchain to build with if the machine has none):

```sh
git clone --recurse-submodules https://github.com/joshualibrarian/treadle-jvm.git
cd treadle-jvm
./gradlew build                        # compiles, runs the tests and the conformance suite, and checks the API and the formatting
./gradlew spotlessApply                # formats every Kotlin file and build script as ktlint says, under .editorconfig
./gradlew build -PspecDir=../treadle   # the same, against a working tree of the language
./gradlew build -PtestJava=25          # the tests on another JDK than the one it is built with
./gradlew test --tests '*MeetLawsTest' -PmeetLawCases=20000 -PmeetLawSeed=7   # the meet's laws, searched wider
./gradlew publishToMavenLocal          # the jar, into ~/.m2, as dev.everydaythings:treadle
```

```
spec/              the treadle language repository, a git submodule pinned to a tag
api/               the public API, as the build checks it (treadle-jvm.api)
src/main/kotlin/   the implementation (ARCHITECTURE.md); the jar carries spec/core/ with it
src/test/kotlin/   the tests, by subject, each in the package of the code it tests: HostileInputTest, StackTest, MeetLawsTest and the conformance suite's runners among them
src/test/java/     JavaHostTest: the API as a Java host calls it
```

[ARCHITECTURE.md](ARCHITECTURE.md) says how treadle-jvm is built, and where each part of it lives.

The tests that matter most are the language's own: the standard library, the conformance suite's patterns and documents, and the examples. They always run, and a checkout without `spec/` fails them (ARCHITECTURE.md, principle 13).

## What this repository keeps to

- **Parity with treadle-js.** The same document means the same thing in both: the same value, and the same errors, each by its code and its path. The conformance suite is how that is checked, so a change in behaviour here has its counterpart in treadle-js, and a case in the conformance suite. A message follows the treadle repository's rules ([How an error is worded](https://github.com/joshualibrarian/treadle/blob/master/CONTRIBUTING.md#how-an-error-is-worded)).
- **Nothing a document says throws or hangs.** Hostile input — deep, long, expensive, malformed — is an error, inside the budgets of SPEC §11, never an exception or a `StackOverflowError`, on any thread. Every public entry point runs inside one stack guard (`HostStack.kt`), which does the work again on a wide stack where the host's could not hold it, and calls the host's own code on the host's thread, through `onHostThread`. `HostileInputTest`, `StackTest`, `BudgetsTest`, `ParserTest.Depth` and `ConformancePatternsTest` hold a case for each way of trying it, and a new way found is a new case among them.
- **The public API changes on purpose.** `api/treadle-jvm.api` is the API the build checks against (`checkLegacyAbi`, part of `check`). A change to it is made with `./gradlew updateLegacyAbi` and reviewed in the diff. What a host does not call is `internal`; the syntax tree and the tokens are public for editors but marked `@UnstableTreadleApi`, which the dump leaves out.
- **No runtime dependencies** but the Kotlin standard library, built against its 2.0 API: a host evaluates a stranger's source, and [heddle](https://github.com/joshualibrarian/heddle), the plugin for IntelliJ-based IDEs, loads this jar on the IDE's own standard library.
- **The compiler is the reviewer.** The syntax tree and the values are sealed hierarchies, the API is `explicitApi()`, and warnings are errors, so a new kind of value breaks, at compile time, every `when` that must learn about it. Keep it that way rather than reaching for an `else`.
- **Comments are few.** Names say what a thing is; a comment says only what a name cannot — a reason or a SPEC section — in one line. Public API carries a one-line KDoc.
- **The build stays clean**: CI runs `./gradlew build --warning-mode fail`, so a Gradle deprecation is a failure.
- **One format.** ktlint formats the Kotlin, in its `intellij_idea` style at 140 columns, as `.editorconfig` sets it, and `check` fails on a file it would change; `./gradlew spotlessApply` formats them all.
- **The tests are laid out by subject**, a file to a subject, named as treadle-js names its file for the same subject where it has one (`ReflectTest` and `reflect.test.ts`). A test says what the conformance suite cannot — the API's types, spans as objects, threads and stacks, a host's callbacks — and each rule of what a document means has its case in the conformance suite.
- **`DisplayWidthTables.kt` is generated** from a copy of Unicode's Character Database: `./gradlew generateDisplayWidth -Pucd=<dir>` (`gradle/display-width.gradle.kts`) writes it from that directory's `EastAsianWidth.txt` and `extracted/DerivedGeneralCategory.txt`, and names the Unicode version it read. Never edit it by hand; ktlint leaves it alone.

## Moving to a new language version

```sh
git -C spec fetch --tags && git -C spec checkout <tag>
./gradlew build       # make it pass, the new conformance cases included
```

then set `version` in `gradle.properties` and commit it with `spec` and the rest. treadle-jvm is versioned with the language to the minor: treadle-jvm X.Y.Z implements treadle X.Y, and its patch number is its own. To work on a language change before it is tagged, build against a working tree of the treadle repository instead of the pin, with `-PspecDir`: its standard library goes into the jar, and its conformance suite runs.

## Releasing

A tag `vX.Y.Z` runs `.github/workflows/release.yml`, which builds and uploads the version to the Maven Central Portal, signed, for its release to be confirmed there. It reads four repository secrets: `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), and `SIGNING_KEY` and `SIGNING_KEY_PASSWORD` (an ASCII-armoured PGP key). Locally the same Gradle properties — `mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, `signingInMemoryKeyPassword` — do the same; without a signing key nothing is signed, which is what `publishToMavenLocal` wants. The javadoc jar is Dokka's, the sources jar the build's own.
