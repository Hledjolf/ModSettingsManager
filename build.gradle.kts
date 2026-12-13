// Mod Settings Manager: a game-agnostic core plus one adapter per game.
// core/ is plain Java; adapters/hytale/ is the Hytale plugin, which merges core into its single jar.
// Test fixtures under fixtures/ are local plugins for the headless scenarios and are never shipped.
plugins { base }

// The dev build is <releaseVersion>+dev.<count>; `gradlew release` builds <releaseVersion> itself (see "release"
// below). Scripts under tools/ read releaseVersion from this line.
val releaseVersion = "1.1.1"

// ---- Dev build version (MOD-FOLDER-STANDARD.md, "Dev builds"), copied from CommandDeck's build.gradle.kts.
// An unreleased build is <releaseVersion>+dev.<commit count>, worked out from git when the build runs; nothing is
// stored. The commit, whether it's dirty, and the build time go in build.json inside the jar. Outside a git
// checkout the version is <releaseVersion>+dev.
// Dirty means uncommitted changes to tracked files, other than PLAYTEST.md (the ready step writes it), messages and design
// files (neither reaches the jar); untracked files
// (new inbox messages, say) don't count.
val isReleaseBuild = hasProperty("releaseBuild")
fun git(vararg args: String): String? = try {
    val p = ProcessBuilder("git", *args).directory(rootDir).redirectErrorStream(false).start()
    val out = p.inputStream.bufferedReader().readText().trim()
    if (p.waitFor() == 0) out else null
} catch (e: Exception) { null }
val devCount = git("rev-list", "--count", "HEAD")
val devCommit = git("rev-parse", "--short", "HEAD")
val devDirty = git("status", "--porcelain", "--untracked-files=no", "--", ".", ":(exclude)PLAYTEST.md", ":(exclude)design", ":(exclude)comms")
    ?.isNotEmpty() ?: false
version = if (isReleaseBuild) releaseVersion else if (devCount == null) "$releaseVersion+dev" else "$releaseVersion+dev.$devCount"
val modVersion = version.toString()
extra["isReleaseBuild"] = isReleaseBuild
fun jsonText(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
// The build record without its tests; the ready step adds them to the frozen copy.
fun buildRecordText(tests: String?) = "{\"version\": ${jsonText(version.toString())}, \"commit\": ${jsonText(devCommit ?: "unknown")}, " +
    "\"dirty\": $devDirty, \"built\": ${jsonText(java.time.OffsetDateTime.now().withNano(0).toString())}" +
    (if (tests != null) ", \"tests\": $tests" else "") + "}\n"
val buildRecord = tasks.register("buildRecord") {
    description = "Writes build.json (version, commit, dirty, built) for the dev jar."
    val out = layout.buildDirectory.dir("build-record")
    inputs.property("version", version.toString())
    inputs.property("commit", devCommit ?: "unknown")
    inputs.property("dirty", devDirty)
    outputs.dir(out)
    onlyIf { !isReleaseBuild }
    doLast { out.get().file("build.json").asFile.writeText(buildRecordText(null)) }
}
// ---- end of the dev build version block

val hytaleServerJar = (findProperty("hytaleServerJar") as String?)
    ?: "${System.getenv("APPDATA")}/Hytale/install/release/package/game/latest/Server/HytaleServer.jar"

subprojects {
    version = rootProject.version
    apply(plugin = "java")
    repositories { mavenCentral() }

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    }

    tasks.withType<JavaCompile> { options.encoding = "UTF-8" }

    // The core is the reference other games translate (MOD-FOLDER-STANDARD.md): plain Java at 17, whatever
    // the toolchain. Each adapter compiles at its game's level (Hytale 25 here; Necesse sets 17 itself).
    if (path == ":core") tasks.withType<JavaCompile> { options.release.set(17) }

    if (path == ":core" || path.startsWith(":adapters")) {
        dependencies {
            "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
            "testRuntimeOnly"("org.junit.platform:junit-platform-launcher:1.11.4")
        }
        tasks.withType<Test> {
            useJUnitPlatform()
            systemProperty("modsettings.repo", rootProject.projectDir.absolutePath)
        }
    }

    if (name.startsWith("fixture-")) {
        // Fixtures compile against the server jar, the core and the Hytale adapter (their scenarios drive the controller).
        dependencies {
            "compileOnly"(files(hytaleServerJar))
            "compileOnly"(project(":core"))
            "compileOnly"(project(":adapters:hytale"))
        }
        tasks.named<Jar>("jar") {
            archiveBaseName.set(project.name)
            archiveVersion.set("")
            destinationDirectory.set(rootProject.layout.buildDirectory.dir("mods"))
        }
    }
}

