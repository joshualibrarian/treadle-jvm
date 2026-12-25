package dev.everydaythings.treadle.syntax

import dev.everydaythings.treadle.Budget
import dev.everydaythings.treadle.Budgets
import dev.everydaythings.treadle.ErrorCode
import dev.everydaythings.treadle.Errors
import dev.everydaythings.treadle.Fragment
import dev.everydaythings.treadle.Span
import dev.everydaythings.treadle.TreadleError
import dev.everydaythings.treadle.clipped
import dev.everydaythings.treadle.counted
import dev.everydaythings.treadle.keyText
import dev.everydaythings.treadle.nestedTooDeep
import dev.everydaythings.treadle.quoted
import dev.everydaythings.treadle.resemblance
import dev.everydaythings.treadle.stringText
import dev.everydaythings.treadle.syntax.TokenKind.AMPERSAND
import dev.everydaythings.treadle.syntax.TokenKind.AND_AND
import dev.everydaythings.treadle.syntax.TokenKind.AT
import dev.everydaythings.treadle.syntax.TokenKind.CARET
import dev.everydaythings.treadle.syntax.TokenKind.CLOSE_BRACE
import dev.everydaythings.treadle.syntax.TokenKind.CLOSE_BRACKET
import dev.everydaythings.treadle.syntax.TokenKind.CLOSE_PAREN
import dev.everydaythings.treadle.syntax.TokenKind.COLON
import dev.everydaythings.treadle.syntax.TokenKind.COMMA
import dev.everydaythings.treadle.syntax.TokenKind.DOC_COMMENT
import dev.everydaythings.treadle.syntax.TokenKind.DOLLAR
import dev.everydaythings.treadle.syntax.TokenKind.DOT
import dev.everydaythings.treadle.syntax.TokenKind.DOT_DOT
import dev.everydaythings.treadle.syntax.TokenKind.ELLIPSIS
import dev.everydaythings.treadle.syntax.TokenKind.END
import dev.everydaythings.treadle.syntax.TokenKind.EQUALS
import dev.everydaythings.treadle.syntax.TokenKind.EQUAL_EQUAL
import dev.everydaythings.treadle.syntax.TokenKind.EXCLAMATION
import dev.everydaythings.treadle.syntax.TokenKind.GREATER
import dev.everydaythings.treadle.syntax.TokenKind.GREATER_EQUAL
import dev.everydaythings.treadle.syntax.TokenKind.HASH
import dev.everydaythings.treadle.syntax.TokenKind.LESS
import dev.everydaythings.treadle.syntax.TokenKind.LESS_EQUAL
import dev.everydaythings.treadle.syntax.TokenKind.MINUS
import dev.everydaythings.treadle.syntax.TokenKind.MULTILINE_STRING
import dev.everydaythings.treadle.syntax.TokenKind.NAME
import dev.everydaythings.treadle.syntax.TokenKind.NEWLINE
import dev.everydaythings.treadle.syntax.TokenKind.NOT_EQUAL
import dev.everydaythings.treadle.syntax.TokenKind.NUMBER
import dev.everydaythings.treadle.syntax.TokenKind.OPEN_BRACE
import dev.everydaythings.treadle.syntax.TokenKind.OPEN_BRACKET
import dev.everydaythings.treadle.syntax.TokenKind.OPEN_PAREN
import dev.everydaythings.treadle.syntax.TokenKind.OR_OR
import dev.everydaythings.treadle.syntax.TokenKind.PERCENT
import dev.everydaythings.treadle.syntax.TokenKind.PIPE
import dev.everydaythings.treadle.syntax.TokenKind.PLUS
import dev.everydaythings.treadle.syntax.TokenKind.QUESTION
import dev.everydaythings.treadle.syntax.TokenKind.REFUSED
import dev.everydaythings.treadle.syntax.TokenKind.SLASH
import dev.everydaythings.treadle.syntax.TokenKind.STAR
import dev.everydaythings.treadle.syntax.TokenKind.STRING
import dev.everydaythings.treadle.syntax.TokenKind.SUPERSCRIPT
import dev.everydaythings.treadle.syntax.TokenKind.TAGGED
import dev.everydaythings.treadle.syntax.TokenKind.TILDE
import dev.everydaythings.treadle.value.identitySet
import dev.everydaythings.treadle.writtenText

