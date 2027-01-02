package dev.chungjungsoo.gptmobile.data.workspace

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatch
import dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatchRepository
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.studio.StudioLibrary
import dev.chungjungsoo.gptmobile.studio.StudioStage
import dev.chungjungsoo.gptmobile.studio.mesh.MeshLibrary
import java.io.File
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class AssistRepo(val chat: Int, val title: String, val binding: GitHubConversationContext)
internal data class AssistProject(val item: AssistHighlight, val chat: Int, val image: String? = null, val urgent: Boolean = false, val video: File? = null)
internal data class AssistProjectsView(val repos: List<AssistRepo> = emptyList(), val results: List<AssistProject> = emptyList(), val unavailable: Boolean = false)

/** Only show check names from a complete inventory for the watched revision. */
internal fun GitHubCheckWatch.assistCheckDetail(): String = buildString {
    append("$owner/$repo · ${headSha.take(10)}")
    if (draft) append(" · Draft")
    runAttempt?.let { append(" · Attempt $it") }
    if (status !in setOf("RUNNING", "FAILED", "PASSED") || headSha.isBlank() || runId != null) return@buildString
    val result = health?.takeIf { it.headSha == headSha && it.checkSelection.state == "VERIFIED" } ?: return@buildString
    val count = result.checkSelection.applicableChecks
    if (count <= 0) return@buildString
    append("\n$count ${if (count == 1) "check" else "checks"}")
    result.requiredChecks?.takeIf { it in 0..count }?.let { append(" · $it required") }
    if (status == "FAILED") {
        val issues = result.failingChecks.take(2).map { AssistBriefing.plain(it).take(72) }.filter { it.isNotBlank() }
        if (issues.isNotEmpty()) append("\nNeeds attention · ${issues.joinToString(" · ")}")
    }
}

private fun ChatRoomV2.publicForAssist() = !isArchived && !isTemporary && !privacyModeEnabled && !privacyModeLocked

