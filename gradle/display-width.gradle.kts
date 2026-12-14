// DisplayWidthTables.kt, the columns an error's caret is drawn by, from the Unicode Character Database that -Pucd names.
tasks.register("generateDisplayWidth") {
    group = "build"
    description = "Writes DisplayWidthTables.kt from the Unicode Character Database that -Pucd names."
    notCompatibleWithConfigurationCache("its action holds the build script")
    val ucd = providers.gradleProperty("ucd").map { file(it) }
    val target = file("src/main/kotlin/dev/everydaythings/treadle/DisplayWidthTables.kt")
    doLast {
        val database = ucd.orNull ?: throw GradleException("name the Unicode Character Database's directory: -Pucd=<dir>")
        val entry = Regex("""^([0-9A-F]+)(?:\.\.([0-9A-F]+))?\s*;\s*(\w+)""")

        fun ranges(file: String, properties: Set<String>): List<Int> {
            val picked = database.resolve(file).readLines()
                .mapNotNull { line -> entry.find(line)?.groupValues?.takeIf { it[3] in properties } }
                .map { it[1].toInt(16) to it[2].ifEmpty { it[1] }.toInt(16) }
                .sortedBy { it.first }
            val joined = mutableListOf<Int>()
            for ((first, last) in picked) {
                if (joined.isNotEmpty() && joined.last() == first - 1) joined[joined.size - 1] = last else joined += listOf(first, last)
            }
            return joined
        }

        fun listed(numbers: List<Int>): String =
            numbers.chunked(16).joinToString(",\n") { row -> "    " + row.joinToString(", ") { "0x" + it.toString(16) } }

        val widths = database.resolve("EastAsianWidth.txt")
        val version = Regex("""^# EastAsianWidth-(\d+\.\d+\.\d+)\.txt""").find(widths.readText())?.groupValues?.get(1)
            ?: throw GradleException("$widths does not say its Unicode version")
        target.writeText(
            """
            |// Generated from Unicode $version's EastAsianWidth.txt and DerivedGeneralCategory.txt by `./gradlew generateDisplayWidth`; do not edit.
            |// SPDX-License-Identifier: Unicode-3.0
            |// Unicode's data, under the licence in UNICODE-LICENSE.txt.
            |package dev.everydaythings.treadle
            |
            |/** The wide and fullwidth characters (East Asian Width W and F), as [first, last, …] ranges in order. */
            |internal val TWO_COLUMNS: IntArray = intArrayOf(
            |${listed(ranges("EastAsianWidth.txt", setOf("W", "F")))},
            |)
            |
            |/** The nonspacing and enclosing marks and the format characters (Mn, Me and Cf), as [first, last, …] ranges in order. */
            |internal val NO_COLUMNS: IntArray = intArrayOf(
            |${listed(ranges("extracted/DerivedGeneralCategory.txt", setOf("Mn", "Me", "Cf")))},
            |)
            |
            """.trimMargin(),
        )
        logger.lifecycle("wrote $target (Unicode $version)")
    }
}