/** Tokens to a [Document] by recursive descent, step by step as SPEC Appendix A.2 writes the grammar. */
internal class Parser private constructor(
    private val fragment: Fragment,
    private val cursor: TokenCursor,
    private val errors: Errors,
    private val entryErrors: EntryErrors,
    /** The budgets each root entry's fresh [budget] is made from. */
    private val budgets: Budgets,
    private var budget: Budget,
    /** Where each `${` of the fragment closes, as its first lexing found, so each is scanned once (SPEC §11). */
    private val interpolationEnds: InterpolationEnds,
    /** Reading an interpolation, whose text ends at its `}`. */
    private val inInterpolation: Boolean = false,
    /** Where the root entry being read first reached past `depth`, shared with the interpolations read inside it (SPEC §11). */
    private val depthPassed: DepthPassed = DepthPassed(),
) {
    /** The shallowest depth a root entry was read again at, where the host's stack gave out on it ([readWithinStack]). */
    private var cutAtDepth: Int? = null

    /** The token that would have opened a level past `depth`, where reading a root entry reaches one (SPEC §11). */
    private class DepthPassed {
        var at: Span? = null
    }

    /** The fragment's first token past blank lines and doc comments. */
    private val opening: Token = generateSequence(0) { it + 1 }.map(cursor::tokenAt)
        .first { it.kind != TokenKind.NEWLINE && it.kind != TokenKind.DOC_COMMENT }

    /** A fragment's tree, and the depth this thread's stack cut its reading to, where it did ([rootEntry]). */
    class Reading(val document: Document, val cutAtDepth: Int?) {
        /** The caller should read the fragment again on a wider stack. */
        val cutShort: Boolean get() = cutAtDepth != null
    }

    companion object {
        fun read(fragment: Fragment, errors: Errors, budgets: Budgets = Budgets.DEFAULT): Reading {
            val interpolationEnds = InterpolationEnds()
            val lexed = Lexer(fragment, interpolationEnds = interpolationEnds).lex()
            lexed.inComments.forEach(errors::report)
            val read = Errors(each = true)
            val entryErrors = EntryErrors(read, lexed.refused)
            val cursor = TokenCursor(lexed.tokens, halting = entryErrors)
            val parser = Parser(fragment, cursor, read, entryErrors, budgets, Budget.ofSource(budgets), interpolationEnds)
            val document = parser.document()
            errors.reportEach(read.all)
            return Reading(document, parser.cutAtDepth)
        }
    }

    private fun document(): Document {
        val start = cursor.peek()
        val entries = entries(Container.ROOT).entries
        entryErrors.reportUnclaimed()
        return Document(entries, spanFrom(start))
    }

    /** Where an entry list is, which decides what entries it may hold (SPEC Appendix A.2). */
    private enum class Container(val closer: TokenKind) {
        ROOT(END),
        STRUCT(CLOSE_BRACE),
        SEQUENCE(CLOSE_BRACKET),
        TEMPLATE(CLOSE_BRACE),

        /** A template that gives a sequence its entries, which holds what a sequence holds (SPEC §2.4, §7.2). */
        SEQUENCE_TEMPLATE(CLOSE_BRACE),
        ;

        /** What a comprehension's or a conditional entry's template is read as here. */
        val template: Container get() = if (this == SEQUENCE || this == SEQUENCE_TEMPLATE) SEQUENCE_TEMPLATE else TEMPLATE
    }

    /** One entry or item as [separated] read it, and its one error where it is malformed (SPEC §12.2). */
    private class Separated<T>(val value: T?, val error: TreadleError?)

    /** Entries or items up to [closer], each an [OpenEntry] owning its text and separator (SPEC §12.2), [leftTheGrammar] if said. */
    private fun <T : Any> separated(closer: TokenKind, leftTheGrammar: (T) -> Boolean, readOne: (OpenEntry) -> T?): List<Separated<T>> {
        val read = arrayListOf<Separated<T>>()
        separators()
        while (!endsHere(closer)) {
            val start = cursor.position
            val entry = entryErrors.begin(if (start > 0) cursor.previous.span.end else 0)
            val value = readOne(entry)
            // An exhausted budget unwinds to the root entry, whose error the exhaustion is.
            if (budget.isExhausted) {
                entryErrors.abandon(entry)
                break
            }
            if (!entry.stopped) {
                when {
                    cursor.position == pastDocComments(start) -> syntaxError(
                        cursor.peek().span,
                        "${found(cursor.peek())} cannot start an entry" + startHint(),
                    )
                    atEntryEnd(closer) -> Unit
                    // A value that left the grammar inside has said why; what follows it is skipped with it.
                    value != null && leftTheGrammar(value) -> skipRestOfEntry(closer, start)
                    else -> syntaxError(cursor.peek().span, "a `,` or a line break is missing before ${found(cursor.peek())}")
                }
            }
            if (entry.stopped) skipFailedEntry(entry, closer, start)
            entryErrors.end(entry, cursor.peek().span.end)
            read.add(Separated(value, entry.error))
            separators()
        }
        return read
    }

    /** What a token that cannot start an entry likely meant: a fragment written as a JSON object, or a line continuing the one above. */
    private fun startHint(): String {
        val token = cursor.peek()
        return when {
            token === opening && token.kind == OPEN_BRACE -> " — drop the braces around the whole fragment"
            // An operator cannot start an entry: a line that begins with one meant to continue the line above.
            token.kind in INFIX_OPERATORS && cursor.previous.kind == NEWLINE -> " — to continue the expression above, wrap it in `( )`"
            else -> ""
        }
    }

    /** Whether what an entry ends with left the grammar inside, and has said why: its value, shape or body is ⊥ (SPEC §12.2). */
    private fun leftTheGrammar(entry: Entry): Boolean = when (entry) {
        is Field -> pathEnd(entry).let { it.value is Invalid || (it.value as? FunctionLiteral)?.body is Invalid }
        is ContractEntry -> entry.shape is Invalid
        is AxisEntry.Declaration -> entry.value is Invalid
        is KeyRuleEntry -> entry.shape is Invalid
        is AxisEntry.Selection, is RequirementEntry, is GeneratorEntry, is UseEntry -> false
    }

    /** Whether a run of entries ends here: at its [closer], the end, or the closer of a bracket around it. */
    private fun endsHere(closer: TokenKind): Boolean {
        val next = cursor.peek().kind
        if (next == closer || next == END) return true
        return closer != END && next in CLOSERS && cursor.atCloserOfOpenBracket()
    }

    private fun separators() {
        while (cursor.at(NEWLINE) || cursor.at(COMMA)) cursor.next()
    }

    private fun atEntryEnd(closer: TokenKind): Boolean =
        cursor.peek().kind.let { it == NEWLINE || it == COMMA || it == closer || it == END }

    /** Skips a failed entry from its raw [start], its brackets counted, and on from where reading reached if further (SPEC §12.2). */
    private fun skipFailedEntry(entry: OpenEntry, closer: TokenKind, start: Int) {
        val reached = cursor.position
        entry.stopped = false
        cursor.position = start
        // The skip starts at the entry's own level, after its doc comments.
        docComments()
        skipRestOfEntry(closer, start)
        if (reached <= cursor.position) return
        cursor.position = reached
        skipRestOfEntry(closer, start)
    }

    /** Skips to the end of the entry begun at raw [start]: a separator outside its brackets, or a closer of one around it (SPEC §12.2). */
    private fun skipRestOfEntry(closer: TokenKind, start: Int) {
        var unclosed = false
        while (!cursor.at(END)) {
            val kind = cursor.peek().kind
            when {
                kind in CLOSERS -> {
                    if (closer != END && cursor.atCloserOfBracketOpenedBefore(start)) return
                    if (!unclosed && kind == closer) return
                    cursor.next()
                }
                // A bracket it leaves unclosed takes the rest of its container.
                kind in OPENERS -> if (!cursor.skipBracketed()) {
                    unclosed = true
                    cursor.next()
                }
                !unclosed && (kind == NEWLINE || kind == COMMA) -> return
                else -> cursor.next()
            }
        }
    }

    /** An entry list's entries, a malformed field's as ⊥, and its first error where every entry is malformed. */
    private class EntryList(val entries: List<Entry>, val everyEntryMalformed: TreadleError?)

    private fun entries(container: Container): EntryList {
        val read = separated(container.closer, ::leftTheGrammar) { open ->
            if (container == Container.ROOT) rootEntry(open) else entry(container)
        }
        val entries = read.mapNotNull { one ->
            val entry = one.value
            when {
                one.error == null -> entry
                // A malformed entry binds only its field, as ⊥; with a computed key, nothing at all (SPEC §12.2).
                entry is Field && entry.key !is ComputedKey -> malformed(entry, one.error)
                else -> null
            }
        }
        val firstMalformed = read.firstNotNullOfOrNull { it.error }
        val wellFormed = read.any { it.error == null && it.value != null }
        return EntryList(entries, if (wellFormed) null else firstMalformed)
    }

    /** The field as ⊥ with [error], dropping its `?` and `=`, since nothing of it is evaluated; a path's, its last key's (SPEC §2.3, §12.2). */
    private fun malformed(field: Field, error: TreadleError): Field {
        val nesting = field.value.takeIf { field in pathNestings } as? StructLiteral
            ?: return field.copy(value = Invalid(error, field.value.span), optionalSpan = null, isEdit = false, isMalformed = true)
        return field.copy(value = nesting.copy(entries = listOf(malformed(nesting.entries.single() as Field, error))))
    }

    /** The fields a path's keys before its last write, its nesting (SPEC §2.3). */
    private val pathNestings = identitySet<Field>()

    /** The field [field] writes at its path's end: itself, where it is no path's nesting (SPEC §2.3). */
    private fun pathEnd(field: Field): Field =
        if (field in pathNestings) pathEnd((field.value as StructLiteral).entries.single() as Field) else field

    /** One root entry on its own budget: past `depth` it is malformed, and the next is read on a fresh one (SPEC §11). */
    private fun rootEntry(entry: OpenEntry): Entry? {
        val start = cursor.position
        budget = Budget.ofSource(budgets)
        depthPassed.at = null
        val read = readWithinStack(entry)
        if (!budget.isExhausted) return read
        // A character refused before the depth ran out is the entry's first error, claimed where it ends (SPEC §12.2).
        val passedAt = depthPassed.at ?: cursor.tokenAt(start).span
        entryErrors.reportTooDeep(entry, TreadleError(ErrorCode.BUDGET_DEPTH, tooDeep(), passedAt), passedAt.start)
        skipFailedEntry(entry, END, start)
        budget = Budget.ofSource(budgets)
        return read
    }

    /** The root entry, read again at half the depth it reached where the host's stack gives out (SPEC §11). */
    private fun readWithinStack(entry: OpenEntry): Entry? {
        val start = cursor.position
        val said = errors.size
        while (true) {
            try {
                return entry(Container.ROOT)
            } catch (overflow: StackOverflowError) {
                // Overflowing before any descent is the host's fault: no depth is short enough to help.
                val deepest = budget.deepest
                if (deepest == 0) throw overflow
                cursor.position = start
                entryErrors.rewind(entry)
                errors.truncate(said)
                // Half, not one short: a class initializer the stack cuts short stays broken for the JVM's life.
                budget = Budget.ofSource(budgets.withDepth(deepest / 2))
                depthPassed.at = null
                cutAtDepth = minOf(cutAtDepth ?: Int.MAX_VALUE, deepest / 2)
            }
        }
    }

    /** Why reading stopped past `depth`, naming the host's stack where that cut the depth. */
    private fun tooDeep(): String = when {
        budget.budgets.depth < budgets.depth -> nestedTooDeep("this text").message
        else -> "this text nests deeper than ${counted(budgets.depth, "level")}"
    }

    /** One level deeper, the next token opening it; false past `depth`, where that token is kept as the place to say so. */
    private fun enterLevel(): Boolean {
        if (budget.enterDepth()) return true
        if (depthPassed.at == null) depthPassed.at = cursor.peek().span
        return false
    }

    private fun entry(container: Container): Entry? {
        val firstDoc = cursor.peek()
        val docs = docComments()
        // A doc comment documents the entry after it (SPEC §2.2); at a container's end there is none.
        if (docs.isNotEmpty() && (cursor.at(container.closer) || cursor.at(END))) {
            syntaxError(firstDoc.span, "a doc comment with no entry after it — write `//` for a note")
            return null
        }
        val start = cursor.peek()
        // A root's own form elsewhere is refused at its first token, and what it holds is not read (SPEC §12.2).
        val rootOnly = rootOnlyForm().takeIf { container != Container.ROOT }
        if (rootOnly != null) {
            syntaxError(start.span, "${rootOnly.named} is written only at a fragment's root")
            return null
        }
        return when {
            isContractEntry() -> contractEntry(docs)
            isAxisEntry() -> axisEntry(docs)
            isUseEntry() -> useEntry(docs)
            isRequirementEntry() -> held(Form.REQUIREMENT, container) { requirementEntry(docs) }
            cursor.at(ELLIPSIS) -> refuseEllipsis(container)
            isAnyKeyRule() -> held(Form.KEY_RULE, container) { anyKeyRule(docs) }
            isPatternKeyRule() -> held(Form.KEY_RULE, container) { patternKeyRule(docs) }
            cursor.at(OPEN_BRACKET) && closesThenColon(cursor.position) -> refuseBracketKeyRule()
            isIterationAhead("for") -> forEntry(docs, container)
            isIfEntry() -> ifEntry(docs, container)
            // A `?` that begins a line continues the expression above, which the entry's start says (SPEC §2.2).
            cursor.at(QUESTION) && cursor.previous.kind != NEWLINE ->
                refusedEntry("a conditional requirement's field is an identifier — write `?name:`")
            cursor.at(EXCLAMATION) -> refusedEntry("`!` negates only a pattern key rule — write ``!pattern`…`:``")
            else -> field(docs, container)
        }
    }

    /** An entry its first token cannot start, refused there for [why]. */
    private fun refusedEntry(why: String): Entry? {
        syntaxError(cursor.peek().span, why)
        return null
    }

    /** The forms of entry only a fragment's root holds, as SPEC Appendix A.2 names them. */
    private enum class RootOnly(val named: String) { CONTRACT("a contract"), AXIS("an axis"), USE("`use`") }

    /** The forms of entry whose place in a container is judged, as SPEC Appendix A.2 names them after "a". */
    private enum class Form(val noun: String) {
        REQUIREMENT("conditional requirement"),
        KEY_RULE("key rule"),
        DEFINITION("definition"),
        ANNOTATION("annotation"),
        FUNCTION("function"),
    }

    /** The form of the entry ahead that only a fragment's root holds; null for any other. */
    private fun rootOnlyForm(): RootOnly? = when {
        isContractEntry() -> RootOnly.CONTRACT
        isAxisEntry() -> RootOnly.AXIS
        isUseEntry() -> RootOnly.USE
        else -> null
    }

    /** Why an entry of [form] cannot be in [container]; null where it may (SPEC Appendix A.2). */
    private fun misplacement(form: Form, container: Container): String? = when (container) {
        Container.ROOT, Container.STRUCT -> null
        Container.SEQUENCE -> sequenceRefusal(form)
        Container.TEMPLATE -> when (form) {
            Form.FUNCTION -> null
            else -> "a template holds no ${form.noun} — only fields, functions, comprehensions and conditional entries"
        }
        Container.SEQUENCE_TEMPLATE -> "a sequence's template holds no ${form.noun} — only fields, comprehensions and conditional entries"
    }

    private fun sequenceRefusal(form: Form): String? = when (form) {
        Form.REQUIREMENT, Form.FUNCTION, Form.DEFINITION -> "a sequence holds no ${form.noun} — write it in a struct"
        Form.KEY_RULE, Form.ANNOTATION -> null
    }

    /** The error of an entry of [form] where [container] cannot hold one, said at its first token before it is read (SPEC §12.2). */
    private fun misplaced(form: Form?, container: Container): TreadleError? =
        form?.let { misplacement(it, container) }?.let { refusedAt(cursor.peek(), it) }

    /** The entry [read] reads, where [container] holds an entry of [form]. */
    private inline fun held(form: Form, container: Container, read: () -> Entry?): Entry? =
        if (misplaced(form, container) != null) null else read()

    /** The form of the field ahead, by its sigil or a `(` after its name; `@name(` is an annotation, never a function. */
    private fun fieldFormAhead(): Form? = when (cursor.peek().kind) {
        AT -> Form.ANNOTATION
        HASH -> Form.DEFINITION
        NAME, STRING -> Form.FUNCTION.takeIf { cursor.peek(1).kind == OPEN_PAREN }
        else -> null
    }

    private fun docComments(): List<String> {
        val docs = arrayListOf<String>()
        while (cursor.at(DOC_COMMENT)) {
            docs.add(cursor.next().text.removePrefix("///").trim())
            cursor.accept(NEWLINE)
        }
        return docs
    }

    /** Where the entry at raw [index] starts past its doc comments, as [docComments] reads them. */
    private fun pastDocComments(index: Int): Int {
        var past = index
        while (cursor.kindAt(past) == DOC_COMMENT) {
            past++
            if (cursor.kindAt(past) == NEWLINE) past++
        }
        return past
    }

    /** `$` opens a contract, whatever follows it: nothing else may (SPEC §10.3). */
    private fun isContractEntry(): Boolean = cursor.at(DOLLAR)

    private fun contractEntry(docs: List<String>): Entry? {
        val start = cursor.next()
        val nameToken = sigilName("an oracle", "$") ?: return null
        reserved(nameToken, Named.CONTRACT)
        val name = nameToken.text
        cursor.accept(QUESTION)?.let { refusedAt(it, "a contract is never optional — write ${quoted("\$$name:")}") }
        // A shape is never replaced (SPEC §9): `$c =` is read whole, refused, and declares nothing (SPEC §12.2).
        val edit = cursor.accept(EQUALS)
        if (edit != null) {
            refusedAt(edit, "a contract is never replaced — write ${quoted("\$$name:")}")
        } else {
            expect(COLON)
        }
        // A contract is any shape, `$port: #int & 1..65535` as much as a struct (SPEC §10.3).
        val shape = expression()
        return ContractEntry(name, nameToken.span, shape, spanFrom(start), docs)
    }

    /** `~` opens an axis in entry position, whatever follows it, so a misspelt one is refused as one. */
    private fun isAxisEntry(): Boolean = cursor.at(TILDE)

    private fun axisEntry(docs: List<String>): Entry? {
        val start = cursor.next()
        val nameToken = sigilName("an axis", "~") ?: return null
        reserved(nameToken, Named.AXIS)
        val name = nameToken.text
        val nameSpan = nameToken.span
        // `~name { … }` lacks its colon, so the entry is malformed and declares nothing (SPEC §2.2, §12.2).
        if (cursor.at(OPEN_BRACE)) {
            val value = invalid(cursor.peek().span, "a `:` is missing between ${quoted("~$name")} and `{`")
            return AxisEntry.Declaration(name, nameSpan, value, spanFrom(start), docs)
        }
        // An axis is declared, never replaced or optional (SPEC §6.1): read whole, refused, and declaring nothing.
        if (cursor.at(EQUALS) || cursor.at(QUESTION)) {
            val mark = cursor.next()
            refusedAt(mark, "an axis is never ${if (mark.kind == EQUALS) "replaced" else "optional"} — write ${quoted("~$name:")}")
            if (mark.kind == QUESTION) cursor.accept(COLON)
            expression()
            return null
        }
        expect(COLON)
        val before = cursor.position
        val value = expression()
        // Only a lone plain string token selects (SPEC §6.1); `("es")` and anything else declares.
        val oneStringToken = cursor.position == before + 1 && cursor.kindAt(before) == STRING
        val key = if (oneStringToken) (value as? StringLiteral)?.literal else null
        return if (key != null) {
            AxisEntry.Selection(name, nameSpan, key, spanFrom(start), docs)
        } else {
            AxisEntry.Declaration(name, nameSpan, value, spanFrom(start), docs)
        }
    }

    /** `use` before a name, bare or quoted, imports a bundle (SPEC §2.8); `use:` stays an ordinary field. */
    private fun isUseEntry(): Boolean = cursor.atName("use") && (cursor.peek(1).kind == NAME || cursor.peek(1).kind == STRING)

    private fun useEntry(docs: List<String>): Entry? {
        val start = cursor.next()
        val bundleSpan = cursor.peek().span
        // A bundle's name is the host's, so it may be quoted for a hyphen or dot, and never interpolates (SPEC §2.8).
        val bundle = if (cursor.at(STRING)) {
            val quoted = cursor.next()
            val name = literalOf(quoted)
            if (name == null) {
                refusedAt(quoted, "a bundle's name does not interpolate — write it as it is spelt")
                return null
            }
            // A name is NFC however it is written, quoted or not (SPEC §2.1).
            foldName(name)
        } else {
            cursor.next().text
        }
        if (!cursor.at(OPEN_PAREN)) return UseEntry(bundle, bundleSpan, spanFrom(start), docs)
        // `use B (a, b)` is reserved: read whole for one error, and the entry imports nothing (SPEC §12.2).
        val open = cursor.next()
        cursor.ignoringNewlines {
            while (cursor.at(NAME) || cursor.at(COMMA)) cursor.next()
            expect(CLOSE_PAREN)
        }
        val named = "use ${keyText(bundle)}"
        refused(open, "${quoted("$named (…)")} is reserved — write ${quoted(named)} for the whole bundle")
        return UseEntry(bundle, bundleSpan, spanFrom(start), docs)
    }

    /** `?name` or `?:` opens a conditional requirement, told from a ternary by position: nothing precedes it. */
    private fun isRequirementEntry(): Boolean = cursor.at(QUESTION) && (cursor.peek(1).kind == NAME || cursor.peek(1).kind == COLON)

    private fun requirementEntry(docs: List<String>): Entry? {
        val start = cursor.next()
        if (cursor.at(COLON)) {
            syntaxError(cursor.peek().span, "a field's name is missing between `?` and `:`")
            return null
        }
        val whenPresentToken = cursor.next()
        val whenPresent = whenPresentToken.text
        expect(COLON)
        val shape = if (cursor.at(OPEN_BRACE)) {
            struct().literal
        } else {
            val body = expression()
            refused(body.span, "a conditional requirement's body is a struct — write ${quoted("?$whenPresent: { … }")}")
            StructLiteral(emptyList(), body.span)
        }
        return RequirementEntry(whenPresent, whenPresentToken.span, shape, spanFrom(start), docs)
    }

    /** `...` or `...T` among a struct's or a sequence's entries, read whole and refused: a key rule, `_: T`, opens one (SPEC §4.2). */
    private fun refuseEllipsis(container: Container): Entry? {
        val ellipsis = cursor.next()
        // The `...` is the entry's error and what follows is not read: a type is named only where it reads saying nothing (SPEC §12.2).
        val type = if (entryErrors.onTrial) null else quietlyWritten()
        val opened = if (container == Container.SEQUENCE || container == Container.SEQUENCE_TEMPLATE) "sequence" else "struct"
        refusedAt(ellipsis, "${quoted("...${type.orEmpty()}")} opens no $opened — write ${quoted("_: ${type ?: "_"}")}")
        return null
    }

    /** The expression ahead as written, where reading it says nothing; read on trial, so all it says is taken back and the cursor stays. */
    private fun quietlyWritten(): String? {
        if (!startsExpression()) return null
        val position = cursor.position
        val first = cursor.peek()
        val spent = budget.mark()
        val passed = depthPassed.at
        var written: String? = null
        try {
            val quiet = entryErrors.saysNothing(first.span.start) {
                expression()
                // As written, the brackets around its operands included.
                val span = spanFrom(first)
                written = writtenText(sourceOf(span))
                span.end
            }
            return written.takeIf { quiet && !budget.isExhausted }
        } finally {
            cursor.position = position
            budget.rollback(spent)
            depthPassed.at = passed
        }
    }

    /** The text a [span] of this fragment covers. */
    private fun sourceOf(span: Span): String = fragment.source.substring(span.start, span.end)

    /** `_: T`, the key rule whose key `_` admits every name; `_` is never a field name. */
    private fun isAnyKeyRule(): Boolean = cursor.atName("_") && cursor.peek(1).kind == COLON

    private fun anyKeyRule(docs: List<String>): Entry {
        val start = cursor.next()
        expect(COLON)
        val shape = expression()
        // `_: _` records no shape, so reflection sees the rule as untyped.
        val admitsAnything = (shape as? Reference)?.let { !it.isDefinition && it.name == "_" } ?: false
        return KeyRuleEntry(KeyRuleEntry.Predicate.AnyKey, if (admitsAnything) null else shape, spanFrom(start), docs)
    }

    /** `` pattern`p`: T `` or `` !pattern`p`: T ``, and any other tag so placed, to refuse; the colon tells it from a list item. */
    private fun isPatternKeyRule(): Boolean = keyRuleTestAt(cursor.position) != null

    /** The tag of the key rule's test at raw [index], or null; newlines separate in an entry, so [TokenCursor.peek] sees raw tokens. */
    private fun keyRuleTestAt(index: Int): String? {
        val tagged = if (cursor.kindAt(index) == EXCLAMATION) index + 1 else index
        return if (cursor.kindAt(tagged) == TAGGED && keysAnEntry(tagged + 1)) cursor.tagAt(tagged) else null
    }

    private fun patternKeyRule(docs: List<String>): Entry? {
        val start = cursor.peek()
        val tag = keyRuleTestAt(cursor.position)
        // A key is a string, so only a pattern tests it (SPEC §4.2).
        if (tag != PATTERN_TAG) {
            val literal = when (tag) {
                INSTANT_TAG -> "an instant"
                COLOR_TAG -> "a colour"
                else -> "a ${quoted(tag ?: "")} literal"
            }
            syntaxError(start.span, "$literal cannot test a key — write ${quoted("pattern`…`: T")} or ${quoted("_: T")}")
            return null
        }
        val bang = cursor.accept(EXCLAMATION)
        val pattern = primary()
        // A key rule is never optional or an edit, as a computed one is not (SPEC §4.2).
        if (cursor.at(QUESTION) || cursor.at(EQUALS)) {
            val written = writtenText(sourceOf(spanFrom(start)))
            val mark = cursor.next()
            refusedAt(mark, "${quoted(written)} makes a key rule — write it ${quoted("$written: T")}, without ${quoted(mark.text)}")
            return null
        }
        expect(COLON)
        val shape = expression()
        val predicate = if (bang != null) KeyRuleEntry.Predicate.Excluding(bang.span, pattern) else KeyRuleEntry.Predicate.Matching(pattern)
        return KeyRuleEntry(predicate, shape, spanFrom(start), docs)
    }

    /** CUE's `[pat]: T`, read whole and refused with treadle's spelling, `` pattern`…`: T ``. */
    private fun refuseBracketKeyRule(): Entry? {
        val start = cursor.next()
        val excluding = cursor.accept(EXCLAMATION) != null
        cursor.ignoringNewlines { expression() }
        expect(CLOSE_BRACKET)
        if (cursor.accept(COLON) != null) expression()
        val written = quoted("${if (excluding) "!" else ""}pattern`…`: T")
        refused(start, "a key rule takes no brackets — write $written, or ${quoted("(k): T")} for a computed key")
        return null
    }

    /** Only `word x in` or `word k, v in` opens an iteration, so neither `for` nor `each` is a reserved word (SPEC §2.3). */
    private fun isIterationAhead(word: String): Boolean {
        if (!cursor.atName(word) || cursor.peek(1).kind != NAME) return false
        return when (cursor.peek(2).kind) {
            NAME -> cursor.peek(2).text == "in"
            COMMA -> cursor.peek(3).kind == NAME && cursor.peek(4).kind == NAME && cursor.peek(4).text == "in"
            else -> false
        }
    }

    /** An iteration's head as read: its variables, the error where both are one name, its source and its guard. */
    private class IterationHead(
        val keyVariable: Iteration.Variable?,
        val valueVariable: Iteration.Variable,
        val boundTwice: TreadleError?,
        val source: Expr,
        val guard: Expr?,
    )

    /** From `for` or `each` to its guard: identifier [ "," identifier ] "in" Expression [ "if" Expression ]; [what] names it. */
    private fun iterationHead(what: String): IterationHead {
        cursor.next()
        // [isIterationAhead] has seen the names and the `in`.
        val firstToken = cursor.next().also { binder(it, "variable") }
        val first = Iteration.Variable(firstToken.text, firstToken.span)
        var keyVariable: Iteration.Variable? = null
        var valueVariable = first
        var boundTwice: TreadleError? = null
        if (cursor.accept(COMMA) != null) {
            keyVariable = first
            val secondToken = cursor.next().also { binder(it, "variable") }
            valueVariable = Iteration.Variable(secondToken.text, secondToken.span)
            // Two variables of one name are one name bound twice; `_` binds nothing, and may repeat.
            if (valueVariable.name == first.name && first.name != "_") {
                boundTwice = namedTwice(secondToken, "the variable ${quoted(first.name)} is named twice")
            }
        }
        cursor.next()
        val source = expression()
        // A guard: contextual, since no name could continue the source expression here.
        val guard = if (cursor.atName("if") || cursor.atName("where")) {
            val word = cursor.next()
            // `where`, as in SQL or Swift, is refused with the spelling treadle uses (SPEC §7.2).
            if (word.text == "where") refusedAt(word, "$what's guard is written `if`, not `where`")
            expression()
        } else {
            null
        }
        return IterationHead(keyVariable, valueVariable, boundTwice, source, guard)
    }

    private fun forEntry(docs: List<String>, container: Container): ForEntry? {
        val start = cursor.peek()
        val head = iterationHead("a comprehension")
        val body = template(container.template)
        // Text that is an error binds nothing, so a comprehension whose variable is bound twice generates nothing (SPEC §1.2).
        if (head.boundTwice != null) return null
        return ForEntry(head.keyVariable, head.valueVariable, head.source, head.guard, body, spanFrom(start), docs)
    }

    private fun eachItem(): Expr {
        val start = cursor.peek()
        val head = iterationHead("an `each`")
        if (!cursor.at(COLON)) {
            return invalid(cursor.peek().span, "a `:` and the item for each element are missing before ${found(cursor.peek())}")
        }
        cursor.next()
        val body = expression()
        // Text that is an error binds nothing, so an `each` whose variable is bound twice gives no items (SPEC §1.2).
        head.boundTwice?.let { return Invalid(it, spanFrom(start)) }
        return EachItem(head.keyVariable, head.valueVariable, head.source, head.guard, body, spanFrom(start))
    }

    /** An `each` where no list's item begins, read whole and refused, since it gives a list its items (SPEC §7.2). */
    private fun misplacedEach(): Expr {
        val start = cursor.peek()
        eachItem()
        return Invalid(refused(start, "`each` gives a list its items — write it inside `[ ]`"), spanFrom(start))
    }

    /** `if cond { … }`; `if:`, `if?:`, `if =` and a lone `if` stay fields, so `if` is no reserved word (SPEC §2.2). */
    private fun isIfEntry(): Boolean = cursor.atName("if") && cursor.peek(1).kind !in FIELD_VERBS && cursor.peek(1).kind !in ENTRY_ENDS

    private fun ifEntry(docs: List<String>, container: Container): IfEntry {
        val start = cursor.next()
        val condition = expression()
        val body = template(container.template)
        return IfEntry(condition, body, spanFrom(start), docs)
    }

    /** A comprehension's or a conditional entry's `{ … }`; an empty struct where none is written, said missing. */
    private fun template(container: Container): StructLiteral {
        if (cursor.at(OPEN_BRACE)) return templateBody(container)
        syntaxError(cursor.peek().span, "a `{ … }` body is missing before ${found(cursor.peek())}")
        return StructLiteral(emptyList(), cursor.peek().span)
    }

    private fun templateBody(container: Container): StructLiteral = nested({ StructLiteral(emptyList(), cursor.peek().span) }) {
        val open = cursor.next()
        val read = cursor.heedingNewlines { entries(container) }
        expect(CLOSE_BRACE)
        // A comprehension is no malformed entry: one whose template writes only malformed entries leaves its container empty (SPEC §12.2).
        StructLiteral(if (read.everyEntryMalformed == null) read.entries else emptyList(), spanFrom(open))
    }

    /** What a declaration names, as a reserved name's error says it; a field's or a function's name may be quoted instead (SPEC §2.3). */
    private enum class Named(val text: String, val quotable: Boolean) {
        FIELD("field", quotable = true),
        FUNCTION("function", quotable = true),
        ANNOTATION("annotation", quotable = false),
        DEFINITION("definition", quotable = false),
        CONTRACT("contract", quotable = false),
        AXIS("axis", quotable = false),
    }

    /** Reports [token] where it is `true`, `false`, `null` or `_`, which name nothing, and answers the error (SPEC §2.3). */
    private fun reserved(token: Token, what: Named): TreadleError? = when (token.text) {
        "_" -> reportReserved(
            token,
            "`_` is a key only in a key rule, `_: T`" + if (what.quotable) " — quote it, `\"_\"`, for a field of that name" else "",
        )
        in PREDECLARED_CONSTANTS -> reportReserved(
            token,
            "${quoted(token.text)} is a value, and names no ${what.text}" +
                if (what.quotable) " — quote it, `\"${token.text}\":`, for a field of that name" else "",
        )
        else -> null
    }

    /** Reports [token] and is true when it declares a primitive type, which only the language does (SPEC §2.3). */
    private fun redeclaresPrimitive(token: Token): Boolean {
        if (token.text !in PRIMITIVE_TYPE_NAMES) return false
        reportReserved(token, "${quoted("#${token.text}")} is predeclared — choose another name")
        return true
    }

    /** A [what], a parameter or a comprehension's variable, which `true`, `false` and `null` cannot be (SPEC §2.3). */
    private fun binder(token: Token, what: String) {
        if (token.text in PREDECLARED_CONSTANTS) reportReserved(token, "${quoted(token.text)} is a value, and names no $what")
    }

    /** A parameter or variable bound twice: an error that leaves its entry well formed (SPEC §2.3, §12.2). */
    private fun namedTwice(token: Token, message: String): TreadleError {
        val error = TreadleError(ErrorCode.DUPLICATE_NAME, message, token.span)
        if (budget.exhaustion == null) entryErrors.reportBeside(error)
        return error
    }

    /** A reserved name is found where it is written, so it is its entry's error if nothing earlier is (SPEC §12.2). */
    private fun reportReserved(token: Token, message: String): TreadleError =
        report(ErrorCode.RESERVED_NAME, token.span, message, foundAt = token.span.start)

    /** A field's sigils and key as read; [isReservedName] where the key is one no field may have, already reported; [before], the keys of
     * a path before it (SPEC §2.3). */
    private inner class FieldHead(
        val start: Token,
        val key: Key,
        val isAnnotation: Boolean,
        val isDefinition: Boolean,
        val isReservedName: Boolean,
        val docs: List<String>,
        val before: List<FieldHead> = emptyList(),
    ) {
        fun field(value: Expr, optionalSpan: Span? = null, isEdit: Boolean = false): Field =
            Field(key, value, isAnnotation, optionalSpan, isEdit, docs, spanFrom(start))

        /** This key in a path, after the keys [before] it, with [docs] where it is the last (SPEC §2.3). */
        fun inPath(docs: List<String> = emptyList(), before: List<FieldHead> = emptyList()): FieldHead =
            FieldHead(start, key, isAnnotation, isDefinition, isReservedName, docs, before)
    }

    private fun field(docs: List<String>, container: Container): Entry? {
        val start = cursor.peek()
        val form = fieldFormAhead()
        misplaced(form, container)?.let { error -> return if (form == Form.FUNCTION) misplacedFunction(start, error, docs) else null }
        val head = fieldHead(docs) ?: return null
        return if (cursor.at(DOT) && head.key is NameKey) pathField(head, container) else afterKey(head, container)
    }

    /** `a.b.c: v`, its nesting written out, `a: { b: { c: v } }`, the rest of the entry its last key's, read as deep as that nesting;
     * where a key after a dot names no field, the keys before it write their field ⊥ (SPEC §2.3, §11, §12.2). */
    private fun pathField(first: FieldHead, container: Container): Field? {
        val keys = arrayListOf(first.inPath())
        var fault: TreadleError? = null
        while (fault == null && cursor.at(DOT)) fault = keyAfterDot(keys)
        val end = keys.removeAt(keys.lastIndex).inPath(first.docs, keys)
        val faulted = fault
        val inner = deeperBy(keys.size) { faulted?.let { end.field(Invalid(it, spanFrom(first.start))) } ?: afterKey(end, container) }
        val span = spanFrom(first.start)
        return inner?.let { keys.foldRight(it) { key, field -> key.field(StructLiteral(listOf(field), span)).also(pathNestings::add) } }
    }

    /** Reads the key after the `.` ahead into [keys], a field's name; or answers why there is none, reported (SPEC §2.3). */
    private fun keyAfterDot(keys: MutableList<FieldHead>): TreadleError? {
        val dot = cursor.next()
        val token = cursor.peek()
        val start = keys.first().start
        val name = when (token.kind) {
            NAME -> reserved(token, Named.FIELD)?.let { return it } ?: token.text
            STRING -> literalOf(token)?.let(::foldName) ?: run {
                val nesting = "${keys.joinToString(".", transform = ::shown)}: { (${writtenText(token.text)}): … }"
                return refusedAt(token, "a quoted key does not interpolate — write it nested and computed: ${quoted(nesting)}")
            }
            MULTILINE_STRING -> return refusedAt(token, "a multiline string is no key — write the key in `\"…\"`")
            else -> return refusedAt(dot, "a `.` in a key is followed by a field's name")
        }
        cursor.next()
        keys += FieldHead(start, NameKey(name, isDefinition = false, token.span), false, false, isReservedName = false, emptyList())
        return null
    }

    /** What [read] reads [levels] deeper, each charged to `depth`, or null past it (SPEC §11). */
    private fun <R : Any> deeperBy(levels: Int, read: () -> R?): R? =
        if (levels == 0) read() else nested({ null }) { deeperBy(levels - 1, read) }

    /** The entry after its key, [head]. */
    private fun afterKey(head: FieldHead, container: Container): Field? {
        val key = head.key
        if (cursor.at(OPEN_PAREN) && key is NameKey && !head.isDefinition) {
            if (head.isAnnotation) syntaxError(cursor.peek().span, "an annotation is never a function — write ${quoted("@${key.name}: …")}")
            val function = functionField(head, key.name)
            return if (head.isReservedName || head.isAnnotation) null else function
        }
        val question = cursor.accept(QUESTION)?.takeUnless { head.isReservedName }
        if (head.isDefinition && (question != null || cursor.at(EQUALS))) return markedDefinition(head, question ?: cursor.peek())
        val field = fieldValue(head, question, container) ?: return null
        // A reserved name binds nothing (SPEC §2.3): read whole, then dropped.
        return if (head.isReservedName) null else field
    }

    /** A function named at [name] its container cannot hold: a malformed entry writing that name's field, unless reserved (SPEC §2.2). */
    private fun misplacedFunction(name: Token, error: TreadleError, docs: List<String>): Field? {
        val key = when (name.kind) {
            NAME -> name.text.takeUnless { it == "_" || it in PREDECLARED_CONSTANTS }
            else -> literalOf(name)?.let(::foldName)
        } ?: return null
        return Field(NameKey(key, isDefinition = false, name.span), Invalid(error, name.span), false, null, false, docs, name.span)
    }

    private fun fieldHead(docs: List<String>): FieldHead? {
        val start = cursor.peek()
        val annotation = cursor.accept(AT) != null
        // An annotation's name is an identifier (SPEC Appendix A.2): quoted, computed or a definition's, it is no key.
        if (annotation && !cursor.at(NAME)) {
            val named = if (cursor.at(HASH) && cursor.peek(1).kind == NAME) cursor.peek(1).text else quotedName()
            refuseUnidentified("an annotation", "@${identified(named)}:", cursor.peek().span)
            return null
        }
        val definition = cursor.accept(HASH) != null
        // A definition's or a function's name is an identifier: quoted, it malforms its field; computed, it binds nothing (SPEC §4.1).
        val definitionNotNamed = definition && (cursor.at(STRING) || cursor.at(OPEN_PAREN))
        if (definitionNotNamed || cursor.at(STRING) && cursor.peek(1).kind == OPEN_PAREN) {
            val named = quotedName()
            val written = if (definition) "#${identified(named)}:" else "${identified(named)}(…)"
            refuseUnidentified(if (definition) "a definition" else "a function", written, cursor.peek().span)
            if (named == null) return null
            val quoted = cursor.next()
            return FieldHead(start, NameKey(foldName(named), definition, quoted.span), annotation, definition, isReservedName = false, docs)
        }
        return when {
            cursor.at(NAME) -> {
                val name = cursor.next()
                val what = when {
                    annotation -> Named.ANNOTATION
                    definition -> Named.DEFINITION
                    cursor.at(OPEN_PAREN) -> Named.FUNCTION
                    else -> Named.FIELD
                }
                val reservedName = reserved(name, what) != null || definition && redeclaresPrimitive(name)
                FieldHead(start, NameKey(name.text, definition, name.span), annotation, definition, reservedName, docs)
            }
            cursor.at(MULTILINE_STRING) -> {
                syntaxError(cursor.peek().span, "a multiline string is no key — write the key in `\"…\"`")
                null
            }
            cursor.at(STRING) -> stringKey(definition)?.let { FieldHead(start, it, annotation, definition, isReservedName = false, docs) }
            cursor.at(OPEN_PAREN) -> FieldHead(start, computedKey(), annotation, definition, isReservedName = false, docs)
            else -> {
                // A bare `#` moved the cursor, so the entry loop would say nothing: reported here.
                if (definition) syntaxError(cursor.peek().span, "a definition's name is missing before ${found(cursor.peek())}")
                null
            }
        }
    }

    /** `"name":`, NFC however written (SPEC §2.1); one that interpolates names no field, as a computed key would (SPEC §2.2). */
    private fun stringKey(definition: Boolean): NameKey? {
        val quoted = cursor.peek()
        val segments = (quoted.value as? TokenValue.Text)?.segments.orEmpty()
        if (segments.any { it is Segment.Interpolation }) {
            refusedAt(quoted, "a quoted key does not interpolate — write it computed: ${quoted("(${writtenText(quoted.text)})")}")
            return null
        }
        cursor.next()
        return NameKey(foldName(segments.filterIsInstance<Segment.Literal>().joinToString("") { it.text }), definition, quoted.span)
    }

    /** `(expression):`, its parentheses nesting the source as any parentheses do (SPEC §11). */
    private fun computedKey(): ComputedKey {
        val open = cursor.peek()
        val expression = deeper(open.span) {
            cursor.next()
            cursor.ignoringNewlines { expression().also { expect(CLOSE_PAREN) } }
        }
        return ComputedKey(expression, spanFrom(open))
    }

    /** The next token's text where it is a string that interpolates nothing; null otherwise. */
    private fun quotedName(): String? = cursor.peek().takeIf { it.kind == STRING }?.let(::literalOf)

    /** The name after [sigil], which only an identifier writes: one quoted or computed is refused as [what]'s (SPEC A.2). */
    private fun sigilName(what: String, sigil: String): Token? {
        if (cursor.at(STRING) || cursor.at(OPEN_PAREN)) {
            refuseUnidentified(what, "$sigil${identified(quotedName())}:", cursor.peek().span)
            return null
        }
        return expectName("$what's name")
    }

    /** A name only an identifier may write, quoted or computed: refused at [at], with [written] as what to write (SPEC A.2). */
    private fun refuseUnidentified(what: String, written: String, at: Span): TreadleError =
        syntaxError(at, "$what's name is an identifier — write ${quoted(written)}")

    /** `#name`, `~name` or `$name` after its [sigil] token, [mark]: a quoted name refused as a declaration's is (SPEC Appendix A.2). */
    private inline fun sigilReference(sigil: Token, what: String, mark: String, read: (Token) -> Expr): Expr {
        if (!cursor.at(STRING)) return named(sigil, "$what's name", read)
        return Invalid(refuseUnidentified(what, "$mark${identified(quotedName())}", cursor.peek().span), spanFrom(sigil))
    }

    /** `#d?:` or `#d =`, read whole and refused at its [mark]: a definition is never optional or edited (SPEC §4.1, §12.2). */
    private fun markedDefinition(head: FieldHead, mark: Token): Field {
        val optional = mark.kind == QUESTION
        refusedAt(mark, "a definition is never ${if (optional) "optional" else "replaced"} — write ${quoted("${shown(head)}:")}")
        if (optional) cursor.accept(COLON) else cursor.next()
        return head.field(expression())
    }

    private fun fieldValue(head: FieldHead, question: Token?, container: Container): Field? = when {
        cursor.accept(COLON) != null -> head.field(expression(), optionalSpan = question?.span)
        cursor.at(EQUALS) -> {
            val edit = cursor.next()
            if (question != null) {
                val key = shown(head)
                val written = "write ${quoted("$key?:")} for an optional field, or ${quoted("$key =")} for an edit"
                refusedAt(edit, "`?` and `=` together — $written")
            }
            head.field(expression(), isEdit = true)
        }
        head.isReservedName -> null
        else -> misspelt(head, optional = question != null, closer = container.closer)
    }

    /** A key with no `:` or `=` after it: a malformed entry, whose field is ⊥ (SPEC §2.2, §12.2); alone only before its entry's end. */
    private fun misspelt(head: FieldHead, optional: Boolean, closer: TokenKind): Field {
        val written = shown(head) + if (optional) "?" else ""
        val next = cursor.peek()
        val value = when {
            atEntryEnd(closer) -> invalid(
                if (optional) cursor.previous.span else spanFrom(head.start),
                "${quoted(
                    written,
                )} needs a ${if (optional) "shape" else "value"} — write ${quoted("$written: <${if (optional) "shape" else "value"}>")}",
            )
            else -> invalid(next.span, "a `:` is missing between ${quoted(written)} and ${found(next)}")
        }
        return head.field(value)
    }

    /** A field's key as written, with its sigil and a path's keys before it: a computed key as `(…)`. */
    private fun shown(head: FieldHead): String {
        val named = head.key as? NameKey
        val sigil = when {
            head.isAnnotation -> "@"
            named?.isDefinition == true -> "#"
            else -> ""
        }
        return (head.before.map(::shown) + (sigil + (named?.name?.let(::keyText) ?: "(…)"))).joinToString(".")
    }

    private fun functionField(head: FieldHead, name: String): Field {
        val parameters = arrayListOf<FunctionLiteral.Parameter>()
        cursor.ignoringNewlines {
            cursor.next()
            // A name is asked for after a `,`; before the first, `f()` is a whole parameter list.
            while (cursor.at(NAME)) {
                val parameter = cursor.next()
                binder(parameter, "parameter")
                // Parameters are the call's fields, so each name once, but for `_` (SPEC §7.1).
                if (parameters.any { it.name == parameter.text } && parameter.text != "_") {
                    namedTwice(parameter, "the parameter ${quoted(parameter.text)} is named twice")
                }
                parameters.add(FunctionLiteral.Parameter(parameter.text, parameter.span))
                if (cursor.accept(COMMA) == null) break
                if (cursor.at(CLOSE_PAREN)) {
                    syntaxError(cursor.peek().span, "a `,` with no parameter after it — delete it")
                } else if (!cursor.at(NAME)) {
                    expectName("a parameter's name")
                }
            }
            expect(CLOSE_PAREN)
        }
        val isEdit = cursor.accept(EQUALS) != null
        if (!isEdit) expect(COLON)
        val body = expression()
        return head.field(
            FunctionLiteral(name, parameters, body, Span(fragment, head.key.span.start, cursor.previous.span.end)),
            isEdit = isEdit,
        )
    }

    private fun startsExpression(): Boolean = cursor.peek().kind in STARTS_EXPRESSION

    /** An expression, its ternary read by [binary] as a link of its chain (SPEC §11). */
    private fun expression(): Expr {
        val expression = binary(0)
        return if (expression is DefaultMark) lonelyMark(expression) else expression
    }

    /** `condition ? then : otherwise`, its `?` opening the level its link charges (SPEC §11). */
    private fun ternary(condition: Expr): Expr {
        if (!enterLevel()) return condition
        val question = cursor.next()
        leftHanging(question, "the ternary's `?`")?.let { return it }
        val then = expression()
        val colon = expect(COLON, "the ternary's `:`") ?: return then
        leftHanging(colon, "the ternary's `:`")?.let { return it }
        val otherwise = expression()
        return Ternary(condition, question.span, then, colon.span, otherwise, condition.span.through(otherwise.span))
    }

    /** `*` and the unary it marks, an arm; a `*` before part of an arm is refused, as it would mark that part alone. */
    private fun defaultArm(): Expr {
        val arm = marked()
        val next = cursor.peek().kind
        if (arm !is DefaultMark || next == PIPE || (next !in INFIX && next != CARET)) return arm
        return invalid(arm.span, "`*` marks only part of an arm — mark the whole arm, wrapped in `( )`")
    }

    /** `*` and the unary it marks. */
    private fun marked(): Expr {
        val star = cursor.peek()
        return deeper(star.span) {
            cursor.next()
            val operand = unary()
            DefaultMark(operand, star.span.through(operand.span))
        }
    }

    /** A default arm with no disjunction around it: `x: *1` marks nothing. */
    private fun lonelyMark(mark: Expr): Expr =
        invalid(mark.span, "`*` marks nothing here — it marks a disjunction's default arm, as in `*1 | 2`")

    /** Precedence climbing over [INFIX] in one loop, so a level of nesting costs few host frames (SPEC §11). */
    private fun binary(minPrecedence: Int): Expr {
        // Each link of the chain read here is a level, member and operator alike, charged until the chain ends (SPEC §11).
        val depth = budget.depth
        try {
            // A default arm is its unary alone, so only `|` may follow it (SPEC Appendix A.2).
            var ranged = false
            var left = when {
                minPrecedence == 0 && cursor.at(STAR) -> defaultArm()
                cursor.at(DOT_DOT) -> openBelow(minPrecedence).also { ranged = true }
                else -> unary()
            }
            var marked = left is DefaultMark
            while (true) {
                if (minPrecedence == 0 && cursor.at(QUESTION)) return if (marked) left else ternary(left)
                val infix = INFIX[cursor.peek().kind] ?: return left
                if (infix.precedence < minPrecedence) return left
                if (marked && infix.token != PIPE) return left
                val operator = infix.operator
                // A chain is one level, opened by its first operator; an operator, by what follows it (SPEC §11).
                if (operator == null) {
                    if (!enterLevel()) return left
                    val token = cursor.next()
                    leftHanging(token, quoted(token.text))?.let { return it }
                    left = chain(infix, left)
                    if (left is Invalid) return left
                    marked = (left as? DisjunctionChain)?.arms?.last() is DefaultMark
                    continue
                }
                val token = cursor.next()
                val signed = cursor.at(MINUS) && bindsAsRangeOrTighter(token.kind)
                val openAbove = operator == BinaryOp.RANGE && cursor.peek().kind !in STARTS_BOUND
                if (!openAbove) leftHanging(token, quoted(token.text))?.let { return it }
                if (operator == BinaryOp.RANGE && ranged) {
                    return Invalid(refusedAt(token, "`..` does not chain — a range is `lo..hi`"), token.span)
                }
                if (openAbove) {
                    left = Range(left, null, left.span.through(token.span))
                    ranged = true
                    continue
                }
                if (!enterLevel()) return left
                val right = binary(infix.precedence + 1)
                if (signed) refuseSign(token, right)
                val span = left.span.through(right.span)
                left = if (operator == BinaryOp.RANGE) Range(left, right, span) else Binary(operator, left, right, span)
                ranged = operator == BinaryOp.RANGE
            }
        } finally {
            budget.returnTo(depth)
        }
    }

    /** `..hi`, a range open below, which begins an operand only where a range may (SPEC §2.6, §5.3). */
    private fun openBelow(minPrecedence: Int): Expr {
        val dots = cursor.peek()
        return deeper(dots.span) {
            cursor.next()
            val signed = cursor.at(MINUS)
            if (cursor.peek().kind !in STARTS_BOUND) {
                invalid(dots.span, "a range needs a bound — write `lo..`, `..hi` or `lo..hi`")
            } else {
                val high = binary(RANGE_PRECEDENCE + 1)
                if (signed) refuseSign(dots, high)
                val range = Range(null, high, dots.span.through(high.span))
                if (minPrecedence >
                    RANGE_PRECEDENCE
                ) {
                    invalid(range.span, "`..hi` is a range, which this operator takes only in `( )`")
                } else {
                    range
                }
            }
        }
    }

    /** A sign right after [operator], which begins no operand of it: an error that says to bracket the negative (SPEC §2.6). */
    private fun refuseSign(operator: Token, operand: Expr) {
        val negative = sourceOf(operand.span)
        val tight = operator.kind == CARET || operator.kind == DOT_DOT
        val written = if (tight) "${operator.text}($negative)" else "${operator.text} ($negative)"
        val sign = Span(fragment, operand.span.start, operand.span.start + 1)
        refused(sign, "a sign begins no operand right after ${quoted(operator.text)} — write ${quoted(written)}")
    }

    /** A chain of `|` or of `&`: one list, one level however long (SPEC §11). */
    private fun chain(infix: Infix, first: Expr): Expr {
        val operands = arrayListOf(first)
        while (true) {
            operands += if (infix.token == PIPE && cursor.at(STAR)) defaultArm() else binary(infix.precedence + 1)
            if (!cursor.at(infix.token) || budget.isExhausted) break
            val token = cursor.next()
            leftHanging(token, quoted(token.text))?.let { return it }
        }
        val span = first.span.through(operands.last().span)
        return if (infix.token == PIPE) DisjunctionChain(operands, span) else MeetChain(operands, span)
    }

    /** An operator left at a line's end makes the expression that one error; usually a paren is missing (SPEC §2.2). */
    private fun leftHanging(operator: Token, shown: String): Expr? {
        if (cursor.ignoresNewlines || cursor.current.kind != NEWLINE) return null
        val error =
            syntaxError(operator.span, "$shown is left hanging at the end of the line — wrap the expression in `( )` to continue it")
        skipNextLine()
        return Invalid(error, operator.span)
    }

    private fun atMember(): Boolean = cursor.at(DOT) && cursor.peek(1).kind in NAMES_AFTER_A_DOT

    /** A `/…/` literal's text: to its closing `/` or its line's end, and never past a bracket it is inside (SPEC §12.2). */
    private fun skipRegexLiteral() {
        var index = cursor.position
        var depth = 0
        while (true) {
            val kind = cursor.kindAt(index)
            if (kind == END || kind == NEWLINE || depth == 0 && kind in CLOSERS) break
            index++
            if (kind == SLASH && depth == 0) break
            if (kind in OPENERS) {
                depth++
            } else if (kind in CLOSERS) {
                depth--
            }
        }
        cursor.position = index
    }

    /** Skips the next line too, the operand a dangling operator meant, up to a bracket closing it (SPEC §12.2). */
    private fun skipNextLine() {
        var index = cursor.position + 1
        var depth = 0
        while (true) {
            val kind = cursor.kindAt(index)
            if (kind == END || depth == 0 && (kind == NEWLINE || kind in CLOSERS)) break
            if (kind in OPENERS) {
                depth++
            } else if (kind in CLOSERS) {
                depth--
            }
            index++
        }
        cursor.position = index
    }

    /** Prefixes, a postfix chain and its power, in one frame, so `-2^2` is `-(2^2)` (SPEC §5.3). */
    private fun unary(): Expr {
        // A prefix's levels, and its operand's, end with it; without one, a postfix's are links of the enclosing chain (SPEC §11).
        val depth = budget.depth
        val prefixes = arrayListOf<Token>()
        try {
            while (cursor.at(EXCLAMATION) || cursor.at(MINUS)) {
                if (!enterLevel()) return unwound(cursor.peek().span)
                prefixes.add(cursor.next())
            }
            var operand = primary()
            // A `.` continues the expression only before a name, bare or quoted; otherwise the text leaves the grammar there.
            while (atMember() || cursor.at(OPEN_PAREN) || cursor.at(OPEN_BRACKET) || cursor.at(SUPERSCRIPT)) {
                // A member or a superscript opens its level with what follows it; a call or an index with its bracket.
                val superscript = cursor.peek().value as? TokenValue.Superscript
                operand = when {
                    superscript != null -> superscriptPower(operand, superscript)
                    atMember() -> member(operand).also { if (it is Invalid) return it }
                    else -> {
                        if (!enterLevel()) return operand
                        postfixBracket(operand)
                    }
                }
                if ((operand is Member || (operand as? Binary)?.operator == BinaryOp.POWER) && !enterLevel()) return operand
            }
            if (cursor.at(CARET)) {
                val operator = cursor.next()
                val signed = cursor.at(MINUS)
                leftHanging(operator, quoted(BinaryOp.POWER.text))?.let { return it }
                if (!enterLevel()) return operand
                val exponentDepth = budget.depth
                val exponent = unary()
                budget.returnTo(exponentDepth)
                if (signed) refuseSign(operator, exponent)
                operand = Binary(BinaryOp.POWER, operand, exponent, operand.span.through(exponent.span))
            }
            return prefixes.foldRight(operand) { prefix, inner ->
                Unary(if (prefix.kind == EXCLAMATION) UnaryOp.NOT else UnaryOp.NEGATE, inner, prefix.span.through(inner.span))
            }
        } finally {
            if (prefixes.isNotEmpty()) budget.returnTo(depth)
        }
    }

    /** `.name` or `."name"` after [operand]; ⊥ where no name follows the dot. */
    private fun member(operand: Expr): Expr {
        cursor.next()
        val name = cursor.next()
        val span = operand.span.through(name.span)
        // A quoted name is a name as a quoted key is: NFC, and never interpolated (SPEC §2.1, §2.3).
        val text = when (name.kind) {
            NAME -> name.text
            STRING -> literalOf(name)?.let(::foldName)
            else -> null
        } ?: return Invalid(refusedAt(name, noName(name)), span)
        return Member(operand, text, name.span, span)
    }

    /** A call's `(…)` or an index's `[…]` after [operand]. */
    private fun postfixBracket(operand: Expr): Expr {
        val open = cursor.next()
        if (open.kind == OPEN_PAREN) {
            val arguments = cursor.ignoringNewlines {
                val arguments = arrayListOf<Expr>()
                while (!cursor.at(CLOSE_PAREN)) {
                    arguments.add(expression())
                    if (cursor.accept(COMMA) == null) break
                    if (cursor.at(CLOSE_PAREN)) syntaxError(cursor.peek().span, "a `,` with no argument after it — delete it")
                }
                expect(CLOSE_PAREN)
                arguments
            }
            return Call(operand, arguments, operand.span.through(spanFrom(open)))
        }
        // Inside an index's `[ ]`, as inside `( )`, a newline is whitespace (SPEC §2.2).
        val index = cursor.ignoringNewlines {
            val index = expression()
            expect(CLOSE_BRACKET)
            index
        }
        return Index(operand, index, operand.span.through(spanFrom(open)))
    }

    /** `x²`, whose superscript must sit directly after its [base]. */
    private fun superscriptPower(base: Expr, power: TokenValue.Superscript): Expr {
        val token = cursor.next()
        val before = cursor.tokenOrNull(cursor.position - 2)
        if (before == null || before.kind == NEWLINE || before.span.end != token.span.start) {
            val digits = (if (power.negative) "-" else "") + power.digits
            refusedAt(token, "${quoted(token.text)} is separated from its base — write it directly after, or write ${quoted("^ $digits")}")
        }
        val digits = IntegerLiteral(TokenValue.IntegerDigits.of(power.digits).digits, token.span)
        val exponent = if (power.negative) Unary(UnaryOp.NEGATE, digits, token.span) else digits
        return Binary(BinaryOp.POWER, base, exponent, base.span.through(token.span))
    }

    private fun primary(): Expr {
        val token = cursor.peek()
        literal(token)?.let { literal ->
            cursor.next()
            return literal
        }
        return when (token.kind) {
            NUMBER -> numberWithItsUnit(cursor.next())
            NAME -> if (isIterationAhead("each")) {
                misplacedEach()
            } else {
                cursor.next()
                Reference(token.text, isDefinition = false, span = token.span)
            }
            HASH -> sigilReference(cursor.next(), "a definition", "#") { Reference(it.text, isDefinition = true, span = spanFrom(token)) }
            TILDE -> sigilReference(cursor.next(), "an axis", "~") { AxisType(it.text, spanFrom(token)) }
            DOLLAR -> sigilReference(cursor.next(), "an oracle", "$") { OracleRead(it.text, spanFrom(token)) }
            // A leading `.name`, bare or quoted, is reserved (SPEC §2.6): refused, so a later meaning changes none; found at its `.`.
            DOT -> leadingDot(cursor.next())
            OPEN_BRACE -> struct().asValue()
            OPEN_BRACKET -> if (looksLikeSequence()) sequence() else list()
            STAR -> marked().let { if (it is DefaultMark) lonelyMark(it) else it }
            // A JavaScript `/…/` regex: one error naming the pattern spelling, the literal skipped (SPEC §8.2).
            SLASH -> {
                cursor.next()
                skipRegexLiteral()
                Invalid(refused(token, "treadle has no `/…/` literal — write ${quoted("pattern`…`")}"), spanFrom(token))
            }
            OPEN_PAREN -> deeper(token.span) {
                cursor.next()
                cursor.ignoringNewlines {
                    val inner = expression()
                    expect(CLOSE_PAREN)
                    if (inner is Invalid) inner.copy(span = spanFrom(token)) else Group(inner, spanFrom(token))
                }
            }
            else -> invalid(token.span, "a value is missing before ${found(token)}")
        }
    }

    /** A `.` with nothing before it: `.name` is reserved (SPEC §2.6), and a number begins with a digit (SPEC §2.5); said at the dot. */
    private fun leadingDot(dot: Token): Expr {
        val after = cursor.peek()
        if (after.kind == NUMBER && after.span.start == dot.span.end) {
            cursor.next()
            return Invalid(
                report(
                    ErrorCode.SYNTAX,
                    dot.span,
                    "a number begins with a digit — write ${quoted("0.${sourceOf(after.span)}")}",
                    dot.span.start,
                ),
                spanFrom(dot),
            )
        }
        val name = when (after.kind) {
            TAGGED -> (after.value as? TokenValue.Tagged)?.tag
            STRING -> literalOf(after)
            NAME -> after.text
            else -> null
        } ?: return Invalid(report(ErrorCode.SYNTAX, dot.span, "a value is missing before ${found(dot)}", dot.span.start), dot.span)
        cursor.next()
        return Invalid(
            report(
                ErrorCode.SYNTAX,
                dot.span,
                "${quoted(".${keyText(name)}")} is reserved — write the string ${stringText(name)}",
                dot.span.start,
            ),
            spanFrom(dot),
        )
    }

    /** The string or payload literal [token] writes, ⊥ where the lexer refused it; null for any other token. */
    private fun literal(token: Token): Expr? = when (val value = token.value) {
        is TokenValue.Text -> stringLiteral(value.segments, token.span)
        // The payload is assembled as a string's is, so `${…}` works inside a tag (SPEC §8.1).
        is TokenValue.Tagged -> {
            val payloadSpan = Span(token.span.placed, value.tagSpan.end, token.span.end)
            TaggedLiteral(value.tag, value.tagSpan, stringLiteral(value.segments, payloadSpan), token.span)
        }
        is TokenValue.Refused -> Invalid(value.error, token.span)
        is TokenValue.Numeral, is TokenValue.Superscript, null -> null
    }

    /** A number, or a quantity where its position gives it a unit (SPEC §2.5). */
    private fun numberWithItsUnit(token: Token): Expr {
        val number = when (val value = token.value as TokenValue.Numeral) {
            is TokenValue.IntegerDigits -> IntegerLiteral(value.digits, token.span)
            is TokenValue.FloatNumber -> FloatLiteral(value.value, token.span)
        }
        val unit = cursor.unitAt(cursor.position) ?: return number
        val unitSpan = cursor.tokenAt(cursor.position).span.through(cursor.tokenAt(unit.end - 1).span)
        cursor.position = unit.end
        val span = token.span.through(unitSpan)
        unit.problems.firstOrNull()?.let { problem -> return Invalid(refusedAt(problem.token, problem.message), span) }
        return QuantityLiteral(number, powersText(unit.terms.map { it.name to it.power }), unit.terms, unitSpan, span)
    }

    /** The token where the text leaves the grammar, as a message names it: a tagged literal as written, other text in backticks. */
    private fun found(token: Token): String = when (token.kind) {
        END -> if (inInterpolation) "`}`" else "the end of the fragment"
        NEWLINE -> "the end of the line"
        TAGGED, REFUSED -> writtenText(sourceOf(token.span))
        MULTILINE_STRING -> {
            val lines = sourceOf(token.span).split(LINE_BREAK)
            val first = lines.first()
            quoted(if (lines.size > 1 && clipped(first) == first) writtenText(first) + "…" else writtenText(first))
        }
        else -> quoted(writtenText(sourceOf(token.span)))
    }

    /** A string token's text where it interpolates nothing; null otherwise. */
    private fun literalOf(string: Token): String? = ((string.value as? TokenValue.Text)?.segments?.singleOrNull() as? Segment.Literal)?.text

    /** Why a string after a dot names no field (SPEC §2.3). */
    private fun noName(string: Token): String = if (literalOf(string) == null) {
        "a quoted name does not interpolate — read the field by its key: ${quoted("[${writtenText(string.text)}]")}"
    } else {
        "a multiline string is no name — write the name in `\"…\"`"
    }

    /** A string's or a payload's text and interpolations; each interpolation is read where it is written (SPEC §2.5). */
    private fun stringLiteral(segments: List<Segment>, span: Span): StringLiteral {
        val parts = segments.map { segment ->
            when (segment) {
                is Segment.Literal -> StringLiteral.Part.Text(segment.text)
                is Segment.Interpolation -> StringLiteral.Part.Interpolation(interpolation(segment), segment.written)
            }
        }
        return StringLiteral(parts, span)
    }

    /** Where the interpolation is written, from its `${` through its `}`. */
    private val Segment.Interpolation.written: Span get() = Span(fragment, span.start - 2, span.end + 1)

    /** Lexed in place, so its errors keep real offsets; each is its entry's error if it is the first (SPEC §12.2). */
    private fun interpolation(segment: Segment.Interpolation): Expr {
        // Lexed only once the budget lets it be read: a nest of interpolations is charged as it is read (SPEC §11).
        if (budget.isExhausted) return unwound(segment.span)
        val lexed = Lexer(fragment, segment.span.start, segment.span.end, interpolationEnds).lex()
        lexed.inComments.forEach(errors::report)
        val inner = TokenCursor(lexed.tokens, startsIgnoringNewlines = true, halting = entryErrors)
        val parser = Parser(
            fragment,
            inner,
            errors,
            entryErrors,
            budgets,
            budget,
            interpolationEnds,
            inInterpolation = true,
            depthPassed = depthPassed,
        )
        val blank = (segment.span.start until segment.span.end).all { fragment.source[it].isSkippedSpace() }
        return entryErrors.interpolated(lexed.refused) { parser.interpolated(segment.written, blank) }
    }

    /** An interpolation's expression, a level opened by what it holds (SPEC §11); a blank one is said at its `$`. */
    private fun interpolated(written: Span, blank: Boolean): Expr = deeper(cursor.peek().span) {
        if (blank) return@deeper Invalid(report(ErrorCode.SYNTAX, written, "`\${}` holds no expression", written.start), written)
        val expression = expression()
        if (cursor.at(END)) {
            expression
        } else {
            invalid(cursor.peek().span, "an interpolation holds one expression, and ${found(cursor.peek())} follows it")
        }
    }

    /** A struct or a sequence as read, and its first error where every entry it holds is malformed (SPEC §12.2). */
    private class ReadContainer<T : ContainerLiteral>(val literal: T, val everyEntryMalformed: TreadleError? = null) {
        /** As a value it is ⊥ with that error then, as a malformed entry's field is. */
        fun asValue(): Expr = everyEntryMalformed?.let { Invalid(it, literal.span, literal.entries) } ?: literal
    }

    /** A struct literal, charged as a level (SPEC §11). */
    private fun struct(): ReadContainer<StructLiteral> = nested({ ReadContainer(StructLiteral(emptyList(), cursor.peek().span)) }) {
        val open = cursor.next()
        val read = cursor.heedingNewlines { entries(Container.STRUCT) }
        expect(CLOSE_BRACE)
        ReadContainer(StructLiteral(read.entries, spanFrom(open)), read.everyEntryMalformed)
    }

    private fun sequence(): Expr = deeper(cursor.peek().span) {
        val open = cursor.next()
        val read = cursor.heedingNewlines { entries(Container.SEQUENCE) }
        expect(CLOSE_BRACKET)
        ReadContainer(SequenceLiteral(read.entries, spanFrom(open)), read.everyEntryMalformed).asValue()
    }

    /** One of a list's items, or its tail. */
    private class ListElement(val value: Expr, val isTail: Boolean)

    private fun list(): Expr = deeper(cursor.peek().span) {
        val open = cursor.next()
        var tailRead = false
        val elements = cursor.heedingNewlines {
            val elements = separated(CLOSE_BRACKET, { it.value is Invalid }) {
                listElement(tailRead).also { if (it?.isTail == true) tailRead = true }
            }
            expect(CLOSE_BRACKET)
            elements
        }
        // A list with a malformed item or tail, or one whose value left the grammar, is ⊥ as that item is (SPEC §12.2).
        val malformed = elements.firstNotNullOfOrNull { it.error ?: (it.value?.value as? Invalid)?.error }
        val read = elements.mapNotNull { it.value }
        if (malformed != null) {
            Invalid(malformed, spanFrom(open))
        } else {
            ListLiteral(read.filter { !it.isTail }.map { it.value }, read.firstOrNull { it.isTail }?.value, spanFrom(open))
        }
    }

    /** An item, or the tail `...T`, read where an item is and its own place (SPEC §12.2); null for doc comments, which document none. */
    private fun listElement(tailRead: Boolean): ListElement? {
        if (cursor.at(DOC_COMMENT)) {
            val docs = cursor.next()
            refusedAt(docs, "a list item takes no doc comment — write `//`")
            return null
        }
        val isTail = cursor.accept(ELLIPSIS) != null
        val value = if (!isTail && isIterationAhead("each")) eachItem() else expression()
        if (tailRead) {
            val why =
                if (isTail) "a second tail — a list has one `...T`" else "an item after the list's tail — the tail, `...T`, comes last"
            refused(value.span, why)
        }
        return ListElement(value, isTail)
    }

    /** Whether `[` opens a sequence: its first entry, past doc comments, is keyed (SPEC §2.4). */
    private fun looksLikeSequence(): Boolean {
        var index = cursor.position
        while (cursor.kindAt(index) == NEWLINE) index++
        index++
        while (cursor.kindAt(index) == DOC_COMMENT || cursor.kindAt(index) == NEWLINE) index++
        val first = cursor.tokenAt(index)
        return when {
            first.kind == NAME -> when (first.text) {
                // A comprehension or `if` yields named entries, so a sequence; before a field's verb it is a name.
                "for" -> cursor.kindAt(index + 1) == NAME || keysAnEntry(index + 1)
                "if" -> if (cursor.kindAt(index + 1) in FIELD_VERBS) keysAnEntry(index + 1) else cursor.kindAt(index + 1) !in ITEM_ENDS
                else -> keysAnEntry(index + 1)
            }
            first.kind == STRING -> keysAnEntry(index + 1)
            // An annotation of the container, `@name:`, opens a sequence (SPEC §4.4).
            first.kind == AT -> (cursor.kindAt(index + 1) == NAME || cursor.kindAt(index + 1) == STRING) && keysAnEntry(index + 2)
            first.kind == OPEN_PAREN -> closesThenColon(index)
            // A key rule constrains names, which only a sequence has; the colon tells it from a pattern item.
            first.kind == TAGGED || first.kind == EXCLAMATION -> keyRuleTestAt(index) != null
            // CUE's `[pat]: T` opens a sequence too, so the entry reaches it and names the spelling.
            first.kind == OPEN_BRACKET -> closesThenColon(index)
            else -> false
        }
    }

    /** `k:`, `k?:` and `k =` key an entry; anything else is an item. */
    private fun keysAnEntry(index: Int): Boolean = when (cursor.kindAt(index)) {
        COLON, EQUALS -> true
        QUESTION -> cursor.kindAt(index + 1) == COLON
        else -> false
    }

    /** Whether the bracket at raw index [from] closes and keys an entry: `(k): v` and CUE's `[pat]: T`. */
    private fun closesThenColon(from: Int): Boolean {
        val closer = cursor.partnerOf(from)
        return closer > from && keysAnEntry(closer + 1)
    }

    /** The next token, the punctuation [kind]; else null, [wanted] or the punctuation said missing where the text leaves the grammar. */
    private fun expect(kind: TokenKind, wanted: String? = null): Token? = expected(kind) { wanted ?: "a ${quoted(kind.text.orEmpty())}" }

    /** The next token, a name; else null, [wanted] said missing where the text leaves the grammar. */
    private fun expectName(wanted: String): Token? = expected(NAME) { wanted }

    /** What [read] makes of the name after [sigil]; ⊥ where none follows, [wanted] said missing there. */
    private inline fun named(sigil: Token, wanted: String, read: (Token) -> Expr): Expr =
        if (cursor.at(NAME)) read(cursor.next()) else Invalid(missing(wanted), spanFrom(sigil))

    private inline fun expected(kind: TokenKind, wanted: () -> String): Token? {
        if (cursor.at(kind)) return cursor.next()
        missing(wanted())
        return null
    }

    /** [wanted] said missing where the text leaves the grammar, at the next token. */
    private fun missing(wanted: String): TreadleError = syntaxError(cursor.peek().span, "$wanted is missing before ${found(cursor.peek())}")

    /** Reports its entry's one error (SPEC §12.2); answers what explains the place: it, an earlier error, or the budget. */
    private fun report(
        code: ErrorCode,
        span: Span,
        message: String,
        // Where the text left the grammar: at the token the parser is on, whatever the span says.
        foundAt: Int = maxOf(span.start, cursor.current.span.start),
    ): TreadleError {
        if (budget.isExhausted) return exhaustedAt(span)
        return entryErrors.report(code, span, message, foundAt) { lookalikeAt(span) }
    }

    /** What an error says of a lookalike in the name where it is placed, or else in the name just before it (SPEC §2.1). */
    private fun lookalikeAt(span: Span): String? {
        val at = cursor.indexAt(span.start)
        return listOfNotNull(cursor.tokenOrNull(at), cursor.tokenOrNull(at - 1)).firstNotNullOfOrNull { token ->
            if (token.kind == NAME) resemblance(token.text) else null
        }
    }

    private fun syntaxError(span: Span, message: String): TreadleError = report(ErrorCode.SYNTAX, span, message)

    /** What is read whole and then refused, from [start] to here: the grammar's error is found at its start (SPEC §12.2). */
    private fun refused(start: Token, message: String): TreadleError = refused(spanFrom(start), message)

    /** What [span] covers, read and then refused: the grammar's error is found at its start (SPEC §12.2). */
    private fun refused(span: Span, message: String): TreadleError = report(ErrorCode.SYNTAX, span, message, foundAt = span.start)

    /** [token], refused for what it is: the grammar's error is found where it is (SPEC §12.2). */
    private fun refusedAt(token: Token, message: String): TreadleError =
        report(ErrorCode.SYNTAX, token.span, message, foundAt = token.span.start)

    /** A value that could not be read: ⊥, with what explains it. */
    private fun invalid(span: Span, message: String): Invalid = Invalid(syntaxError(span, message), span)

    /** ⊥ where the budget ran out, read no further; the root entry reports the exhaustion. */
    private fun unwound(span: Span): Invalid = Invalid(exhaustedAt(span), span)

    /** The budget's exhaustion, said at [span] where the parse stopped. */
    private fun exhaustedAt(span: Span): TreadleError = TreadleError(budget.exhaustion?.code ?: ErrorCode.BUDGET_DEPTH, tooDeep(), span)

    /** [body] one level deeper, opened by the next token, or what [fallback] makes past `depth` (SPEC §11). */
    private inline fun <R> nested(fallback: () -> R, body: () -> R): R {
        val depth = budget.depth
        if (!enterLevel()) return fallback()
        return try {
            body()
        } finally {
            budget.returnTo(depth)
        }
    }

    /** [read] a level deeper, charged to `depth` (SPEC §11), or [unwound] past it. */
    private inline fun deeper(span: Span, read: () -> Expr): Expr = nested<Expr?>({ null }) { read() } ?: unwound(span)

    private fun spanFrom(start: Token): Span = Span(fragment, start.span.start, cursor.previous.span.end)
}

