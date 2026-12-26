# AGENTS.md

This file provides guidance to AI coding agents working on this Android codebase.

Read `docs/architecture/repository-guide.md` and the revision-bound
`docs/architecture/feature-map.json` for maintained source/test navigation.
Validate generated references after changing mapped source.

## Project Overview

GPT Mobile is an Android chat app supporting multiple AI providers (OpenAI, Anthropic, Google, Groq, Ollama, OpenRouter). Built with Kotlin, Jetpack Compose, MVVM architecture, and Hilt DI.

## Build Commands

```bash
# Development build
./gradlew assembleDebug

# Release build
./gradlew assembleRelease
./gradlew bundleRelease  # AAB format for Play Store

# Run all unit tests
./gradlew test

# Run a single test class
./gradlew test --tests "dev.chungjungsoo.gptmobile.ExampleUnitTest"

# Run a single test method
./gradlew test --tests "dev.chungjungsoo.gptmobile.ExampleUnitTest.addition_isCorrect"

# Instrumented tests (requires device/emulator)
./gradlew connectedAndroidTest

# Run single instrumented test
./gradlew connectedAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.chungjungsoo.gptmobile.ExampleInstrumentedTest

# Clean build
./gradlew clean assembleDebug
```

## Linting

- **Tool**: ktlint 1.3.1 (enforced via GitHub Actions)
- **Style**: `android_studio` code style
- **Run locally**: Use ktlint CLI or IDE integration
- Linting runs automatically on PRs to main branch
- Try `ktlint --format` and check before committing
- For annotations, A comment inside or on same line after a 'value_parameter' is not allowed. It may be placed on a separate line above.

## Code Style Guidelines

### Formatting

- **Indentation**: 4 spaces (no tabs)
- **Line length**: No hard limit (max_line_length = off)
- **Trailing commas**: Disabled
- **Final newline**: Required
- **Line endings**: LF
- **Checkstyle tool**: ktlint

### Imports

Order imports as follows (alphabetically within each group):
1. Android imports (`android.*`)
2. AndroidX imports (`androidx.*`)
3. Third-party libraries (`ai.koog.*`, `com.*`, `io.ktor.*`)
4. Dagger/Hilt (`dagger.*`)
5. Project imports (`dev.chungjungsoo.gptmobile.*`)
6. Java stdlib (`java.*`)
7. Javax (`javax.*`)
8. Kotlin/Kotlinx (`kotlin.*`, `kotlinx.*`)

Wildcard imports allowed for: `java.util.*`, `kotlinx.android.synthetic.**`

### Naming Conventions

| Element | Convention | Example |
|---------|------------|---------|
| Classes | PascalCase | `ChatViewModel`, `MessageV2` |
| Interfaces | PascalCase | `ChatRepository`, `SettingDataSource` |
| Implementations | `*Impl` suffix | `ChatRepositoryImpl` |
| ViewModels | `*ViewModel` suffix | `HomeViewModel` |
| Composables | PascalCase | `ChatScreen`, `UserChatBubble` |
| Functions | camelCase | `fetchMessages()`, `updateChatTitle()` |
| Variables | camelCase | `chatRoom`, `enabledPlatforms` |
| Private backing fields | `_` prefix | `_chatRoom`, `_question` |
| Constants | SCREAMING_SNAKE_CASE | `DB_NAME`, `DB_NAME_V2` |
| Boolean flags | `is*` prefix | `isLoaded`, `isSelectionMode` |
| Entities (versioned) | `*V2` suffix | `MessageV2`, `ChatRoomV2` |

### File Organization

- One primary class per file
- File name matches primary class name
- Related private composables can be in same file
- Package structure: `data/`, `di/`, `presentation/`, `util/`

## Type Patterns

### StateFlow for UI State

```kotlin
private val _chatRoom = MutableStateFlow(ChatRoomV2(...))
val chatRoom = _chatRoom.asStateFlow()

// Update pattern
_chatRoom.update { it.copy(title = newTitle) }
```

### Sealed Classes for States

```kotlin
sealed class ApiState {
    data object Loading : ApiState()
    data class Success(val textChunk: String) : ApiState()
    data class Error(val message: String) : ApiState()
    data object Done : ApiState()
}
```

### Data Classes with Defaults

```kotlin
data class Platform(
    val name: ApiType,
    val selected: Boolean = false,
    val token: String? = null
)
```

## Error Handling

### Flow-based API Error Handling

```kotlin
return client.executeStreaming(prompt, model = model)
    .map { chunk -> ApiState.Success(chunk.text) }
    .catch { throwable -> emit(ApiState.Error(throwable.message ?: "Unknown Error")) }
    .onStart { emit(ApiState.Loading) }
    .onCompletion { emit(ApiState.Done) }
```

### Null Safety Patterns

```kotlin
// Elvis operator for defaults
val token = platform.token ?: ""

// Safe call with let
platform.systemPrompt?.let { system(it) }

// Safe collection access
assistantMessages.getOrNull(idx)?.takeIf { idx < userMessages.lastIndex }

// checkNotNull for required SavedStateHandle values
private val chatRoomId: Int = checkNotNull(savedStateHandle["chatRoomId"])
```

