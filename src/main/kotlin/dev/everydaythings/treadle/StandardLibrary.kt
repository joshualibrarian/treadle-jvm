package dev.everydaythings.treadle

import dev.everydaythings.treadle.eval.withMathBuiltIns
import dev.everydaythings.treadle.syntax.Document
import dev.everydaythings.treadle.syntax.ParsedFragment
import dev.everydaythings.treadle.syntax.Parser
import java.util.Collections

/** The standard library, the language's `core` fragments, copied into this jar when it is built (SPEC §12.5). */
internal object StandardLibrary {
    val fragments: List<Fragment> = Build.STANDARD_LIBRARY.mapIndexed { place, name ->
        val path = "/treadle/core/$name.treadle"
        val source = StandardLibrary::class.java.getResourceAsStream(path)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("$path is missing from the classpath: treadle-jvm was built without its spec/ submodule")
        // A load reads the library ahead of the host's fragments (SPEC §12.5), so its places are fixed.
        Fragment(name, source).also { it.placeInLoad = place }
    }.let(Collections::unmodifiableList)

    private val names: Set<String> = fragments.mapTo(HashSet()) { it.name }

    /** The fragment whose `math` struct holds the built-ins (SPEC §5.4, §7.5). */
    const val MATH: String = "math"

    /** Whether the library is, by name, exactly [bundle]'s fragments: then they are the library, with nothing ahead of it (SPEC §12.5). */
    fun isExactly(bundle: List<Fragment>): Boolean = bundle.size == names.size && bundle.mapTo(HashSet()) { it.name } == names

    /** Whether the library wrote [span]: its source is read under the default budgets, whatever a host gives (SPEC §11). */
    fun wrote(span: Span): Boolean = span.placed?.let(::isOwn) == true

    /** Whether [fragment] is one of the library's: its name and its text are, however a host handed it over (SPEC §12.5). */
    fun isOwn(fragment: Fragment): Boolean = fragment.bundle == null && fragment in fragments

    /** One of the library's fragments read by [parse], at the default budgets, its `math` with the built-ins (SPEC §5.4, §11, §12.5). */
    fun read(fragment: Fragment, parse: (Fragment, Budgets) -> Document): Document {
        val document = parse(fragment, Budgets.DEFAULT)
        return if (fragment.name == MATH) withMathBuiltIns(document) else document
    }

    @Volatile
    private var cached: List<ParsedFragment>? = null

    /** The library parsed once, whatever a host sets (SPEC §12.5); null where this thread's stack cut it short. */
    fun parsed(): List<ParsedFragment>? {
        cached?.let { return it }
        var cutShort = false
        val read = fragments.map { fragment ->
            val document = read(fragment) { own, budgets ->
                val reading = Parser.read(own, Errors(), budgets)
                if (reading.cutShort) cutShort = true
                reading.document
            }
            ParsedFragment(fragment, document)
        }
        return if (cutShort) null else read.also { cached = it }
    }
}