/** One infix operator and its tier: 0 binds loosest; `|` and `&` have no [operator], as each reads a chain. */
private class Infix(val token: TokenKind, val operator: BinaryOp?, val precedence: Int)

/** The infix operators, loosest tier first, one tier per line (SPEC Appendix A.2). */
private val INFIX: Map<TokenKind, Infix> = listOf(
    listOf(PIPE to null),
    listOf(AMPERSAND to null),
    listOf(OR_OR to BinaryOp.OR),
    listOf(AND_AND to BinaryOp.AND),
    listOf(EQUAL_EQUAL to BinaryOp.EQUAL, NOT_EQUAL to BinaryOp.NOT_EQUAL),
    listOf(
        LESS to BinaryOp.LESS,
        GREATER to BinaryOp.GREATER,
        LESS_EQUAL to BinaryOp.LESS_OR_EQUAL,
        GREATER_EQUAL to BinaryOp.GREATER_OR_EQUAL,
    ),
    listOf(DOT_DOT to BinaryOp.RANGE),
    listOf(PLUS to BinaryOp.ADD, MINUS to BinaryOp.SUBTRACT),
    listOf(STAR to BinaryOp.MULTIPLY, SLASH to BinaryOp.DIVIDE, PERCENT to BinaryOp.REMAINDER),
).flatMapIndexed { tier, operators -> operators.map { (kind, operator) -> kind to Infix(kind, operator, tier) } }.toMap()