val hytaleJar = project(":adapters:hytale").tasks.named<Jar>("jar")

// ---------------------------------------------------------------------------------------------------------
// checkAdapterBoundary: core/ is game-agnostic. No file under core/ may name a game API. Adapters may.
// ---------------------------------------------------------------------------------------------------------
val checkAdapterBoundary = tasks.register("checkAdapterBoundary") {
    group = "verification"
    description = "Fails if any file under core/ uses a game API (Hytale's com.hypixel, Necesse's necesse)."
    val sources = fileTree("core") { include("**/*.java"); exclude("build/**") }
    inputs.files(sources)
    doLast {
        val banned = listOf("com.hypixel.", "necesse.")
        val offenders = sources.files.filter { f -> f.readLines().any { line -> banned.any { line.contains(it) } } }
        if (offenders.isNotEmpty()) {
            throw GradleException("Game API used in core:\n" + offenders.joinToString("\n") { " - " + it.relativeTo(projectDir) })
        }
    }
}

// ---------------------------------------------------------------------------------------------------------
// checkAdapterIsolation: an adapter depends on core only, never on another adapter (MOD-FOLDER-STANDARD.md).
// ---------------------------------------------------------------------------------------------------------
val checkAdapterIsolation = tasks.register("checkAdapterIsolation") {
    group = "verification"
    description = "Fails if an adapter project depends on another adapter project."
    val adapters = subprojects.filter { it.path.startsWith(":adapters:") }
    val deps = adapters.associate { a ->
        a.path to a.configurations.flatMap { c -> c.dependencies.withType(ProjectDependency::class.java).map { it.path } }.toSet()
    }
    doLast {
        val bad = deps.flatMap { (from, to) -> to.filter { it.startsWith(":adapters:") && it != from }.map { "$from -> $it" } }
        if (bad.isNotEmpty()) throw GradleException("An adapter depends on another adapter:\n" + bad.joinToString("\n") { " - $it" })
    }
}

// The jar must never carry Hytale classes, the server jar, assets copied from Assets.zip or decompiled code.
val checkJarContents = tasks.register("checkJarContents") {
    group = "verification"
    description = "Fails if the plugin jar contains Hytale classes, source files or anything outside the allow list."
    dependsOn(hytaleJar)
    val jarFile = hytaleJar.flatMap { it.archiveFile }
    doLast {
        val allowed = Regex("""META-INF/.*|manifest\.json|build\.json|playtest/msm-hytale-[A-Za-z0-9._-]+\.md|LICENSE|modsettings/.*\.class|modsettings/settings-sidecar\.schema\.json|Common/UI/Custom/ModSettings/[A-Za-z]+\.ui|Settings/ModSettingsManager_ModSettingsManager\.settings\.json""")
        val names = java.util.zip.ZipFile(jarFile.get().asFile).use { zf ->
            zf.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
        }
        val bad = names.filter { !allowed.matches(it) }
        if (bad.isNotEmpty()) throw GradleException("Unexpected files in the jar:\n" + bad.joinToString("\n") { " - $it" })
        val required = listOf("modsettings/app/SettingsController.class", "modsettings/model/SidecarParser.class",
            "modsettings/settings-sidecar.schema.json", "modsettings/ModSettingsPlugin.class")
        required.filter { it !in names }.forEach { throw GradleException("The jar is missing $it") }
    }
}

