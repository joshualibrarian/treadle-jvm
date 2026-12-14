import com.diffplug.gradle.spotless.BaseKotlinExtension
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    kotlin("jvm") version "2.2.21"
    id("org.jetbrains.dokka-javadoc") version "2.2.0"
    id("com.vanniktech.maven.publish") version "0.37.0"
    id("com.diffplug.spotless") version "8.10.4"
}

kotlin {
    jvmToolchain(21)
    explicitApi()
    // A plugin for IntelliJ 2024.3 runs this jar on the Kotlin standard library IntelliJ bundles, 2.0.21.
    coreLibrariesVersion = "2.0.21"
    compilerOptions {
        allWarningsAsErrors = true
        apiVersion = KotlinVersion.KOTLIN_2_0
        languageVersion = KotlinVersion.KOTLIN_2_0
        optIn.add("dev.everydaythings.treadle.UnstableTreadleApi")
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled = true
        filters {
            excluded {
                annotatedWith.add("dev.everydaythings.treadle.UnstableTreadleApi")
            }
        }
    }
}

repositories {
    mavenCentral()
}

// Nothing at run time but the Kotlin standard library: a host evaluates a stranger's source with this jar.
dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter-params")
}

// The language is the spec/ submodule, or the working tree -PspecDir names; its core/ goes into the jar.
val specRoot: File = providers.gradleProperty("specDir").map { file(it) }.getOrElse(file("spec"))
val specCore: File = specRoot.resolve("core")
val specText: File = specRoot.resolve("SPEC.md")

// The standard library's fragments, in the order SPEC Appendix B gives them.
val standardLibrary = listOf("types", "math", "measures", "device")

val checkSpec = tasks.register("checkSpec") {
    group = "verification"
    description = "Checks that the language holds the standard library fragments this build loads."
    val core = specCore
    val text = specText
    val root = specRoot
    val loaded = standardLibrary
    doLast {
        if (!core.resolve("types.treadle").isFile || !text.isFile) {
            throw GradleException("$root holds no treadle language: run `git submodule update --init`.")
        }
        // A fragment core/ gains is part of the language, so a build that would leave it unloaded fails.
        val written = core.listFiles { file -> file.name.endsWith(".treadle") }.orEmpty().map { it.name.removeSuffix(".treadle") }.toSet()
        if (written != loaded.toSet()) {
            throw GradleException("$core holds ${written.sorted()}, and this build loads $loaded: list each in build.gradle.kts")
        }
    }
}

tasks.processResources {
    dependsOn(checkSpec)
    from(specCore) {
        into("treadle/core")
        include("*.treadle")
    }
}

