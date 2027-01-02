package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeReview
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.PrivateBatchStore
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccess
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeRequests
import dev.chungjungsoo.gptmobile.data.openrouter.forBatch
import dev.chungjungsoo.gptmobile.data.security.AndroidSecretVault
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import dev.chungjungsoo.gptmobile.presentation.common.Route
import dev.chungjungsoo.gptmobile.presentation.theme.rememberThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.chat.OpponentChatBubble
import dev.chungjungsoo.gptmobile.presentation.ui.chat.UserChatBubble
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BatchExplorerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun interruptedPrivateBatchReopensFromAndroidKeystoreWithoutReplayingPaidRows() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "private-batch-test-" + UUID.randomUUID()
        fun vault() = AndroidSecretVault(context, alias, alias)
        val sent = mutableListOf<String>()
        val send: suspend (String) -> String = { prompt ->
            sent.add(prompt)
            if (prompt == "interrupted") throw CancellationException()
            """{"choices":[{"message":{"content":"answer"}}]}"""
        }
        try {
            val review = BatchModeReview("original", 1L, BatchModeModel("studio/text", "Studio", "4", "8"))
            val original = PrivateBatchStore(vault())
            val job = original.create(review, "first\ninterrupted\nlast", "account")
            val blocked = requireNotNull(original.execute(job.id, beforeDispatch = { false }) { send })
            assertTrue(blocked.meta().backgroundBlocked)
            assertTrue(sent.isEmpty())
            requireNotNull(original.resumeJob(review.revision, job.id))
            try {
                original.execute(job.id) { send }
                error("Expected a durable in-flight marker")
            } catch (_: CancellationException) {
                assertTrue(requireNotNull(original.get(job.id)).inFlight)
            }

            val reopened = PrivateBatchStore(vault())
            val paused = requireNotNull(reopened.execute(job.id) { error("Wait for Resume") })
            assertTrue(paused.paused && paused.meta().backgroundBlocked)
            assertEquals(1, paused.meta().uncertainRequests)
            requireNotNull(reopened.resumeJob(review.revision, job.id))
            assertTrue(requireNotNull(reopened.execute(job.id) { send }).done)
            assertEquals(listOf("first", "interrupted", "last"), sent)

            val rotated = PrivateBatchStore(vault())
            assertTrue(rotated.previousJobs("other", "replacement").isEmpty())
            val saved = rotated.previousJobs("account", "replacement").single()
            assertEquals(job.id, saved.id)
            val rows = JSONObject(requireNotNull(rotated.export(saved.revision, saved.id))).getJSONArray("results")
            assertEquals(3, rows.length())
            assertTrue(rows.getJSONObject(1).getBoolean("check_usage"))
            rotated.forget(saved.revision, saved.id)
            assertTrue(vault().references().isEmpty())
        } finally {
            val isolated = vault()
            isolated.references().forEach { isolated.delete(it) }
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
            File(context.noBackupFilesDir, alias).delete()
        }
    }

    @Test
    fun privateAndDiscountedRequestsKeepPrivacyScopedToBatch() {
        val saved = OpenRouterSettings(
            apiKey = "fixture",
            noRemoteResponseStorage = true,
            routing = OpenRouterProviderRouting(zdr = true, dataCollection = "deny", only = listOf("openai"), allowFallbacks = false)
        )
        val state = mutableStateOf(OpenRouterWorkspaceState(settings = saved))
        compose.setContent {
            MaterialTheme {
                BatchPanel {
                    BatchExecutionSelector(state.value.batchExecution, true) { state.value = state.value.copy(batchExecution = it) }
                }
            }
        }
        fun client(): OpenRouterBatchClient {
            val effective = state.value.settings.forBatch(state.value.batchExecution)
            return OpenRouterBatchClient("fixture", policy = requireNotNull(effective.routing), noRemoteStorage = effective.noRemoteResponseStorage)
        }
        val standard = compose.onNodeWithTag("batch_private")
        val discounted = compose.onNodeWithTag("batch_discounted")
        val privacy = compose.onNodeWithTag("batch_privacy_mode")
        standard.assertIsSelected()
        discounted.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        val chat = client().privateBody("studio/text", "first")
        assertFalse(chat.getBoolean("store"))
        assertTrue(chat.getJSONObject("provider").getBoolean("zdr"))
        assertEquals("deny", chat.getJSONObject("provider").getString("data_collection"))
        discounted.performClick().assertIsSelected()
        standard.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        val rows = batchModeRequests("first\nsecond", 2)
        val body = JSONObject(client().buildBatchPayload("/v1/chat/completions", "studio/text", rows))
        val provider = body.getJSONObject("provider")
        assertFalse(provider.has("zdr") || provider.has("data_collection"))
        assertEquals("openai", provider.getJSONArray("only").getString(0))
        assertFalse(provider.getBoolean("allow_fallbacks"))
        assertEquals(2, body.getJSONArray("requests").length())
        assertEquals(saved, state.value.settings)
        compose.runOnIdle { state.value = state.value.finishBatchSubmission("Submitted") }
        standard.assertIsSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        assertEquals(saved, state.value.settings)
        assertTrue(runCatching { client().buildBatchPayload("/v1/chat/completions", "studio/text", rows) }.isFailure)
    }

    @Test
    fun reviewOnlyStagesExplicitlyConfirmedFailuresAtAllSixLevels() {
        val level = mutableIntStateOf(0)
        val drafts = mutableListOf<String>()
        val fixture = """{"results":[{"custom_id":"row-3","error":"Rejected","rejected":true},{"custom_id":"row-2","error":"Interrupted","check_usage":true},{"custom_id":"row-1","response":"Good result"}]}"""
        compose.setContent {
            MaterialTheme {
                key(level.intValue) {
                    BatchExplorer(
                        fixture,
                        mapOf("row-1" to "Completed request", "row-2" to "Possibly billed", "row-3" to "Retry ${level.intValue}"),
                        level.intValue,
                        retry = { error("Retry requires source mapping") },
                        sources = mapOf("row-1" to "Completed source", "row-2" to "Uncertain source", "row-3" to "Study revision X"),
                        retryWithSources = { text, refs ->
                            assertEquals(mapOf("row-1" to "Study revision X"), refs)
                            drafts.add(text)
                        },
                        close = {},
                        runName = "Studio lighting tests for the environment and character assets",
                        chatUnavailable = level.intValue == 0
                    )
                }
            }
        }
        for (i in 0..5) {
            compose.runOnIdle { level.intValue = i }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("batch_retry_failed")).fetchSemanticsNodes().isNotEmpty()
            }
            if (i == 0) {
                compose.onNodeWithTag("batch_chat_unavailable").performScrollTo().assertIsDisplayed()
            } else {
                compose.onNodeWithTag("batch_chat_unavailable").assertDoesNotExist()
            }
            compose.onNodeWithTag("batch_retry_failed").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(i, drafts.size) }
            compose.onNodeWithText("Replace draft").performClick()
            compose.runOnIdle { assertEquals("Retry $i", drafts.last()) }
        }
        compose.runOnIdle { assertEquals(6, drafts.size) }
    }

    @Test
    fun expiredPricesRefreshWithoutReviewingOrSending() {
        val stage = mutableIntStateOf(0)
        var refreshes = 0
        var reviews = 0
        var resumed = 0
        val stale = OpenRouterWorkspaceState(loading = false, access = OpenRouterAccess("fixture"), revision = "fixture", stale = true)
        assertTrue(stale.unlocked)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BatchReviewAction(
                        count = 2,
                        needsRefresh = stage.intValue < 2,
                        busy = stage.intValue == 1,
                        canReview = stage.intValue == 3,
                        refresh = { refreshes++ },
                        review = { reviews++ }
                    )
                    BatchConnectionChip(stale) {}
                    BatchQueueControl(paused = true, pausing = false, enabled = true, canResume = stage.intValue == 3) { resumed++ }
                }
            }
        }
        compose.onNodeWithTag("batch_connection").assertTextContains("Check key")
        compose.onNodeWithTag("batch_pause_resume").assertIsNotEnabled()
        compose.onNodeWithTag("batch_refresh_prices").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(0, reviews)
            stage.intValue = 1
        }
        compose.onNodeWithTag("batch_refresh_prices").assertIsNotEnabled()
        compose.runOnIdle { stage.intValue = 2 }
        compose.onNodeWithTag("batch_review").assertIsNotEnabled()
        compose.runOnIdle { stage.intValue = 3 }
        compose.onNodeWithTag("batch_review").performClick()
        compose.onNodeWithTag("batch_pause_resume").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, resumed)
            assertEquals(1, reviews)
            assertEquals(1, refreshes)
        }
    }

    @Test
    fun failedDraftReadBlocksEditingUntilRetryAndChecksEachAccount() {
        val account = mutableStateOf("one")
        val attempts = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                val ready = batchDraftReady(account.value) { revision ->
                    attempts.add(revision)
                    attempts.size == 2
                }
                if (ready) androidx.compose.material3.Text("Editor ready")
            }
        }
        compose.onNodeWithText("Editor ready").assertDoesNotExist()
        compose.onNodeWithTag("batch_retry_restore").assertIsDisplayed().performClick()
        compose.onNodeWithText("Editor ready").assertIsDisplayed()
        compose.runOnIdle { account.value = "two" }
        compose.onNodeWithTag("batch_retry_restore").assertIsDisplayed()
        compose.onNodeWithText("Editor ready").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("one", "one", "two"), attempts) }
    }

    @Test
    fun everyNexusPaletteKeepsRunControlsReadableAndAllSixLevelsSelectable() {
        val themes = NexusPalettes.profiles
        assertTrue(themes.size >= 19)
        val theme = mutableStateOf(themes.first())
        val level = mutableIntStateOf(2)
        val route = mutableStateOf(BatchExecution.PRIVATE)
        val tab = mutableStateOf(BatchWorkspaceTab.CREATE)
        val preparing = mutableStateOf(true)
        val text = "Check UV seams\nCheck UV seams"
        var edits = 0
        compose.setContent {
            val profile = theme.value
            val colors = rememberThemeColorScheme(DynamicTheme.OFF, profile.mode == ThemeMode.DARK, profile.palette.primary, profile.palette)
            MaterialTheme(colorScheme = colors) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BatchWorkspaceTabs(tab.value, 1, enabled = !preparing.value) { tab.value = it }
                    BatchRunHeader(profile.name, "2 prompts · 1 job")
                    BatchExecutionSelector(route.value, true) { route.value = it }
                    BatchAssist(text, level.intValue, { level.intValue = it }, emptyList(), null, { edits++ }, { edits++ }, true)
                    BatchPromptLine(1, "Check UV seams", checkBatch(text, level.intValue).issueAt(2), true) { edits++ }
                }
            }
        }
        compose.onNodeWithTag("batch_create").assertIsNotEnabled()
        compose.onNodeWithTag("batch_jobs").assertIsNotEnabled()
        compose.runOnIdle { preparing.value = false }
        themes.forEach { profile ->
            compose.runOnIdle { theme.value = profile }
            compose.onNodeWithText(profile.name).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("batch_discounted").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithTag("batch_privacy_mode").assertIsOff().assertIsNotEnabled()
            compose.onNodeWithTag("batch_private").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithTag("batch_effort_strip").performScrollTo().assertIsDisplayed()
            IntelligenceEffort.entries.forEach { effort ->
                compose.onNodeWithTag("batch_level_" + effort.name.lowercase()).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
                compose.onNodeWithTag("batch_effort_title").assertTextEquals(effort.title)
                compose.onNodeWithTag("batch_prompt_2").assertTextContains("Duplicate", substring = true)
            }
            compose.onNodeWithTag("batch_jobs").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithTag("batch_results").assertIsOff().performClick().assertIsOn()
            compose.onNodeWithTag("batch_jobs").assertIsSelected().performClick()
            compose.onNodeWithTag("batch_results").assertIsOn().performClick().assertIsOff()
            compose.onNodeWithTag("batch_create").performClick().assertIsSelected()
            compose.onNodeWithTag("batch_results").assertDoesNotExist()
        }
        compose.runOnIdle { assertEquals(0, edits) }
    }

    @Test
    fun completedJobOpensStandardTurnsAndReturnsToJobsInEveryPalette() {
        val themes = NexusPalettes.profiles
        assertTrue(themes.size >= 19)
        val theme = mutableStateOf(themes.first())
        val job = BatchMeta("job", "completed", model = "studio/text", totalRequests = 2, completedRequests = 2)
        val run = BatchRun("run", listOf(job), emptyMap())
        val pending = BatchRun("pending", listOf(job.copy(status = "in_progress", totalRequests = 3, privateBatch = true)), emptyMap())
        val expected = listOf("Check the UV seams", "Inspect the edges with a checker texture.", "Check the normals", "Inspect face orientation.")
        val export = BatchRunExport(
            """{"results":[{"custom_id":"row-10","response":"${expected[3]}"},{"custom_id":"row-2","response":{"output_text":"${expected[1]}"}}]}""",
            BatchHistory(mapOf("row-2" to expected[0], "row-10" to expected[2])),
            emptyMap(),
            false
        )
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, ChatDatabaseV2::class.java).build()
        val rows = mutableStateOf(emptyList<MessageV2>())
        val key = run.chatKey("fixture")
        lateinit var nav: NavHostController
        try {
            compose.setContent {
                val p = theme.value
                val colors = rememberThemeColorScheme(DynamicTheme.OFF, p.mode == ThemeMode.DARK, p.palette.primary, p.palette)
                nav = rememberNavController()
                MaterialTheme(colorScheme = colors) {
                    CompositionLocalProvider(LocalBatchController provides nav) {
                        NavHost(nav, startDestination = Route.BATCH_MODE) {
                            composable(Route.BATCH_MODE) {
                                val scope = rememberCoroutineScope()
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    BatchPanel { BatchJobSummary(pending, true, { error("Still running") }, {}) }
                                    BatchPanel {
                                        BatchJobSummary(
                                            run,
                                            true,
                                            openChat = {
                                                scope.launch {
                                                    val saved = db.savedBatchConversation(key)
                                                    val destination = saved ?: checkNotNull(db.openBatchConversation(key, "account", null, job.model, run.total, export) { true })
                                                    val id = destination.roomId
                                                    assertEquals(listOf(id), db.chatRoomDao().existingChatIds())
                                                    assertEquals(ConversationMode.STANDARD, db.chatRoomDao().getChatRoom(id)?.conversationMode)
                                                    val messages = db.messageDao().observeMessages(id).first()
                                                    assertEquals(expected, messages.map { it.content })
                                                    assertEquals(messages.first().id, destination.firstPromptId)
                                                    messages.chunked(2).forEach { (prompt, reply) ->
                                                        assertTrue(prompt.platformType == null && reply.platformType != null)
                                                        assertEquals(prompt.id, reply.linkedMessageId)
                                                    }
                                                    rows.value = messages
                                                    nav.openBatchConversation(destination, key)
                                                }
                                            },
                                            tools = { error("Completed should open the conversation") }
                                        )
                                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                                            Column(Modifier.width(256.dp)) {
                                                BatchJobActions(run, true, false, {}, {}, {})
                                            }
                                        }
                                    }
                                }
                            }
                            composable(
                                Route.CHAT_ROOM,
                                arguments = listOf(
                                    navArgument("chatRoomId") { type = NavType.IntType },
                                    navArgument("targetMessageId") { type = NavType.IntType }
                                )
                            ) { entry ->
                                check(entry.arguments?.getInt("chatRoomId") == rows.value.first().chatId)
                                check(entry.arguments?.getInt("targetMessageId") == rows.value.first().id)
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    BatchChatToolsMenuItem(dismiss = {}) { current, done ->
                                        check(current == entry)
                                        done()
                                    }
                                    rows.value.chunked(2).forEach { (prompt, reply) ->
                                        UserChatBubble(text = prompt.content)
                                        OpponentChatBubble(canRetry = false, isLoading = false, text = reply.content)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            themes.forEachIndexed { index, profile ->
                compose.runOnIdle { theme.value = profile }
                compose.onNodeWithTag("batch_run_progress").performScrollTo().assertIsDisplayed()
                if (index == 0) {
                    compose.onNodeWithTag("batch_details").performScrollTo().assertIsDisplayed().assertTextContains("Details")
                    compose.onNodeWithTag("batch_tools").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Delete").performScrollTo().assertIsDisplayed()
                }
                compose.onNodeWithTag("batch_open_run").performScrollTo().assertTextContains("Completed").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText(expected.last(), substring = true).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("batch_explorer").assertDoesNotExist()
                compose.onNodeWithTag("chat_batch_tools").performScrollTo().assertIsDisplayed()
                expected.chunked(2).forEachIndexed { turn, (prompt, reply) ->
                    compose.onAllNodesWithTag("user_prompt_face", useUnmergedTree = true)[turn].performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText(prompt).performScrollTo().assertIsDisplayed()
                    compose.onAllNodesWithTag("assistant_response_icon", useUnmergedTree = true)[turn].performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText(reply, substring = true).performScrollTo().assertIsDisplayed()
                }
                compose.onNodeWithTag("assistant_response_progress", useUnmergedTree = true).assertDoesNotExist()
                val tools = index % 2 == 0
                if (tools) {
                    compose.onNodeWithTag("chat_batch_tools").performScrollTo().performClick()
                } else {
                    compose.runOnIdle { assertTrue(nav.navigateUp()) }
                }
                compose.onNodeWithTag("batch_open_run").performScrollTo().assertIsDisplayed()
                compose.runOnIdle {
                    val state = checkNotNull(nav.currentBackStackEntry).savedStateHandle
                    assertEquals(if (tools) key else null, state.remove<String>(BATCH_TOOLS_TARGET))
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun matchingOffersUseOneEstimateAndNeverSubstituteAnotherModel() {
        val standard = BatchModeModel("studio/text", "Studio", "4", "8")
        val discounted = BatchModeModel("studio/text:batch", "Studio", "2", "4")
        val other = discounted.copy(id = "other/text:batch")
        val both = matchingBatchOffers(standard.id, listOf(standard), listOf(other, discounted))
        assertEquals(standard, both.standard)
        assertEquals(discounted, both.discounted)
        assertEquals(null, matchingBatchOffers(standard.id, listOf(standard), listOf(other)).discounted)
        assertEquals(null, matchingBatchOffers("studio/text:free", listOf(standard), listOf(discounted)).discounted)
        val rows = appendBatchRows("One\n", "Two")
        assertEquals("One\nTwo", rows)
        val tokens = mutableIntStateOf(512)
        compose.setContent {
            MaterialTheme {
                BatchCostBar(rows, standard, tokens.intValue, both, false) { tokens.intValue = it }
            }
        }
        compose.onNodeWithTag("batch_compare_prices").performClick()
        compose.onNodeWithTag("batch_expected_tokens").performScrollTo().performTextReplacement("0")
        compose.onNodeWithTag("batch_use_tokens").assertIsNotEnabled()
        compose.onNodeWithTag("batch_expected_tokens").performTextReplacement("1024")
        compose.onNodeWithText("Discounted costs about", substring = true).performScrollTo().assertIsDisplayed()
        // As in the planner, the keyboard can move this sheet during pointer dispatch on API 36.
        compose.onNodeWithTag("batch_use_tokens").performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.onNodeWithTag("batch_use_tokens").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1024, tokens.intValue) }
        compose.onNodeWithText("1024 output tokens each", substring = true).assertIsDisplayed()
    }

    @Test
    fun planningReviewsOneSeparateRequestWithoutEditingTheOriginalRows() {
        var staged: String? = null
        val model = BatchModeModel("studio/text", "Studio", "4", "8")
        compose.setContent {
            MaterialTheme {
                BatchAssist(
                    text = "Sensitive draft\nDo not send this list",
                    level = 2,
                    setLevel = {},
                    models = listOf(model),
                    selected = model,
                    change = { error("The planner replaced an existing draft") },
                    choose = {},
                    ultraEnabled = true,
                    plan = {
                        check(staged == null) { "Duplicate planning request" }
                        staged = it
                    }
                )
            }
        }
        compose.onNodeWithTag("batch_ai").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("batch_goal").performScrollTo().performTextReplacement("Review scene lighting")
        compose.onNodeWithTag("batch_goal").assertTextContains("Review scene lighting")
        // The IME and the new forecast both move the sheet after the goal changes.
        // Only repeat the scroll. The billable planning action must run exactly once.
        val prepare = compose.onNodeWithTag("batch_prepare_plan")
        compose.waitUntil(timeoutMillis = 5_000) { prepare.performScrollTo().isDisplayed() }
        prepare.assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
        compose.onNodeWithTag("batch_prepare_plan").assertDoesNotExist()
        compose.runOnIdle {
            val request = requireNotNull(staged)
            assertTrue(request.contains("Review scene lighting"))
            assertFalse(request.contains("Sensitive draft"))
            assertEquals(1, request.lines().size)
        }
    }

    @Test
    fun longAnswersProduceReadableMultiplePdfPages() {
        lateinit var cache: File
        compose.setContent { cache = LocalContext.current.cacheDir }
        compose.waitForIdle()
        val file = File.createTempFile("batch-export", ".pdf", cache)
        try {
            val rows = listOf(BatchOutput("row-1", "Açores • Observation\n".repeat(250), false))
            file.outputStream().use { writeBatchOutputs("{}", rows, BatchOutputFormat.PDF, it) }
            val pdf = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
            try {
                assertTrue(pdf.pageCount > 1)
                pdf.openPage(pdf.pageCount - 1).close()
            } finally {
                pdf.close()
            }
        } finally {
            file.delete()
        }
    }
}