// ---------------------------------------------------------------------------------------------------------
// checkNoProjectMarks: this mod is a standalone product. No tracked, shipped or page-kit text may contain
// blocked terms. The words are assembled from parts so this file does not match itself.
// ---------------------------------------------------------------------------------------------------------
val checkNoProjectMarks = tasks.register("checkNoProjectMarks") {
    group = "verification"
    description = "Fails if a tracked or shipped file contains a blocked term."
    dependsOn(hytaleJar)
    val jarFile = hytaleJar.flatMap { it.archiveFile }
    val roots = listOf("core/src/main", "adapters/hytale/src/main", "schema", "gradle", "docs/page")
    val singles = listOf("README.md", "CHANGELOG.md", "LICENSE", "build.gradle.kts", "settings.gradle.kts", "gradle.properties",
        ".gitignore", ".gitattributes", "docs/SIDECAR.md", "core/build.gradle.kts", "adapters/hytale/build.gradle.kts")
    doLast {
        val words = listOf("arch" + "mage", "spell" + "bound", "master" + " of " + "magic")
        val pattern = Regex(words.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        val textExt = setOf("java", "json", "md", "txt", "bbcode", "kts", "properties", "ui", "gradle", "sh", "py", "")
        val files = singles.map { File(projectDir, it) }.filter { it.isFile } +
            roots.flatMap { r -> File(projectDir, r).walkTopDown().filter { it.isFile && it.extension.lowercase() in textExt }.toList() }
        val hits = mutableListOf<String>()
        for (f in files) {
            if (f.extension == "jar") continue
            val text = f.readText(Charsets.UTF_8)
            if (pattern.containsMatchIn(text)) hits += f.relativeTo(projectDir).invariantSeparatorsPath
        }
        java.util.zip.ZipFile(jarFile.get().asFile).use { zf ->
            zf.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                val bytes = zf.getInputStream(e).readAllBytes()
                if (pattern.containsMatchIn(String(bytes, Charsets.ISO_8859_1)) || pattern.containsMatchIn(e.name)) hits += "jar:" + e.name
            }
        }
        if (hits.isNotEmpty()) throw GradleException("Blocked terms found:\n" + hits.joinToString("\n") { " - $it" })
    }
}

tasks.named("check") {
    dependsOn(subprojects.filter { it.path == ":core" || it.path.startsWith(":adapters") }.map { it.tasks.named("check") })
    dependsOn(checkAdapterBoundary)
    dependsOn(checkAdapterIsolation)
    dependsOn(checkJarContents)
    dependsOn(checkNoProjectMarks)
}

// ---------------------------------------------------------------------------------------------------------
// release: `gradlew release` runs the whole build again as version <releaseVersion> (no +dev), runs check on it,
// and writes build/release/ModSettingsManager-<version>.jar and .zip (the jar plus README.md, LICENSE,
// CHANGELOG.md, docs/SIDECAR.md and the schema). It verifies the jar: no fixture, test, dev or Hytale files, the
// manifest version matching the release. The normal build stays a dev build.
// ---------------------------------------------------------------------------------------------------------
tasks.register<GradleBuild>("release") {
    group = "distribution"
    description = "Builds and checks version $releaseVersion and writes the jar and the zip to build/release/."
    dir = projectDir
    tasks = listOf("check", "releaseZip")
    startParameter.projectProperties = gradle.startParameter.projectProperties + mapOf("releaseBuild" to "true")
}

val releaseDir = layout.buildDirectory.dir("release")

val releaseJar = tasks.register<Copy>("releaseJar") {
    group = "distribution"
    description = "Copies the checked plugin jar to build/release. Run through gradlew release."
    dependsOn(tasks.named("check"))
    from(hytaleJar.flatMap { it.archiveFile })
    into(releaseDir)
    doFirst { if (!isReleaseBuild) throw GradleException("releaseJar runs only in a release build (gradlew release)") }
    doLast {
        val jar = releaseDir.get().file("ModSettingsManager-$modVersion.jar").asFile
        java.util.zip.ZipFile(jar).use { zf ->
            val names = zf.entries().asSequence().map { it.name }.toList()
            val bad = names.filter { it.startsWith("msmtest/") || it.startsWith("com/hypixel/") || it.contains("Test") && it.endsWith(".class") ||
                it.endsWith(".java") || it == "build.json" || it.startsWith("playtest/") }
            if (bad.isNotEmpty()) throw GradleException("Release jar contains fixture, test, dev or Hytale files: $bad")
            val manifest = String(zf.getInputStream(zf.getEntry("manifest.json")).readAllBytes(), Charsets.UTF_8)
            if (!manifest.contains("\"Version\": \"$modVersion\"")) throw GradleException("manifest.json version does not match $modVersion")
        }
    }
}

val releaseZip = tasks.register<Zip>("releaseZip") {
    group = "distribution"
    description = "Builds build/release/ModSettingsManager-<version>.zip. Run through gradlew release."
    dependsOn(releaseJar)
    archiveFileName.set("ModSettingsManager-$modVersion.zip")
    destinationDirectory.set(releaseDir)
    from(hytaleJar.flatMap { it.archiveFile })
    from(".") { include("README.md", "LICENSE", "CHANGELOG.md") }
    from("docs") { include("SIDECAR.md"); into("docs") }
    from("schema") { include("settings-sidecar.schema.json"); into("schema") }
    doLast { logger.lifecycle("Release: " + releaseDir.get().asFile) }
}