/** Only observe saved events. No prompt, file path, credentials or job manifests are copied to the feed. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AssistProjects @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspace: WorkspaceRepository,
    private val settings: SettingRepository,
    private val privacy: PrivacyModeStore,
    private val checks: Provider<GitHubCheckWatchRepository>
) {
    private val database get() = workspace.database

    internal fun observe(github: Boolean, images: Boolean, meshes: Boolean, videos: Boolean): Flow<AssistProjectsView> {
        val rooms = database.chatRoomDao().observeNavigationChats().map { list -> list.filter { it.publicForAssist() } }
        val repositories = if (!github) {
            flowOf(AssistProjectsView())
        } else {
            combine(rooms, settings.observeFeatureSettings(), settings.observePlatformV2s(), database.toolConnectionDao().observeConnections()) { chats, features, _, _ ->
                chats.mapNotNull { room ->
                    features.conversationGitHub[room.id]?.takeIf { it.toolsAutomaticallyAllowed }?.let { AssistRepo(room.id, room.title, it) }
                }.take(12)
            }.flatMapLatest { scopes ->
                if (scopes.isEmpty()) return@flatMapLatest flowOf(AssistProjectsView())
                combine(scopes.map { watchEvents(it) }) { groups -> AssistProjectsView(scopes, groups.flatMap { it }) }
            }.catch { emit(AssistProjectsView(unavailable = true)) }
        }
        val art: Flow<List<AssistProject>> = if (!images) {
            flowOf(emptyList())
        } else {
            flow {
                val library = StudioLibrary.get(context)
                library.load()
                emitAll(
                    combine(rooms, library.jobs) { chats, jobs ->
                        val active = chats.associate { it.id to it.createdAt }
                        jobs.asSequence().filter { it.stage == StudioStage.COMPLETE && active[it.roomId] == it.roomCreated }.take(8).mapNotNull { job ->
                            val image = job.images.lastOrNull() ?: return@mapNotNull null
                            val file = File(image.path)
                            if (!file.isFile || image.roomId != job.roomId || file.canonicalFile.parentFile != library.directory(job.id).canonicalFile) return@mapNotNull null
                            val item = AssistHighlight(
                                "image-${job.id}", "studio", "Your image is ready", "${image.width} × ${image.height} · ${job.request.model.route.name.lowercase()}",
                                "Image Studio", "", image.createdAt, image.createdAt + 7 * ASSIST_DAY, "A render finished in a saved conversation."
                            )
                            AssistProject(item, job.roomId, file.path)
                        }.toList()
                    }
                )
            }
        }
        val models: Flow<List<AssistProject>> = if (!meshes) {
            flowOf(emptyList())
        } else {
            flow {
                val library = MeshLibrary.open(context)
                library.load()
                emitAll(
                    combine(rooms, library.records) { chats, records ->
                        val active = chats.associate { it.id to it.createdAt }
                        records.asSequence().filter { it.phase == "done" && active[it.roomId] == it.roomCreated && it.file.isNotBlank() }.take(8).mapNotNull { job ->
                            val file = library.artifact(job)
                            if (!file.isFile) return@mapNotNull null
                            val item = AssistHighlight(
                                "mesh-${job.id}", "studio", "Your 3D result is ready", job.file,
                                "3D Studio", "", job.created, job.created + 7 * ASSIST_DAY, "A saved result is available in its original chat."
                            )
                            AssistProject(item, job.roomId, file.path.takeIf { job.file == "model.png" })
                        }.toList()
                    }
                )
            }
        }
        val clips: Flow<List<AssistProject>> = if (videos) videoEvents() else flowOf(emptyList())
        return combine(repositories, art, models, clips) { git, pictures, files, saved ->
            if (privacy.snapshot().enabled) AssistProjectsView() else git.copy(results = (git.results + pictures + files + saved).sortedByDescending { it.item.at })
        }.catch { emit(AssistProjectsView(unavailable = true)) }.flowOn(Dispatchers.IO)
    }

    private fun videoEvents(): Flow<List<AssistProject>> {
        val since = (System.currentTimeMillis() - 7 * ASSIST_DAY) / 1000L
        return database.messageDao().observeAssistVideos(since).map { rows ->
            if (privacy.snapshot().enabled) return@map emptyList<AssistProject>()
            val roots = listOf(context.filesDir, context.noBackupFilesDir, context.cacheDir).map { it.canonicalFile }
            val now = System.currentTimeMillis()
            rows.mapNotNull { row ->
                val at = row.createdAt * 1000L
                if (at !in (now - 7 * ASSIST_DAY)..now) return@mapNotNull null
                val clip = row.attachments.firstNotNullOfOrNull { attachment ->
                    if (!attachment.mimeType.startsWith("video/", true)) return@firstNotNullOfOrNull null
                    val file = File(attachment.filePathForDisplay).canonicalFile
                    file.takeIf { roots.any { root -> file.startsWith(root) } && file.isFile && file.length() > 0L }
                } ?: return@mapNotNull null
                val item = AssistHighlight(
                    "video-${row.chatId}-${row.messageId}", "video", "Saved video reply", "Available on this device",
                    "Saved chat", "", at, at + 7 * ASSIST_DAY, "You enabled local video highlights from assistant replies."
                )
                AssistProject(item, row.chatId, video = clip)
            }.take(8)
        }.catch { emit(emptyList()) }
    }

    private fun watchEvents(repo: AssistRepo): Flow<List<AssistProject>> {
        val repository = checks.get()
        val scope = repo.binding
        return repository.observe(repo.chat).map { watches ->
            watches.sortedByDescending { it.updatedAt }.take(6).mapNotNull { watch ->
                if (watch.chatId != repo.chat ||
                    watch.connectionUid != scope.connectionUid ||
                    watch.profileUid != scope.mainProfileUid ||
                    !watch.owner.equals(scope.owner, true) ||
                    !watch.repo.equals(scope.repo, true) ||
                    privacy.snapshot().enabled ||
                    !repository.visibleInAssist(watch)
                ) {
                    return@mapNotNull null
                }
                val label = watch.pullNumber?.let { "PR #$it" } ?: watch.runId?.let { "Run #$it" } ?: "Checks"
                val state = when (watch.status) {
                    "PASSED" -> "Watched checks passed"
                    "RUNNING" -> "Checks in progress"
                    "RETRYING" -> "Retrying checks"
                    "UNKNOWN", "NONE" -> "Waiting for results"
                    "FAILED" -> "Checks failed"
                    "STALE" -> "Revision changed"
                    else -> watch.status.lowercase().replace('_', ' ')
                }
                val id = "${watch.id}-${watch.headSha}-${watch.status}"
                val item = AssistHighlight(
                    id, "github", "$label · $state", watch.assistCheckDetail(),
                    "GitHub", "", watch.updatedAt, watch.updatedAt + 7 * ASSIST_DAY,
                    "You’re watching checks in this chat. This result applies only to the displayed revision."
                )
                AssistProject(item, watch.chatId, urgent = watch.status in setOf("FAILED", "STALE"))
            }
        }
    }

    internal suspend fun watch(repo: AssistRepo, number: Long) {
        val room = database.chatRoomDao().getChatRoomsByIds(listOf(repo.chat)).singleOrNull()
        val scope = repo.binding
        check(number > 0 && room?.publicForAssist() == true && scope.toolsAutomaticallyAllowed)
        check(settings.getFeatureSettings().conversationGitHub[repo.chat] == scope && !privacy.snapshot().enabled)
        checks.get().subscribe(
            scope.connectionUid,
            scope.mainProfileUid,
            repo.chat,
            buildJsonObject {
                put("owner", scope.owner)
                put("repo", scope.repo)
                put("pr_number", number)
                put("follow_pr", false)
            }
        )
    }
}