private val RANGE_PRECEDENCE = INFIX.getValue(DOT_DOT).precedence

/** What joins an operand to the one before it, the ternary's `?` and `:` included. */
private val INFIX_OPERATORS: Set<TokenKind> = INFIX.keys + CARET + QUESTION + COLON

/** Whether [operator] binds as tightly as `..` or more: an operand of it begins with neither a sign nor a `..` (SPEC §2.6). */
private fun bindsAsRangeOrTighter(operator: TokenKind): Boolean =
    operator == CARET || (INFIX[operator]?.precedence ?: -1) >= RANGE_PRECEDENCE

/** The tokens an expression can begin with. */
private val STARTS_EXPRESSION = setOf(
    NAME, NUMBER, STRING, MULTILINE_STRING, TAGGED, REFUSED, OPEN_BRACE, OPEN_BRACKET, OPEN_PAREN, HASH, DOLLAR, TILDE, DOT,
    EXCLAMATION, MINUS, STAR, DOT_DOT,
)

/** The tokens a range's bound can begin with: an operand's, which neither a default's `*` nor a range's `..` begins. */
private val STARTS_BOUND = STARTS_EXPRESSION - STAR - DOT_DOT

/** What no unit holds: brackets, separators, numbers, literals and the dots, which the grammar reads wherever they are (SPEC §2.5). */
private val NEVER_IN_A_UNIT = setOf(
    OPEN_PAREN, CLOSE_PAREN, OPEN_BRACKET, CLOSE_BRACKET, OPEN_BRACE, CLOSE_BRACE, COMMA, DOT, DOT_DOT, ELLIPSIS,
    NUMBER, STRING, MULTILINE_STRING, TAGGED, REFUSED, NEWLINE, DOC_COMMENT, END,
)