### Early Returns for Validation

```kotlin
fun retryChat(platformIndex: Int) {
    if (platformIndex >= enabledPlatformsInChat.size || platformIndex < 0) return
    val platform = _enabledPlatformsInApp.value.firstOrNull { ... } ?: return
    // proceed with valid data
}
```

## Coroutine Patterns

### ViewModel Scope

```kotlin
init {
    viewModelScope.launch { fetchMessages() }
}

fun askQuestion() {
    viewModelScope.launch {
        chatRepository.completeChat(...).handleStates(...)
    }
}
```

### Composable Side Effects

```kotlin
LaunchedEffect(isIdle) {
    listState.animateScrollToItem(...)
}

val scope = rememberCoroutineScope()
scope.launch { /* one-off action */ }
```

## Compose Patterns

### State Collection

```kotlin
val chatRoom by chatViewModel.chatRoom.collectAsStateWithLifecycle()
```

### Hilt ViewModel Injection

```kotlin
@Composable
fun ChatScreen(
    chatViewModel: ChatViewModel = hiltViewModel(),
    onBackAction: () -> Unit
)
```

### Scaffold Structure

```kotlin
Scaffold(
    topBar = { ... },
    bottomBar = { ... },
    floatingActionButton = { ... }
) { innerPadding ->
    LazyColumn(modifier = Modifier.padding(innerPadding)) { ... }
}
```

### Modifier Chaining

```kotlin
Modifier
    .fillMaxWidth()
    .padding(horizontal = 16.dp)
    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(24.dp))
```

## Dependency Injection

### Module Pattern

```kotlin
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideNetworkClient(): NetworkClient = NetworkClient(OkHttp)
}
```

### Repository Binding

```kotlin
@Provides
@Singleton
fun provideChatRepository(...): ChatRepository = ChatRepositoryImpl(...)
```

## Architecture Notes

- **Java**: 21
- **Pattern**: MVVM with Repository layer
- **DI**: Hilt
- **Network**: Ktor with OkHttp engine on Android
- **Serialization**: kotlinx.serialization
- **UI**: Material 3 with dynamic theming

## Testing

Test files location:
- Unit tests: `app/src/test/kotlin/`
- Instrumented tests: `app/src/androidTest/kotlin/`

Test naming: `methodName_condition_expectedResult` or simple descriptive names

## Engineering validation and CI

Read `.github/instructions/ai-engineering.md` and `docs/architecture/repository-index.json`.
Use `bash scripts/validate-local.sh fast` for host checks and `bash scripts/validate-local.sh full`
with JDK 21 and Android SDK 37. `Required verification` is the canonical aggregate check;
its script rejects missing, skipped, failed and cancelled jobs. GitHub rules and current
head/base revisions must also be satisfied before a merge. See `docs/ci-cd/modernization.md`
for the implementation ledger and settings that require repository administration.

## Pull request review guidelines

These instructions apply to human and automated reviewers, including Codex. Review the actual PR diff against its current base, follow affected call sites and tests, and prioritize actionable regressions introduced by the change. Preserve established behavior unless the requested change explicitly supersedes it.

- **P0/P1 first:** flag exploitable security/privacy defects, data loss, unsafe device state, crashes or unusable core flows, and release-gate bypasses; also report concrete lower-priority regressions when review scope permits. Avoid speculative or style-only findings.
- Cite the affected changed file and line, triggering conditions, user-visible impact, severity, and a targeted fix or regression test. Distinguish observed evidence from inference; don't claim tests passed unless executed or independently verified. Report unreviewed scope and missing evidence, not false assurances.
- **Concurrent workers:** inspect the active PR's latest head/base and recent commits; check for lost implementations, reverted fixes, stale generated files, duplicate/conflicting owners and accidentally removed tests. Use isolated worktrees/branches for edits, fetch before integration, preserve other workers' changes, and never force-push or reset a shared branch. If head/base moves, refresh the diff and invalidate stale readiness evidence. Coordinate integration with one designated merge/release owner.
- **Android stability/performance:** check lifecycle and process death, cancellation, thread safety, main-thread I/O, ANRs, memory/native-resource leaks, unbounded queues/retries, startup, UI jank, battery/thermal regressions, permissions, OS/device variations, accessibility and storage migrations. Require representative regression tests and label device-only or performance claims unverified until measured.
- **Privacy/security:** inspect credential storage and redaction, logs/diagnostic exports, network trust, authorization and least privilege, intent/IPC boundaries, dependency/artifact integrity, injection and untrusted inputs. Do not expose secrets in review comments. Never weaken permission, authentication, signing or security gates to get a green build.
- **CI/release truth:** verify the exact current head and base, live branch/ruleset requirements, applicable check inventory (including pagination), and real conclusions; missing, pending, skipped, cancelled, stale or unknown required checks are not green. Do not weaken tests, hide failures, bypass required gates, or claim success from a partial run. A mergeable PR is not a verified release. Only an authorized coordinator may merge the expected head and publish after independent resulting-main checks and signed artifact/version/provenance verification. Do not infer publication from a workflow start or tag alone. Keep reviews read-only unless separately asked to implement fixes.

