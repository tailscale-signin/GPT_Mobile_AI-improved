package dev.chungjungsoo.gptmobile.data.repository

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
import dev.chungjungsoo.gptmobile.data.database.dao.LocalModelDao
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelDownloadPaths
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelImportResult
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelLocator
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelReconciler
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelStatus
import dev.chungjungsoo.gptmobile.data.localmodel.LocalModelTransferGuard
import dev.chungjungsoo.gptmobile.data.localmodel.ReconcileAction
import dev.chungjungsoo.gptmobile.data.localmodel.SocVariantResolver
import dev.chungjungsoo.gptmobile.data.worker.LocalModelDownloadWorker
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class LocalModelRepositoryImpl(
    private val context: Context,
    private val localModelDao: LocalModelDao,
    private val deviceSocModel: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diskFiles: (() -> Set<String>)? = null,
    private val workInfos: (() -> Flow<List<WorkInfo>>)? = null,
    private val externalFilesDir: (() -> File?)? = null
) : LocalModelRepository {

    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    override fun observeAll(): Flow<List<LocalModel>> = localModelDao.observeAll()

    override fun observeWorkInfos(): Flow<List<WorkInfo>> = workInfosFlow()

    override suspend fun getById(catalogEntryId: String): LocalModel? = localModelDao.getById(catalogEntryId)

    override suspend fun resolveDownloadedPath(catalogEntryId: String): String? = withContext(ioDispatcher) {
        awaitModelPreparation()
        val model = localModelDao.getById(catalogEntryId) ?: return@withContext null
        if (model.status != LocalModelStatus.READY) return@withContext null
        val file = storedFile(LocalModelDownloadPaths.relativeFilePath(model.catalogEntryId, model.commitHash, model.fileName))
        if (!file.isFile ||
            !file.canRead() ||
            file.length() <= 0L ||
            (model.totalBytes > 0L && file.length() != model.totalBytes)
        ) {
            localModelDao.updateStatus(catalogEntryId, LocalModelStatus.FAILED, System.currentTimeMillis() / 1000)
            return@withContext null
        }
        file.absolutePath
    }

    override suspend fun startDownload(entry: CatalogEntry) {
        if (!dev.chungjungsoo.gptmobile.RuntimePlugin.LOCAL.available) return
        awaitModelPreparation()
        withContext(ioDispatcher) {
            LocalModelTransferGuard.mutex(entry.id).withLock {
                val existing = localModelDao.getById(entry.id)
                if (existing?.status == LocalModelStatus.DOWNLOADING && entry.id in activeDownloadIds()) {
                    return@withLock
                }
                val resolved = SocVariantResolver.resolveForRuntime(entry, deviceSocModel)
                LocalModelDownloadPaths.requireValidPathSegments(entry.id, resolved.commitHash, resolved.fileName)
                val relativeDirectory = LocalModelDownloadPaths.relativeDirectory(entry.id, resolved.commitHash)
                val root = roots().firstOrNull { File(it, relativeDirectory).exists() } ?: storageRoot()
                val generation = LocalModelTransferGuard.begin(context.noBackupFilesDir, entry.id)
                dev.chungjungsoo.gptmobile.data.localmodel.LocalModelMetadata.save(File(root, relativeDirectory), entry)
                val now = System.currentTimeMillis() / 1000
                localModelDao.upsert(
                    LocalModel(
                        catalogEntryId = entry.id,
                        commitHash = resolved.commitHash,
                        fileName = resolved.fileName,
                        relativeDirectory = relativeDirectory,
                        totalBytes = resolved.sizeInBytes,
                        status = LocalModelStatus.DOWNLOADING,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now
                    )
                )

                val inputData = Data.Builder()
                    .putString(LocalModelDownloadWorker.KEY_GENERATION, generation)
                    .putBoolean(LocalModelDownloadWorker.KEY_INTERNAL_STORAGE, root.canonicalFile == context.filesDir.canonicalFile)
                    .putString(LocalModelDownloadWorker.KEY_CATALOG_ENTRY_ID, entry.id)
                    .putString(LocalModelDownloadWorker.KEY_DISPLAY_NAME, entry.displayName)
                    .putString(LocalModelDownloadWorker.KEY_DOWNLOAD_URL, resolved.downloadUrl)
                    .putString(LocalModelDownloadWorker.KEY_COMMIT_HASH, resolved.commitHash)
                    .putString(LocalModelDownloadWorker.KEY_SHA256, resolved.sha256)
                    .putString(LocalModelDownloadWorker.KEY_FILE_NAME, resolved.fileName)
                    .putLong(LocalModelDownloadWorker.KEY_TOTAL_BYTES, resolved.sizeInBytes)
                    .putBoolean(LocalModelDownloadWorker.KEY_REQUIRES_HF_AUTH, entry.isGated)
                    .build()

                val request = OneTimeWorkRequestBuilder<LocalModelDownloadWorker>()
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(
                            if (context.getSharedPreferences("local-model-downloads", Context.MODE_PRIVATE).getBoolean("wifiOnly", false)) NetworkType.UNMETERED else NetworkType.CONNECTED
                        ).build()
                    )
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        LocalModelDownloadWorker.INITIAL_BACKOFF_SECONDS,
                        TimeUnit.SECONDS
                    )
                    .setInputData(inputData)
                    .addTag(LocalModelDownloadWorker.WORK_TAG)
                    .addTag(LocalModelDownloadWorker.idTag(entry.id))
                    .build()

                workManager.enqueueUniqueWork(
                    LocalModelDownloadPaths.uniqueWorkName(entry.id),
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            }
        }
    }

    override suspend fun cancelDownload(catalogEntryId: String) {
        awaitModelPreparation()
        withContext(ioDispatcher) {
            workManager.cancelUniqueWork(LocalModelDownloadPaths.uniqueWorkName(catalogEntryId))
            LocalModelTransferGuard.mutex(catalogEntryId).withLock {
                LocalModelTransferGuard.begin(context.noBackupFilesDir, catalogEntryId)
                val row = localModelDao.getById(catalogEntryId) ?: return@withLock
                val plan = LocalModelReconciler.planUserCancel()
                if (plan.deleteFiles) {
                    roots().forEach { root -> check(File(root, row.relativeDirectory).deleteRecursively()) { "Model files could not be deleted. Retry cleanup." } }
                }
                if (plan.deleteRow) {
                    localModelDao.deleteById(catalogEntryId)
                } else if (row.status == LocalModelStatus.DOWNLOADING) {
                    localModelDao.updateStatus(
                        catalogEntryId = catalogEntryId,
                        status = plan.newStatus,
                        updatedAt = System.currentTimeMillis() / 1000
                    )
                }
            }
        }
    }

    override suspend fun deleteModel(catalogEntryId: String) {
        awaitModelPreparation()
        withContext(ioDispatcher) {
            LocalModelDownloadPaths.requireValidPathSegments(catalogEntryId)
            workManager.cancelUniqueWork(LocalModelDownloadPaths.uniqueWorkName(catalogEntryId))
            LocalModelTransferGuard.mutex(catalogEntryId).withLock {
                LocalModelTransferGuard.begin(context.noBackupFilesDir, catalogEntryId)
                roots().forEach { root ->
                    val directory = File(File(root, LocalModelDownloadPaths.MODELS_DIR), catalogEntryId)
                    directory.listFiles().orEmpty().filter { it.isDirectory }.forEach { dev.chungjungsoo.gptmobile.data.localmodel.LinkedModelSources.forget(it) }
                    check(directory.deleteRecursively()) { "Model files could not be deleted. Retry cleanup." }
                }
                localModelDao.deleteById(catalogEntryId)
                dev.chungjungsoo.gptmobile.data.localmodel.LocalModelInstallationEpoch.changed()
            }
        }
    }

    override suspend fun importCustomModel(
        inputStream: InputStream,
        fileName: String
    ): LocalModelImportResult = importWithProgress(inputStream, fileName, {}, {})

    override suspend fun importWithProgress(inputStream: InputStream, fileName: String, checkCurrent: () -> Unit, progress: (Long) -> Unit): LocalModelImportResult = performImport(inputStream, fileName, checkCurrent, progress, null)

    override suspend fun importPersisted(inputStream: InputStream, fileName: String, jobId: String, checkCurrent: () -> Unit, progress: (Long) -> Unit): LocalModelImportResult = performImport(inputStream, fileName, checkCurrent, progress, jobId)

    private suspend fun performImport(inputStream: InputStream, fileName: String, checkCurrent: () -> Unit, progress: (Long) -> Unit, stagingId: String?): LocalModelImportResult = withContext(ioDispatcher) {
        awaitModelPreparation()
        val root = storageRoot()
        val result = if (fileName.endsWith(".localmodel", true) || fileName.endsWith(".zip", true)) {
            dev.chungjungsoo.gptmobile.data.localmodel.ModelBundleInstaller.install(inputStream, root, checkCurrent = checkCurrent, stagingId = stagingId, onProgress = progress)
        } else if (fileName.endsWith(".gguf", true)) {
            dev.chungjungsoo.gptmobile.data.localmodel.GgufImportAdapter.install(inputStream, root, checkCurrent, progress, stagingId)
        } else {
            LocalModelLocator.importModel(
                inputStream = inputStream,
                fileName = fileName,
                targetModelsRootDir = root,
                checkCurrent = checkCurrent,
                onProgress = progress,
                stagingId = stagingId
            )
        }
        registerInstallation(result, fileName, checkCurrent)
        result
    }

    override suspend fun linkSource(source: android.net.Uri, folder: Boolean, checkCurrent: () -> Unit, progress: (Long) -> Unit): LocalModelImportResult = withContext(ioDispatcher) {
        awaitModelPreparation()
        val result = dev.chungjungsoo.gptmobile.data.localmodel.LocalModelReferenceInstaller.install(context, source, folder, storageRoot(), checkCurrent, progress)
        registerInstallation(result, (result as? LocalModelImportResult.Success)?.record?.fileName.orEmpty(), checkCurrent)
        result
    }

    private suspend fun registerInstallation(result: LocalModelImportResult, fileName: String, checkCurrent: () -> Unit) {
        if (result is LocalModelImportResult.Success) {
            LocalModelTransferGuard.mutex(result.record.catalogEntryId).withLock {
                checkCurrent()
                check(File(result.absoluteFilePath).isFile) { "Model was removed during import; choose the source again." }
                if (result.record.fileName == "manifest.json") {
                    val file = File(result.absoluteFilePath)
                    val artifact = dev.chungjungsoo.gptmobile.data.localmodel.ArtifactManifestStore.read(file)
                    dev.chungjungsoo.gptmobile.data.localmodel.LocalModelMetadata.save(
                        checkNotNull(file.parentFile),
                        CatalogEntry(
                            id = result.record.catalogEntryId,
                            displayName = artifact.familyId + if (artifact.runtime == dev.chungjungsoo.gptmobile.data.localmodel.ArtifactRuntime.LLAMA_CPP) " · GGUF" else " · GenieX Preview",
                            sizeInBytes = result.sizeBytes,
                            familyId = artifact.familyId,
                            variantLabel = artifact.runtime.name,
                            manifestVersion = artifact.schemaVersion,
                            runtimeRequirement = "${artifact.runtime.name.lowercase()}:${artifact.runtimeVersion}",
                            capabilities = dev.chungjungsoo.gptmobile.data.catalog.CatalogCapabilities(vision = artifact.vision),
                            upstreamRevision = artifact.sourceRevision,
                            precision = artifact.weightPrecision.orEmpty(),
                            supportedAccelerators = artifact.supportedBackends.toList(),
                            maxContextTokens = artifact.contextTokens,
                            defaultConfig = dev.chungjungsoo.gptmobile.data.catalog.CatalogDefaultConfig(topK = 20, topP = .8f, temperature = .7f, maxTokens = minOf(512, artifact.contextTokens / 4)),
                            socToModelFiles = artifact.soc?.let { mapOf(it to dev.chungjungsoo.gptmobile.data.catalog.SocVariant(modelFile = "manifest.json", contextSize = artifact.contextTokens)) }.orEmpty()
                        )
                    )
                }
                if (result.record.fileName != "manifest.json") {
                    dev.chungjungsoo.gptmobile.data.localmodel.LocalModelMetadata.save(
                        File(result.absoluteFilePath).parentFile!!,
                        dev.chungjungsoo.gptmobile.data.localmodel.LocalModelPackages.forImportedLiteRtModel(
                            id = result.record.catalogEntryId,
                            originalFileName = fileName,
                            installedFileName = result.record.fileName,
                            sizeInBytes = result.sizeBytes,
                            previousEntry = dev.chungjungsoo.gptmobile.data.localmodel.LocalModelMetadata.readFromDirectory(
                                File(result.absoluteFilePath).parentFile!!
                            )
                        )
                    )
                }
                val now = System.currentTimeMillis() / 1000
                val existing = localModelDao.getById(result.record.catalogEntryId)
                localModelDao.upsert(
                    LocalModel(
                        catalogEntryId = result.record.catalogEntryId,
                        commitHash = result.record.commitHash,
                        fileName = result.record.fileName,
                        relativeDirectory = result.record.relativeDirectory,
                        totalBytes = if (result.record.fileName == "manifest.json" || dev.chungjungsoo.gptmobile.data.localmodel.LinkedModelSources.isLinked(File(result.absoluteFilePath).parentFile!!)) File(result.absoluteFilePath).length() else result.sizeBytes,
                        status = LocalModelStatus.READY,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now
                    )
                )
                dev.chungjungsoo.gptmobile.data.localmodel.LocalModelInstallationEpoch.changed()
            }
        }
    }

    override suspend fun totalStorageUsed(): Long = withContext(ioDispatcher) {
        roots().sumOf { root ->
            File(root, LocalModelDownloadPaths.MODELS_DIR).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    override suspend fun diskPartialBytes(record: LocalModel): Long = withContext(ioDispatcher) {
        val file = storedFile(LocalModelDownloadPaths.relativePartialFilePath(record.catalogEntryId, record.commitHash, record.fileName))
        file.takeIf { it.exists() }?.length() ?: 0L
    }

    override suspend fun reconcile() {
        withContext(ioDispatcher) {
            if (externalStorageRoot() == null) {
                runCatching { Log.w(TAG, "Skipping Local Model reconcile: external storage unavailable") }
                return@withContext
            }
            val actions = LocalModelReconciler.reconcile(
                rows = localModelDao.getAll().map { it.toRecord() },
                diskFiles = diskFilesOrDefault(),
                activeDownloadIds = activeDownloadIds()
            )
            val now = System.currentTimeMillis() / 1000
            actions.forEach { action ->
                when (action) {
                    is ReconcileAction.DeleteRow -> localModelDao.deleteById(action.catalogEntryId)

                    is ReconcileAction.MarkFailed -> localModelDao.updateStatus(
                        catalogEntryId = action.catalogEntryId,
                        status = LocalModelStatus.FAILED,
                        updatedAt = now
                    )

                    is ReconcileAction.DeleteFile -> roots().forEach { File(it, action.relativePath).delete() }
                }
            }
        }
    }

    override suspend fun awaitActiveDownloadScheduling() = withContext(ioDispatcher) {
        val snapshot = runCatching { workInfosFlow().first() }.getOrDefault(emptyList())
        val unfinished = snapshot.filter { !it.state.isFinished }
        if (unfinished.isEmpty() || unfinished.any { it.state == WorkInfo.State.RUNNING }) {
            return@withContext
        }
        withTimeoutOrNull(JOB_DELIVERY_TIMEOUT_MS) {
            workInfosFlow().first { infos ->
                val active = infos.filter { !it.state.isFinished }
                active.isEmpty() || active.any { it.state == WorkInfo.State.RUNNING }
            }
        }
        Unit
    }

    private fun externalStorageRoot(): File? = if (externalFilesDir != null) {
        externalFilesDir.invoke()
    } else {
        context.getExternalFilesDir(null)
    }

    private suspend fun awaitModelPreparation() = dev.chungjungsoo.gptmobile.presentation.FeaturePreparation.await(dev.chungjungsoo.gptmobile.presentation.StartupFeature.LOCAL_MODELS)

    private fun storageRoot(): File = externalStorageRoot() ?: context.filesDir

    private fun diskFilesOrDefault(): Set<String> = diskFiles?.invoke() ?: listModelFiles()

    private fun workInfosFlow(): Flow<List<WorkInfo>> = workInfos?.invoke()
        ?: WorkManager.getInstance(context).getWorkInfosByTagFlow(LocalModelDownloadWorker.WORK_TAG)

    private fun listModelFiles(): Set<String> = roots().flatMap { root ->
        File(root, LocalModelDownloadPaths.MODELS_DIR).walkTopDown().filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }.toSet()

    private fun roots(): List<File> = listOfNotNull(context.filesDir, externalStorageRoot()).distinctBy { it.canonicalPath }

    private fun storedFile(relativePath: String): File = roots().map { File(it, relativePath) }.firstOrNull { it.isFile } ?: File(storageRoot(), relativePath)

    private suspend fun activeDownloadIds(): Set<String> {
        val infos = runCatching { workInfosFlow().first() }.getOrDefault(emptyList())
        return infos
            .filter { !it.state.isFinished }
            .mapNotNull { info ->
                info.tags.firstNotNullOfOrNull(LocalModelDownloadWorker::catalogEntryIdFromTag)
            }
            .toSet()
    }

    private companion object {
        const val JOB_DELIVERY_TIMEOUT_MS = 2_000L
        private const val TAG = "LocalModelRepository"
    }
}