// ---- Ready builds (MOD-FOLDER-STANDARD.md 1.28, "Ready builds"). Copy this block into another mod's
// build.gradle.kts after its jar task, and set readyJar to that task.
// When check passes on a clean tree, markReady copies the dev jar to playtest/jars/ (its build.json now with the
// test counts), writes the same record beside it as <jar name>.json, and sets PLAYTEST.md's third line to
// "ready: <version>". A dirty build, a release build, or a run whose tests failed or didn't run is never ready:
// its jar stays in build/mods/ only. Runs after every check (gradlew check, gradlew build).
val readyJar = hytaleJar
val markReady = tasks.register("markReady") {
    group = "verification"
    description = "Freezes a clean, tested dev jar in playtest/jars/ and writes ready: <version> in PLAYTEST.md."
    dependsOn(readyJar, buildRecord)
    onlyIf { !isReleaseBuild }
    doLast {
        // The core's and the adapters' tests (the fixtures are plugins with no tests of their own).
        val testTasks = allprojects.filter { it.path == ":core" || it.path.startsWith(":adapters:") }
            .flatMap { it.tasks.withType<Test>().toList() }
        val notRun = testTasks.filter { !gradle.taskGraph.hasTask(it) }
        val why = when {
            devDirty -> "uncommitted changes"
            devCommit == null -> "not a git checkout"
            testTasks.isEmpty() -> "no tests"
            notRun.isNotEmpty() -> "tests didn't run: " + notRun.joinToString(", ") { it.path }
            else -> null
        }
        if (why != null) { logger.lifecycle("markReady: not ready ($why)"); return@doLast }
        var passed = 0; var failed = 0
        for (t in testTasks) {
            val dir = t.reports.junitXml.outputLocation.get().asFile
            dir.listFiles { f -> f.name.startsWith("TEST-") && f.name.endsWith(".xml") }?.forEach { f ->
                val head = Regex("<testsuite [^>]*>").find(f.readText())?.value ?: return@forEach
                fun attr(n: String) = Regex("""\b$n="(\d+)"""").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                failed += attr("failures") + attr("errors")
                passed += attr("tests") - attr("failures") - attr("errors") - attr("skipped")
            }
        }
        if (failed > 0 || passed == 0) { logger.lifecycle("markReady: not ready ($passed passed, $failed failed)"); return@doLast }
        val record = buildRecordText("{\"passed\": $passed, \"failed\": 0}")
        val jar = readyJar.get().archiveFile.get().asFile
        val jarsDir = file("playtest/jars").apply { mkdirs() }
        val frozen = File(jarsDir, jar.name)
        java.util.zip.ZipFile(jar).use { zin ->
            java.util.zip.ZipOutputStream(frozen.outputStream()).use { zout ->
                for (e in zin.entries()) {
                    zout.putNextEntry(java.util.zip.ZipEntry(e.name).apply { time = e.time })
                    if (e.name == "build.json") zout.write(record.toByteArray()) else zin.getInputStream(e).use { it.copyTo(zout) }
                    zout.closeEntry()
                }
            }
        }
        File(jarsDir, jar.name + ".json").writeText(record)
        // Only the newest ready build stays: a folder loaded whole must never hold two copies.
        jarsDir.listFiles { f -> f.name.startsWith("ModSettingsManager-") && "+dev" in f.name &&
            f.name != jar.name && f.name != jar.name + ".json" }?.forEach { it.delete() }
        val playtest = file("PLAYTEST.md")
        if (playtest.isFile) {
            val lines = playtest.readLines().toMutableList()
            val line = "ready: $version"
            if (lines.size >= 3 && lines[2].startsWith("ready:")) lines[2] = line else lines.add(minOf(2, lines.size), line)
            playtest.writeText(lines.joinToString("\n") + "\n")
        }
        logger.lifecycle("markReady: $version is ready ($passed tests passed): playtest/jars/${jar.name}")
    }
}
tasks.named("check") { finalizedBy(markReady) }
// ---- end of the ready builds block

gradle.projectsEvaluated {
    markReady.configure {
        mustRunAfter(allprojects.flatMap { it.tasks.withType<Test>().toList() })
        mustRunAfter(subprojects.mapNotNull { it.tasks.findByName("check") })
    }
}
