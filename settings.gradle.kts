rootProject.name = "ModSettingsManager"

include("core")
include("adapters:hytale")
// Not in the public repository until its own release so only when it's here.
if (file("adapters/necesse/build.gradle.kts").exists()) include("adapters:necesse")

// Test fixtures: tiny plugins with a config (and a sidecar) that the headless scenarios run against.
// They are never shipped. Each fixtures/<name> with a build file is the project :fixture-<name>.
file("fixtures").listFiles()?.filter { it.name != "necesse" && File(it, "build.gradle.kts").exists() }?.sortedBy { it.name }?.forEach {
    include(":fixture-${it.name}")
    project(":fixture-${it.name}").projectDir = it
}

// The Necesse adapter's fixture mods: one project building a jar per folder under fixtures/necesse.
if (file("fixtures/necesse/build.gradle.kts").exists()) {
    include(":necesse-fixtures")
    project(":necesse-fixtures").projectDir = file("fixtures/necesse")
}
