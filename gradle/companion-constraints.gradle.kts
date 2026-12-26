// A companion can pull in older transitive defaults in isolation. Reuse the reviewed host
// versions as constraints only. This does not add unused host libraries to an APK.
val hostVersions = providers.fileContents(rootProject.layout.projectDirectory.file("app/release.lockfile"))
    .asText.get().lineSequence()
    .filter { "releaseRuntimeClasspath" in it.substringAfter('=', "").split(',') }
    .map { it.substringBefore('=') }
    .filter { it.count { ch -> ch == ':' } == 2 }
    .toList()

dependencies {
    constraints {
        hostVersions.forEach { add("implementation", it) }
    }
}