val generatedBuild = layout.buildDirectory.dir("generated/build")
val generateBuild = tasks.register("generateBuild") {
    group = "build"
    description = "Writes Build.kt: this jar's version, the language version and the standard library's fragments."
    dependsOn(checkSpec)
    val implementationVersion = version.toString()
    val spec = specText
    val loaded = standardLibrary
    val output = generatedBuild
    inputs.property("version", implementationVersion)
    inputs.file(spec).withPropertyName("spec")
    inputs.property("standardLibrary", loaded)
    outputs.dir(output)
    doLast {
        val languageVersion = Regex("""This document specifies \*\*treadle ([0-9.]+)\*\*""").find(spec.readText())?.groupValues?.get(1)
            ?: throw GradleException("$spec does not say which treadle it specifies")
        val file = output.get().file("dev/everydaythings/treadle/Build.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package dev.everydaythings.treadle
            |
            |internal object Build {
            |    const val VERSION: String = "$implementationVersion"
            |    const val LANGUAGE_VERSION: String = "$languageVersion"
            |    val STANDARD_LIBRARY: List<String> = listOf(${loaded.joinToString { "\"$it\"" }})
            |}
            |
            """.trimMargin(),
        )
    }
}

kotlin.sourceSets.main {
    kotlin.srcDir(generateBuild)
}

apply(from = "gradle/display-width.gradle.kts")

base {
    archivesName = "treadle"
}

tasks.jar {
    manifest {
        attributes("Automatic-Module-Name" to "dev.everydaythings.treadle")
    }
    from(files("LICENSE", "UNICODE-LICENSE.txt")) { into("META-INF") }
}

tasks.test {
    useJUnitPlatform()
    // -PtestJava=25 runs the suite on another JDK than the one it is built with.
    providers.gradleProperty("testJava").orNull?.let { version ->
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(version) }
    }
    // -PmeetLawCases=… and -PmeetLawSeed=… widen the search of the meet's laws (lattice/MeetLawsTest).
    for (name in listOf("meetLawCases", "meetLawSeed")) providers.gradleProperty(name).orNull?.let { systemProperty("treadle.$name", it) }
    for (name in listOf("conformance", "examples", "core")) jvmArgumentProviders.add(LanguageDirectory(name, specRoot.resolve(name)))
    // TutorialTest runs the tutorial's Kotlin host, which the language's TUTORIAL.md writes.
    inputs.file(specRoot.resolve("TUTORIAL.md")).withPropertyName("tutorial").withPathSensitivity(PathSensitivity.RELATIVE)
    testLogging {
        events("failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

tasks.check {
    dependsOn("checkLegacyAbi")
}

// Spotless hands ktlint the settings of .editorconfig's Kotlin section only when they are passed again.
val ktlintSettings =
    file(".editorconfig").readLines()
        .map(String::trim)
        .dropWhile { it != "[*.{kt,kts}]" }
        .drop(1)
        .takeWhile { !it.startsWith("[") }
        .filter { '=' in it && !it.startsWith("#") }
        .associate { line -> line.split("=", limit = 2).map(String::trim).let { (key, value) -> key to value } }
spotless {
    fun BaseKotlinExtension.ktlintUnderEditorConfig() {
        ktlint("1.8.0").setEditorConfigPath(file(".editorconfig")).editorConfigOverride(ktlintSettings)
    }
    kotlin {
        target("src/**/*.kt")
        targetExclude("src/main/kotlin/dev/everydaythings/treadle/DisplayWidthTables.kt")
        ktlintUnderEditorConfig()
    }
    kotlinGradle {
        target("*.gradle.kts", "gradle/*.gradle.kts")
        ktlintUnderEditorConfig()
    }
}

mavenPublishing {
    configure(KotlinJvm(javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationJavadoc"), sourcesJar = SourcesJar.Sources()))
    coordinates("dev.everydaythings", "treadle", version.toString())
    publishToMavenCentral()
    // Signed only where a key is given, as CI's release job gives one: ORG_GRADLE_PROJECT_signingInMemoryKey.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
    pom {
        name = "treadle"
        description =
            "The JVM implementation of treadle, a data format like JSON, in which any value can also compute, constrain, or refer to another."
        url = "https://github.com/joshualibrarian/treadle-jvm"
        licenses {
            license {
                name = "MIT"
                url = "https://opensource.org/licenses/MIT"
                distribution = "repo"
            }
        }
        developers {
            developer {
                id = "joshualibrarian"
                name = "Joshua Chambers"
                email = "support@everydaythings.tech"
                organization = "Everyday Things"
                organizationUrl = "https://everydaythings.tech"
            }
        }
        scm {
            url = "https://github.com/joshualibrarian/treadle-jvm"
            connection = "scm:git:https://github.com/joshualibrarian/treadle-jvm.git"
            developerConnection = "scm:git:ssh://git@github.com/joshualibrarian/treadle-jvm.git"
        }
        issueManagement {
            system = "GitHub"
            url = "https://github.com/joshualibrarian/treadle-jvm/issues"
        }
    }
}

tasks.wrapper {
    gradleVersion = "9.7.1"
    distributionType = Wrapper.DistributionType.BIN
    distributionSha256Sum = "acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a"
}

/** A language directory the tests read at run time, the conformance suite, the examples or the standard library: an input by its contents. */
class LanguageDirectory(
    @get:Input val name: String,
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) val directory: File,
) : CommandLineArgumentProvider {
    override fun asArguments(): List<String> = listOf("-Dtreadle.$name=${directory.absolutePath}")
}
