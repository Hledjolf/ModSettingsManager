// The Hytale plugin. The server jar is the API: compile-only, never bundled.
// The game-agnostic core is merged into the plugin jar, so server owners install a single file.
val hytaleServerJar = (findProperty("hytaleServerJar") as String?)
    ?: "${System.getenv("APPDATA")}/Hytale/install/release/package/game/latest/Server/HytaleServer.jar"

evaluationDependsOn(":core")

dependencies {
    "implementation"(project(":core"))
    "compileOnly"(files(hytaleServerJar))
    // Tests reuse the core's test helpers (FakePlatform, sample sidecars) and may load adapter classes.
    "testImplementation"(rootProject.project(":core").extensions.getByType<SourceSetContainer>()["test"].output)
    "testImplementation"(files(hytaleServerJar))
}

// A dev build is "1.1.0+dev.<count>" (build metadata, not a pre-release), so dependents asking for ">=1.0.2"
// accept it; the manifest and the jar's file name both carry it (MOD-FOLDER-STANDARD.md, "Dev builds").
tasks.named<ProcessResources>("processResources") {
    val manifestVersion = rootProject.version.toString()
    inputs.property("version", manifestVersion)
    filesMatching("manifest.json") { expand("version" to manifestVersion) }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("ModSettingsManager")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("mods"))
    from(project(":core").extensions.getByType<SourceSetContainer>()["main"].output)
    from(rootProject.file("LICENSE"))
    // The dev build record (build.json: version, commit, dirty, built), from the root build. A release build has none.
    if (rootProject.extra["isReleaseBuild"] != true) from(rootProject.tasks.named("buildRecord"))
    // Hytale playtest plans, for the test journal. Dev builds only: a release jar ships none.
    if (rootProject.extra["isReleaseBuild"] != true) {
        from(rootProject.file("playtest")) {
            include("msm-hytale-*.md")
            into("playtest")
        }
    }
    // Each commit makes a new file name (1.1.0+dev.<count>): drop older dev jars, so a folder loaded whole never
    // holds two copies of the plugin. Ready builds are kept in playtest/jars/.
    val mods = rootProject.layout.buildDirectory.dir("mods")
    doFirst {
        mods.get().asFile.listFiles { f -> f.name.startsWith("ModSettingsManager-") && f.name.contains("+dev") && f.name.endsWith(".jar") }
            ?.forEach { it.delete() }
    }
}