private const val MAX_UNIT_POWER = Int.MAX_VALUE.toLong()

/** Whether [kind], after [operator], begins an operand of it: a `*` only an arm's, and neither a sign nor a `..` one of `..` or a tighter
 * operator (SPEC §2.6). */
private fun beginsOperandOf(operator: TokenKind, kind: TokenKind): Boolean = when (kind) {
    STAR -> operator == PIPE
    MINUS, DOT_DOT -> !bindsAsRangeOrTighter(operator)
    else -> kind in STARTS_EXPRESSION
}

/** Whether the token at raw [index] is a unit's, as the grammar has no use for it there: an operator with no operand of its own after
 * it, or what the grammar never reads after a value (SPEC §2.5). */
private fun TokenCursor.inUnitAt(index: Int): Boolean {
    val kind = kindAt(index)
    if (kind in NEVER_IN_A_UNIT || kind == NAME || kind == SUPERSCRIPT) return false
    return kind !in INFIX_OPERATORS || !beginsOperandOf(kind, kindAt(visibleIndex(index + 1)))
}

/** A unit as a number's position gives it: its terms, the raw index past its last token, and what is wrong in it. */
private class PlacedUnit(val terms: List<UnitTerm>, val end: Int, val problems: List<UnitProblem>)

/** What is wrong in a unit, said at [token]. */
private class UnitProblem(val message: String, val token: Token)