### GPT Mobile AI: high-risk review areas

- **Existing features and intelligence completion:** cover Instant, Fast, Medium, High, Extra High, PRO and Ultra as applicable; preserve chat history, streaming, usable partial answers, tool permissions and user intent. Flag false completion, empty answers marked successful, lost criteria/evidence, premature finalization, context/output starvation, stale tool inventories, endless discovery, unnecessary repeated calls and budget exhaustion without recovery. Validate cancellation, bounded retries, restart/resume, unknown-write reconciliation, model/provider fallback, agent isolation and final evidence against the actual task. Keep debug-only internal errors out of normal UX while retaining accurate typed diagnostics and friendly actionable messages.
- **GitHub integration:** check exact PR/repository/ref targeting, pagination, required-check policy, head movement, non-fast-forward recovery, idempotent remote mutations, and independent merge/release receipts. Do not treat transport success as domain success.
- **Windows Gateway:** check authenticated routing, readiness/reconnect, silent background loading, queue persistence, ownership, cancellation, duplicate execution, version negotiation, offline recovery and truthful remote execution evidence. Verify both phone and Windows sides where affected.
- **Modular plugins:** preserve remote-first base operation with missing/disabled plugins. Check installation, update/uninstall, version/ABI compatibility, signatures/hashes, storage and interrupted downloads, runtime admission, dependency isolation and graceful fallback across Local AI, Image Studio, Voice, Offline Memory, Document Studio and Maps. Distinguish packaging from device-qualified usability; do not bypass Android/Play distribution constraints.
- **Release scope:** retain the canonical Required verification aggregate, local memory admission guards, exact-source tests, generated metadata, Android/Windows compatibility and existing release-scope disclosures. Require applicable Android emulator/device, Gateway, security and modular qualification; host fixtures alone do not prove live-model, physical-device or release performance.


## Implementation and acceptance protocol

These requirements apply to coding agents as well as reviewers.

1. Before editing, record the task scope, current remote head/base, affected feature owners, existing tests and acceptance criteria. Read applicable nested instructions. Use a separate worktree or branch for overlapping work; coordinate ownership before editing shared files.
2. Preserve unrelated implementations and user data. Trace changed behavior from UI/configuration through persistence, dispatch, backend and result handling. Add a regression test that fails before the fix where practical; never delete or weaken assertions to hide a failure.
3. Maintain a task ledger mapping each requirement to changed paths, tests, observed results and outstanding limitations. Distinguish implemented, tested, integrated, merged, published and installed. A commit or successful build alone is not completion.
4. Fetch before integration and push; reconcile concurrent changes without force or destructive reset. Keep long-running qualification candidates frozen until their checks settle; batch incoming changes between runs. Requalify any changed candidate and coordinate with the designated release owner.
5. Use bounded recovery for transient failures, preserve completed work and report precise blockers for unavailable capabilities. Respect cancellation and authorization; never blindly replay an uncertain mutation.
6. Record exact revision, test commands, exit results, skips and relevant artifact identities. Compare performance against equivalent baseline workloads; report unmeasured device behavior explicitly. Never fabricate evidence.
7. Before merge, inspect all applicable required checks and live rules against the current head/base. Before publication, verify resulting-main checks, version progression, artifact hashes, signing continuity and actual release assets. Do not bypass existing gates.
8. Prefer existing CI and regression harnesses. If a safeguard lacks executable coverage, add a targeted check with a negative control when modifying that subsystem; document remaining gaps. Instructions alone are not an automated enforcement mechanism.

### Intelligence and Gateway acceptance
- Exercise ordinary chat and Gateway chat, not just benchmarks; verify model preflight terminates, queued jobs dispatch, streaming reconnects, and each accepted job reaches an explicit terminal or actionable blocked state.
- Test Instant-to-PRO differentiation, usable final-answer token reservation, retained evidence, bounded tool recovery, and no false completion. Preserve Research, Combined, Voice, Privacy and GitHub modes and existing plugin contracts.
- Keep credentials out of provider payloads and diagnostics unless explicitly authorized and necessary; enforce privacy policy across Android, Gateway and plugins. Test missing/disabled plugins and mixed compatible versions.

## Generated build facts

<!-- BEGIN GENERATED BUILD FACTS -->
Generated by `python3 scripts/sync_agent_metadata.py`. Edit build/schema sources first.

- **App version**: 0.9.66.20 (versionCode 154)
- **Min SDK**: 31
- **Compile SDK**: 37
- **Target SDK**: 37
- **Database**: Room (`ChatDatabaseV2`, schema v54) with explicit migrations
<!-- END GENERATED BUILD FACTS -->
