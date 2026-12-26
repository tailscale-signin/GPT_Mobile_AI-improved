package dev.chungjungsoo.gptmobile.data.localruntime

import android.content.Context
import android.os.Build
import dev.chungjungsoo.gptmobile.BuildConfig
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object RuntimeEvidenceIdentity {
    fun hash(value: String): String = PackageDigest.sha256(value.toByteArray(Charsets.UTF_8))

    suspend fun key(context: Context, spec: LocalEngineSpec, sampler: String = "runtime_default", workload: String = "plain_text"): RuntimeQualificationKey = withContext(Dispatchers.IO) {
        RuntimePlugin.LOCAL.requireInstalled()
        val cache = File(context.noBackupFilesDir, "model-identity-cache")
        val artifact = artifactDigest(File(spec.modelPath), cache)
        val artifactRuntime = if (spec.modelPath.endsWith("manifest.json")) dev.chungjungsoo.gptmobile.data.localmodel.ArtifactManifestStore.read(File(spec.modelPath)).runtime else null
        val scope = RuntimeBinaryScope.resolve(artifactRuntime, spec.accelerator, spec.visionAccelerator.takeIf { spec.isVisionEnabled }, BuildConfig.GENIEX_ENABLED)
        // The selected spec often predates extraction of split APK libraries. Include the actual
        // dispatch directory and verified inventory, including ABI, in the comparison identity.
        val companion = if (RuntimePlugin.LOCAL.bundled) null else context.packageManager.getPackageInfo(PluginProtocol.LOCAL_PACKAGE, 0)
        val qnn = if (companion == null && scope == RuntimeBinaryScope.LITERT_QNN) QnnEnvironment.prepareForExecution(context) else null
        val libraryDirectories = if (companion != null) emptyList() else listOfNotNull(context.applicationInfo.nativeLibraryDir, qnn?.dispatchDir, spec.litertDispatchLibDir).distinct()
        val dispatch = libraryDirectories.flatMapIndexed { index, path ->
            File(path).listFiles().orEmpty().filter { scope.includesLibrary(it.name) }.map { file ->
                "$index:${file.name}:" + PackageDigest.journalIdentity(file, cache)
            }
        }.sorted().joinToString("|")
        RuntimeQualificationKey(
            deviceIdentity = hash("${Build.MANUFACTURER}|${Build.MODEL}|${Build.SOC_MODEL}|${android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)}"),
            firmwareDigest = hash(Build.FINGERPRINT),
            runtimeIdentity = scope.identity(RuntimeBinaryVersions(BuildConfig.LITERT_LM_VERSION, BuildConfig.QAIRT_VERSION, BuildConfig.GENIEX_VERSION, RuntimeCapabilityRegistry.GGUF_REVISION)),
            dispatchDigest = when {
                companion != null -> hash("${companion.packageName}|${companion.longVersionCode}|${companion.lastUpdateTime}|${PluginProtocol.VERSION}")
                qnn == null -> hash(dispatch)
                else -> hash(listOf(dispatch, qnn.processAbi, qnn.libraryDigestStatus, qnn.libraryInventory.sorted()).joinToString("|"))
            },
            suiteVersion = if (qnn?.isReady == true && qnn.libraryDigestStatus == "TRUSTED_HASH_PASS" && qnn.libraryInventory.isNotEmpty()) 2 else 1,
            artifactDigest = artifact,
            backend = spec.accelerator,
            visionBackend = spec.visionAccelerator.takeIf { spec.isVisionEnabled },
            contextTokens = spec.maxTokens,
            samplerIdentity = sampler,
            speculativeDecoding = spec.speculativeDecoding,
            workload = workload,
            cpuThreads = spec.cpuThreads,
            ggufBatchTokens = spec.ggufBatchTokens,
            ggufMicroBatchTokens = spec.ggufMicroBatchTokens,
            ggufPromptThreads = spec.ggufPromptThreads,
            cacheEnabled = spec.cacheEnabled,
            ggufGpuLayers = spec.ggufGpuLayers
        )
    }

    internal fun artifactDigest(model: File, cache: File): String {
        val manifestDigest = PackageDigest.validateInstalledCached(dev.chungjungsoo.gptmobile.data.localmodel.LinkedModelSources.resolveFile(model), cache)
        if (!model.name.endsWith("manifest.json")) return manifestDigest
        val manifest = dev.chungjungsoo.gptmobile.data.localmodel.ArtifactManifestStore.read(model)
        require(manifest.files.isNotEmpty() && manifest.files.size <= 256 && manifest.files.map { it.path.lowercase() }.distinct().size == manifest.files.size) { "Invalid artifact file inventory" }
        val actualFiles = manifest.files.sortedBy { it.path }.map { declared ->
            val file = dev.chungjungsoo.gptmobile.data.localmodel.ModelArtifactManifest.safeFile(requireNotNull(model.parentFile), declared.path)
            require(file.isFile && file.length() == declared.sizeBytes && declared.sizeBytes > 0) { "Missing or truncated model asset" }
            val actual = PackageDigest.verifyInstalledAssetCached(file, declared.sha256)
            require(actual.equals(declared.sha256, ignoreCase = true)) { "Model asset checksum mismatch; native initialization blocked" }
            declared.path + ":" + actual
        }
        return hash(manifestDigest + "|" + actualFiles.joinToString("|"))
    }

    fun plan(key: RuntimeQualificationKey): LocalExecutionPlan = LocalExecutionPlan(
        id = hash(key.toString()),
        artifactDigest = key.artifactDigest,
        runtimeFamily = key.runtimeIdentity,
        languageBackend = key.backend,
        visionBackend = key.visionBackend,
        speculativeDecoding = key.speculativeDecoding,
        contextTokens = key.contextTokens,
        tokenizerTemplateIdentity = key.artifactDigest
    )
}