/** The unit of the number before raw [index]: what the grammar does not read there, from the next token on the number's line to a space
 * or a line end; null where the grammar reads it (SPEC §2.5). */
private fun TokenCursor.unitAt(index: Int): PlacedUnit? {
    val first = tokenAt(index)
    if (if (first.kind == NAME) first.text == "if" else !inUnitAt(index)) return null
    val terms = arrayListOf<UnitTerm>()
    val problems = arrayListOf<UnitProblem>()
    val name = StringBuilder()
    var power: Int? = null
    var below = false
    var awaiting: Token? = null
    fun close() {
        if (name.isNotEmpty()) terms.add(UnitTerm(foldName(name.toString()), (if (below) -1 else 1) * (power ?: 1)))
        name.setLength(0)
        power = null
    }
    var at = index
    while (at == index || tokenAt(at).span.start == tokenAt(at - 1).span.end) {
        val token = tokenAt(at)
        when {
            token.kind == NAME -> {
                val parts = token.text.split(MIDDLE_DOT)
                if (power != null && parts.first().isNotEmpty()) break
                for ((place, part) in parts.withIndex()) {
                    if (place > 0) {
                        if (name.isEmpty()) problems.add(UnitProblem("`·` joins a unit's names and begins none, as in `N·m`", token))
                        close()
                        awaiting = token
                    }
                    if (part.isNotEmpty()) {
                        name.append(part)
                        awaiting = null
                    }
                }
            }
            token.kind == SUPERSCRIPT -> {
                if (name.isEmpty() || power != null) break
                val written = token.value as TokenValue.Superscript
                val digits = written.digits.fold(0L) { total, digit -> minOf(total * 10 + (digit - '0'), MAX_UNIT_POWER) }.toInt()
                if (digits == 0) problems.add(UnitProblem("${quoted("$name${token.text}")} is no unit — leave it out", token))
                power = when {
                    digits == 0 -> 1
                    written.negative -> -digits
                    else -> digits
                }
            }
            token.kind == SLASH && name.isNotEmpty() && continuesUnit(at + 1) -> {
                close()
                if (below) {
                    val message = "a second `/` in a unit — all that follows the first is below the line, as in `kg/m·s²`"
                    problems.add(UnitProblem(message, token))
                }
                below = true
            }
            inUnitAt(at) -> {
                if (power != null) break
                name.append(token.text)
                awaiting = null
            }
            else -> break
        }
        at++
    }
    awaiting?.let { problems.add(UnitProblem("`·` joins a unit's names, and none follows it", it)) }
    close()
    return PlacedUnit(terms, at, problems)
}

