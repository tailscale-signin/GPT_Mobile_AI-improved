package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchHistory
import dev.chungjungsoo.gptmobile.data.openrouter.BatchMeta
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRunExport
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeRequests
import dev.chungjungsoo.gptmobile.data.openrouter.forBatch
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import dev.chungjungsoo.gptmobile.presentation.common.Route
import dev.chungjungsoo.gptmobile.presentation.theme.rememberThemeColorScheme
import dev.chungjungsoo.gptmobile.presentation.ui.chat.OpponentChatBubble
import dev.chungjungsoo.gptmobile.presentation.ui.chat.UserChatBubble
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BatchExplorerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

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
                        retry = { drafts.add(it) },
                        close = {}
                    )
                }
            }
        }
        for (i in 0..5) {
            compose.runOnIdle { level.intValue = i }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("batch_retry_failed")).fetchSemanticsNodes().isNotEmpty()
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
        compose.setContent {
            MaterialTheme {
                BatchReviewAction(
                    count = 2,
                    needsRefresh = stage.intValue < 2,
                    busy = stage.intValue == 1,
                    canReview = stage.intValue == 3,
                    refresh = { refreshes++ },
                    review = { reviews++ }
                )
            }
        }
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
        compose.runOnIdle {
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
        val text = "Check UV seams\nCheck UV seams"
        var edits = 0
        compose.setContent {
            val profile = theme.value
            val colors = rememberThemeColorScheme(DynamicTheme.OFF, profile.mode == ThemeMode.DARK, profile.palette.primary, profile.palette)
            MaterialTheme(colorScheme = colors) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BatchWorkspaceTabs(tab.value, 1) { tab.value = it }
                    BatchRunHeader(profile.name, "2 prompts · 1 job")
                    BatchExecutionSelector(route.value, true) { route.value = it }
                    BatchAssist(text, level.intValue, { level.intValue = it }, emptyList(), null, { edits++ }, { edits++ }, true)
                    BatchPromptLine(1, "Check UV seams", checkBatch(text, level.intValue).issueAt(2), true) { edits++ }
                }
            }
        }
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
            compose.onNodeWithTag("batch_results").performClick().assertIsSelected()
            compose.onNodeWithTag("batch_create").performClick().assertIsSelected()
        }
        compose.runOnIdle { assertEquals(0, edits) }
    }

    @Test
    fun completedJobOpensStandardTurnsAndReturnsToJobsInEveryPalette() {
        val themes = NexusPalettes.profiles
        assertTrue(themes.size >= 19)
        val theme = mutableStateOf(themes.first())
        val job = BatchMeta("job", "completed", model = "studio/text", totalRequests = 1, completedRequests = 1)
        val run = BatchRun("run", listOf(job), emptyMap())
        val pending = BatchRun("pending", listOf(job.copy(status = "in_progress", totalRequests = 3, completedRequests = 2, privateBatch = true)), emptyMap())
        val export = BatchRunExport(
            """{"results":[{"custom_id":"row-1","response":{"output_text":"Inspect the edges with a checker texture."}}]}""",
            BatchHistory(mapOf("row-1" to "Check the UV seams")),
            emptyMap(),
            false
        )
        val turn = checkNotNull(export.chatTurns(1)).single()
        lateinit var nav: NavHostController
        compose.setContent {
            val p = theme.value
            val colors = rememberThemeColorScheme(DynamicTheme.OFF, p.mode == ThemeMode.DARK, p.palette.primary, p.palette)
            nav = rememberNavController()
            MaterialTheme(colorScheme = colors) {
                CompositionLocalProvider(LocalBatchController provides nav) {
                    NavHost(nav, startDestination = Route.BATCH_MODE) {
                        composable(Route.BATCH_MODE) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                BatchPanel { BatchJobSummary(pending, true, { error("Still running") }, {}) }
                                BatchPanel {
                                    BatchJobSummary(
                                        run,
                                        true,
                                        openChat = { nav.openBatchConversation(BatchChatDestination(7, 12), "run-key") },
                                        tools = { error("Completed should open the conversation") }
                                    )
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
                            check(entry.arguments?.getInt("chatRoomId") == 7)
                            check(entry.arguments?.getInt("targetMessageId") == 12)
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                BatchChatToolsMenuItem {}
                                UserChatBubble(text = turn.prompt)
                                OpponentChatBubble(canRetry = false, isLoading = false, text = turn.answer)
                            }
                        }
                    }
                }
            }
        }
        themes.forEach { profile ->
            compose.runOnIdle { theme.value = profile }
            compose.onNodeWithTag("batch_run_progress").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("batch_open_run").performScrollTo().assertTextContains("Completed").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(turn.answer, substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("batch_explorer").assertDoesNotExist()
            compose.onNodeWithTag("chat_batch_tools").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("user_prompt_face", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(turn.prompt).assertIsDisplayed()
            compose.onNodeWithTag("assistant_response_icon", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(turn.answer, substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("assistant_response_progress", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { assertTrue(nav.navigateUp()) }
            compose.onNodeWithTag("batch_open_run").performScrollTo().assertIsDisplayed()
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
        compose.onNodeWithTag("batch_use_tokens").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1024, tokens.intValue) }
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
                    plan = { staged = it }
                )
            }
        }
        compose.onNodeWithTag("batch_ai").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("batch_goal").performScrollTo().performTextReplacement("Review scene lighting")
        compose.onNodeWithTag("batch_prepare_plan").performScrollTo().performClick()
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
