import com.android.build.api.variant.DynamicFeatureAndroidComponentsExtension
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

abstract class ExtractPlayNative : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val archives: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:org.gradle.api.tasks.Input
    abstract val moduleName: Property<String>

    @get:org.gradle.api.tasks.InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rules: RegularFileProperty

    @get:org.gradle.api.tasks.InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extractor: RegularFileProperty

    @TaskAction
    fun extract() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()
        val command = listOf(
            "python3",
            extractor.get().asFile.absolutePath,
            moduleName.get(),
            output.absolutePath,
            rules.get().asFile.absolutePath
        ) + archives.files.sortedBy { it.absolutePath }.map { it.absolutePath }
        val process = ProcessBuilder(command).inheritIO().start()
        check(process.waitFor() == 0) { "Play native payload extraction failed for ${moduleName.get()}" }
    }
}

val payloadName = extra["playPayloadModule"] as String
evaluationDependsOn(":app")
extensions.configure<DynamicFeatureAndroidComponentsExtension> {
    onVariants { variant ->
        val capitalized = variant.name.replaceFirstChar { it.uppercase() }
        val runtime = project(":app").configurations.getByName("${variant.name}RuntimeClasspath")
        val aars = runtime.incoming.artifactView {
            isLenient = true
            attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
        }.files
        val task = tasks.register<ExtractPlayNative>("extract${capitalized}PlayNative") {
            archives.from(aars)
            // Project runtime variants do not always expose their AAR as an
            // artifact-view result. Build the native runtime AAR explicitly.
            val runtimeProject = when (payloadName) {
                "local" -> "local-gguf-runtime"
                "voice" -> "local-kokoro-runtime"
                else -> null
            }
            if (runtimeProject != null) {
                dependsOn(":$runtimeProject:bundle${capitalized}Aar")
                archives.from(rootProject.file("$runtimeProject/build/outputs/aar/$runtimeProject-${variant.name}.aar"))
            }
            moduleName.set(payloadName)
            rules.set(rootProject.layout.projectDirectory.file("gradle/play-native-ownership.json"))
            extractor.set(rootProject.layout.projectDirectory.file("scripts/play_delivery/extract_native.py"))
            outputDirectory.set(layout.buildDirectory.dir("generated/playNative/${variant.name}"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, ExtractPlayNative::outputDirectory)
    }
}