/** Whether the token at raw [index], written straight after a unit's `/`, begins the unit's next term. */
private fun TokenCursor.continuesUnit(index: Int): Boolean {
    val token = tokenAt(index)
    if (token.span.start != tokenAt(index - 1).span.end) return false
    return if (token.kind == NAME) !token.text.startsWith(MIDDLE_DOT) else inUnitAt(index)
}

/** A unit's terms as a quantity spells them, `kg·m/s²`: what `1` and [text] read as alone; null where that is no unit (SPEC §6.2). */
internal fun parseUnit(text: String): List<UnitTerm>? {
    val lexed = Lexer(Fragment("unit", "1$text")).lex()
    val tokens = lexed.tokens
    if (lexed.errors.isNotEmpty() || tokens.first().kind != NUMBER || tokens.getOrNull(1)?.span?.start != 1) return null
    val cursor = TokenCursor(tokens)
    val unit = cursor.unitAt(1) ?: return null
    if (unit.problems.isNotEmpty() || cursor.tokenAt(unit.end - 1).span.end != tokens.last().span.start) return null
    return unit.terms
}

/** What may follow a field's name; a contextual keyword before one is a field. */
private val FIELD_VERBS = setOf(COLON, QUESTION, EQUALS)

/** Tokens that end a list item, after which a bare `if` is a value, not a conditional. */
private val ITEM_ENDS = setOf(COMMA, CLOSE_BRACKET, NEWLINE, END)

private val ENTRY_ENDS = ITEM_ENDS + CLOSE_BRACE

/** What may follow a dot: a name, or one quoted, as a key may be (SPEC §2.3). */
private val NAMES_AFTER_A_DOT = setOf(NAME, STRING, MULTILINE_STRING)

private val LINE_BREAK = Regex("\r?\n")

/** A fragment and its syntax tree, as a load reads it. */
internal class ParsedFragment(val fragment: Fragment, val document: Document)

/** [name] where it is an identifier, as a message writes it; else `name`. */
private fun identified(name: String?): String = if (name != null && isIdentifier(name)) name else "name"
