package dev.chungjungsoo.gptmobile.data.localruntime.ipc

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import dev.chungjungsoo.gptmobile.data.localmodel.ArtifactManifestStore
import dev.chungjungsoo.gptmobile.data.localmodel.ArtifactRuntime
import dev.chungjungsoo.gptmobile.data.localmodel.GgufImportAdapter
import dev.chungjungsoo.gptmobile.data.localmodel.LinkedModelSources
import dev.chungjungsoo.gptmobile.data.localmodel.ModelArtifactManifest
import dev.chungjungsoo.gptmobile.data.localmodel.PackageDigest
import dev.chungjungsoo.gptmobile.data.localruntime.LocalModelCapabilities
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCapabilityRegistry
import dev.chungjungsoo.gptmobile.data.localruntime.ggufCompatibilityWarnings
import dev.chungjungsoo.gptmobile.data.localruntime.localEngineTuning
import dev.chungjungsoo.gptmobile.data.localruntime.uniformGgufKvBytesPerToken
import java.io.Closeable
import java.io.File

/** Only an installed weight file may be shared. The host owns storage, URI grants and profiles. */
internal class LocalArtifact private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val sha256: String,
    private val allowFallback: Boolean,
    val capabilities: LocalModelCapabilities?
) : Closeable {
    fun attach(bundle: Bundle) {
        bundle.putParcelable("weights", descriptor)
        bundle.putBoolean("allowFallback", allowFallback)
        bundle.putString("sha256", sha256)
        bundle.putString("format", if (capabilities == null) "litertlm" else "gguf")
    }

    override fun close() = descriptor.close()

    companion object {
        /** Apply only local engine preferences. Full settings can contain unrelated private data. */
        fun forCompanion(packet: RuntimeWire): RuntimeWire {
            val spec = packet.spec
            val tuning = packet.settings?.localEngineTuning()
            require(spec?.litertDispatchLibDir == null)
            val effective = if (spec == null || spec.tuningLocked || tuning == null) {
                spec
            } else {
                spec.copy(
                    cpuThreads = tuning.cpuThreads,
                    cacheEnabled = tuning.cacheEnabled,
                    ggufBatchTokens = tuning.ggufBatchTokens,
                    ggufMicroBatchTokens = minOf(tuning.ggufMicroBatchTokens, tuning.ggufBatchTokens),
                    ggufPromptThreads = tuning.ggufPromptThreads,
                    speculativeDecoding = spec.speculativeDecoding ?: tuning.speculativeDecoding,
                    nativeMetricsEnabled = spec.nativeMetricsEnabled || tuning.nativeMetricsEnabled
                )
            }
            return packet.copy(spec = effective, settings = null)
        }

        suspend fun open(context: Context, packet: RuntimeWire, automaticFallback: Boolean): LocalArtifact? {
            val path = when (packet.operation) {
                "INSPECT" -> packet.text
                "VERIFY_RESET", "LOAD" -> requireNotNull(packet.spec).modelPath
                else -> return null
            }
            val installed = File(path).canonicalFile
            val roots = listOfNotNull(context.filesDir, context.noBackupFilesDir, context.getExternalFilesDir(null))
            require(installed.isFile && roots.any { installed.path.startsWith(it.canonicalPath + "/models/") }) {
                "Only installed model packages can be sent to Local AI Engine"
            }
            val weights: File
            val hash: String
            var capabilities: LocalModelCapabilities? = null
            if (installed.name == "manifest.json") {
                val root = requireNotNull(installed.parentFile)
                val manifest = ArtifactManifestStore.read(installed)
                check(manifest.runtime == ArtifactRuntime.LLAMA_CPP) { "This package requires the separate GenieX preview" }
                manifest.validate(root)
                require("cpu" in manifest.supportedBackends && !manifest.vision && manifest.projectorFile == null)
                weights = ModelArtifactManifest.safeFile(root, manifest.entryFile)
                hash = manifest.files.single { it.path == manifest.entryFile }.sha256.lowercase()
                val metadata = GgufImportAdapter.inspect(weights)
                require(!metadata["tokenizer.chat_template"].isNullOrBlank() && metadata["general.architecture"] == manifest.architecture)
                capabilities = LocalModelCapabilities(
                    contextTokens = minOf(manifest.contextTokens, 32768),
                    dynamicContext = true,
                    backends = RuntimeCapabilityRegistry.gguf(android.os.Build.SUPPORTED_ABIS.toList()).backends + "auto",
                    vision = false,
                    tools = false,
                    thinking = false,
                    speculative = false,
                    kvBytesPerToken = uniformGgufKvBytesPerToken(metadata),
                    compatibilityWarnings = ggufCompatibilityWarnings(metadata)
                )
                packet.spec?.let { capabilities.validate(it) }
            } else {
                require(installed.extension.equals("litertlm", ignoreCase = true)) { "Unsupported model artifact" }
                weights = LinkedModelSources.resolveFile(installed)
                hash = PackageDigest.validateInstalledCached(weights, File(context.noBackupFilesDir, "model-identity-cache"))
            }
            val fallback = automaticFallback &&
                packet.spec?.accelerator == "npu" &&
                capabilities == null &&
                !dev.chungjungsoo.gptmobile.data.localmodel.LocalModelPackages.isCompiledNpuPackage(path)
            return LocalArtifact(ParcelFileDescriptor.open(weights, ParcelFileDescriptor.MODE_READ_ONLY), hash, fallback, capabilities)
        }
    }
}
