package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays two installed-to-observed deltas. The PR advertised 8,150 and 8,261
 * files against a different base. Neither inventory can supply these paths.
 *
 * Offline run with JDK 21, Android SDK 37 and cached Gradle dependencies
 * ./gradlew --offline :app:testDebugUnitTest --tests '*GitHubPinnedRevisionReplayTest'
 *
 * The test needs no Git history or credentials. To regenerate either fixture
 * with both revisions already present locally, set BASE and HEAD to the
 * commits below and run these commands from the checkout.
 *
 *     GIT_NO_LAZY_FETCH=1 git rev-parse "$BASE^{tree}" "$HEAD^{tree}"
 *     GIT_NO_LAZY_FETCH=1 git diff-tree --no-commit-id --no-renames --raw --full-index -r -t "$BASE" "$HEAD" | tr '\t' ' '
 *
 * Directory bodies are projections of changed children only. One identical
 * subtree is retained to ensure it never triggers an extra request.
 */
class GitHubPinnedRevisionReplayTest {
    private data class Change(val modes: List<String>, val ids: List<String>, val status: String, val path: String)

    private fun directoryBodies(changes: List<Change>, side: Int, root: String): Map<String, JsonObject> {
        val trees = mutableMapOf("" to root)
        for (row in changes) if (row.modes[side] == "040000") trees[row.path] = row.ids[side]
        val byParent = changes.filter { it.modes[side] != "000000" }.groupBy { it.path.substringBeforeLast('/', "") }
        return trees.entries.associate { (path, sha) ->
            val entries = byParent[path].orEmpty().map { row ->
                buildJsonObject {
                    put("path", row.path.substringAfterLast('/'))
                    put("mode", row.modes[side])
                    put("sha", row.ids[side])
                    put("type", if (row.modes[side] == "040000") "tree" else "blob")
                }
            }.toMutableList()
            if (path.isEmpty()) {
                entries += buildJsonObject {
                    put("path", "gradle")
                    put("mode", "040000")
                    put("sha", "05dfb061e527151b09d5ab851397ad629a3263c5")
                    put("type", "tree")
                }
            }
            sha to buildJsonObject {
                put("sha", sha)
                put("tree", JsonArray(entries))
                put("truncated", false)
            }
        }
    }

    @Test fun oversizedRecursiveTreeRecoversAllPathsOnlyAfterTheLastDirectory() = runTest {
        replay(
            "73e24d7aa4f9358f2b6db43f1078c391c955ed39",
            "4263626f7770f9d18bad8aa26762f1bd4316f3aa",
            "23684bf1bdf386dccd7911542b72b6ff9c6d4fc1",
            "a372972d300f8ffb87324a27656ed16017d99817",
            raw.trimIndent(),
            directories = 37,
            expectedPaths = 25
        )
    }

    @Test fun baseOnlyChangesPinsTheSelectedHeadBeforeContinuingAnOversizedTree() = runTest {
        replay(
            "73e24d7aa4f9358f2b6db43f1078c391c955ed39",
            "4263626f7770f9d18bad8aa26762f1bd4316f3aa",
            "23684bf1bdf386dccd7911542b72b6ff9c6d4fc1",
            "a372972d300f8ffb87324a27656ed16017d99817",
            raw.trimIndent(),
            directories = 37,
            expectedPaths = 25,
            baseOnly = true
        )
    }

    @Test fun deploymentDeltaRequiresTwentyFourWalksAndThreeDistinctFilePages() = runTest {
        replay(
            "178ca14f157c9c46b884f04d407c3c067946cfed",
            "65a318b36db59ef20d28c92384c022129373dd45",
            "d4b754cf690070bc29a929bccc941c30bb068091",
            "55b297199e33b8079826a65c585580daedd36fe0",
            requireNotNull(GitHubPinnedRevisionReplayTest::class.java.getResourceAsStream("/github/pinned-218.txt")).bufferedReader().use { it.readText() },
            directories = 93,
            expectedPaths = 218
        )
    }

    private suspend fun replay(
        base: String,
        head: String,
        baseTree: String,
        headTree: String,
        fixture: String,
        directories: Int,
        expectedPaths: Int,
        baseOnly: Boolean = false
    ) {
        val changes = fixture.trimEnd().lines().map { line ->
            val fields = line.removePrefix(":").split(' ', limit = 6)
            Change(fields.take(2), fields.subList(2, 4), fields[4], fields[5])
        }
        val expected = changes.filter { "040000" !in it.modes }.associateBy { it.path }
        assertEquals(expectedPaths, expected.size)
        val trees = directoryBodies(changes, 0, baseTree) + directoryBodies(changes, 1, headTree)
        val commits = mapOf(base to baseTree, head to headTree)
        var oversized = 0
        val readTrees = mutableSetOf<String>()
        val session = GitHubRepositorySession(
            "fixture",
            "test",
            "conversation",
            "task",
            GitHubRepositoryStateStore(),
            request = { path ->
                val sha = path.substringAfterLast('/')
                when {
                    path == "/repos/owner/repo/git/commits/$sha" -> buildJsonObject {
                        put("sha", sha)
                        put("tree", buildJsonObject { put("sha", commits.getValue(sha)) })
                    }
                    path == "/repos/owner/repo/git/trees/$baseTree?recursive=1" -> {
                        oversized++
                        throw GitHubResponseTooLarge()
                    }
                    path == "/repos/owner/repo/git/trees/$sha" -> {
                        assertTrue("Repeated directory $sha", readTrees.add(sha))
                        trees.getValue(sha)
                    }
                    else -> error("Unexpected read $path")
                }
            },
            commit = { _, _ -> error("Read-only replay") },
            initialRepositoryContext = if (baseOnly) GitHubConversationContext("test", "owner", "repo", "work", head, "profile") else null,
            adaptiveReview = true
        )
        val pair = GitHubAdaptiveReview.PairScope("owner/repo", "binding", "test", base, head)
        val boundary = GitHubPaginationBoundary()
        val receipts = linkedMapOf<String, JsonObject>()
        var input = buildJsonObject {
            put("action", "changes")
            put("base_sha", base)
            if (!baseOnly) {
                put("commit_sha", head)
                put("include_patches", false)
            }
        }
        val paths = mutableSetOf<String>()
        val walks = (directories + 3) / 4
        val pages = (expectedPaths + GitHubComparisonPage.DEFAULT_SIZE - 1) / GitHubComparisonPage.DEFAULT_SIZE
        for (wave in 1..(walks + pages - 1)) {
            val native = JsonObject(input + mapOf("action" to JsonPrimitive("changed_since"), "base" to JsonPrimitive(base)))
            val dispatch = boundary.preparePage("github_context", native)
            assertNull(dispatch.completedPage)
            val data = session.execute("changed_since", "owner", "repo", native).jsonObject
            val assessment = boundary.assessPage("github_context", native, data, dispatch.observation)
            assertNull(assessment.errorCode)
            if (assessment.data == data) boundary.observe("github_context", native, data)
            receipts["walk-$wave"] = buildJsonObject {
                put("trusted", true)
                put("dispatched", true)
                put("success", true)
                put("binding", "binding")
                put("repository", pair.repository)
                put("tool", "github_context__test")
                put("arguments", input)
                put("result", assessment.data)
                put("execution", GitHubComparisonPage.withGeneration(null, assessment.generation) ?: JsonObject(emptyMap()))
            }
            val coverage = requireNotNull(GitHubComparisonCoverage.observe(receipts) { true })
            val page = wave - walks + 1
            val files = data.getValue("files").jsonArray
            if (page < 1) {
                assertTrue(files.isEmpty())
                assertFalse("files_total" in data)
                assertFalse("has_more" in data)
            } else {
                assertEquals(JsonPrimitive(page), data["page"])
                assertEquals(JsonPrimitive(expectedPaths), data["files_total"])
                assertEquals(JsonPrimitive(directories), data.getValue("tree_walk").jsonObject["directories_compared"])
                assertEquals(minOf(GitHubComparisonPage.DEFAULT_SIZE, expectedPaths - paths.size), files.size)
            }
            for (file in files) {
                val row = file.jsonObject
                val path = (row.getValue("filename") as JsonPrimitive).content
                assertTrue(paths.add(path))
                val expectedFile = expected.getValue(path)
                assertEquals(if (expectedFile.status == "A") JsonNull else JsonPrimitive(expectedFile.ids.first()), row["previous_sha"])
                assertEquals(JsonPrimitive(expectedFile.ids.last()), row["sha"])
                assertEquals(JsonPrimitive(if (expectedFile.status == "A") "added" else "modified"), row["status"])
            }
            val next = GitHubAdaptiveReview.advance(pair, receipts.values)
            assertEquals(page == pages, coverage.complete)
            if (page < 1) {
                input = requireNotNull(next) { "Lost continuation after walk $wave" }.arguments
                assertEquals(JsonPrimitive(true), input["verify_live"])
                assertEquals(JsonPrimitive(head), input["commit_sha"])
                assertEquals(JsonPrimitive(base), input["base_sha"])
            } else {
                assertNull(next)
                if (page < pages) {
                    val continuation = data.getValue("continuation").jsonObject
                    assertEquals(JsonPrimitive(base), continuation["base"])
                    assertEquals(JsonPrimitive(head), continuation["commit_sha"])
                    assertEquals(JsonPrimitive(false), continuation["include_patches"])
                    assertEquals(JsonPrimitive(page + 1), continuation["page"])
                    input = JsonObject(input + continuation.filterKeys { it in setOf("page", "per_page") })
                } else {
                    assertFalse("continuation" in data)
                }
            }
        }
        assertEquals(expected.keys, paths)
        assertEquals(1, oversized)
        assertEquals(trees.keys, readTrees)
    }

    private val raw = """
        :040000 040000 8408d7b48f3a934846c95a964a9731ca36a14046 a08ade713834c5bbba5823456f619afde3f5abe8 M app
        :040000 040000 ec53bf92b2a9fd15cba27873124b29d5b3644b95 d7c70cb8e90fe3d5caed15c70b08aad72ac92dd4 M app/src
        :040000 040000 90a8d6c855a6218458e574477be54e277406fed3 124078d05850b54cd4dc1318fbf8b246047894f1 M app/src/main
        :040000 040000 5195b6e45ce91f25ff47cd718e81e25aefea0066 c6f56430319a17b835c9ae5b5e0eb68e6616751d M app/src/main/assets
        :040000 040000 ecd8f94f23dbf66635212bd8c7bf95e156a49628 4947a1662a267657f065f24c9ffef983334d7fba M app/src/main/assets/diagnostics
        :100644 100644 78b6a7c18bd09ce9ce7ba888194827ce918dffae 75cfad1f3c432fb255e2d37f4520766bb99c3740 M app/src/main/assets/diagnostics/app-code-inventory.json
        :040000 040000 2906d0cd6c7911230cb1b718ab14b1cf726e9baa c5a28a850d5cab78178f9c6681f733761343e4a2 M app/src/main/kotlin
        :040000 040000 70e03f9dfdfaa39fcae041e5cb696c934c635346 27d6d5c00b1e5ce93fbe7849ec9a5f6d46b1943d M app/src/main/kotlin/dev
        :040000 040000 1aabf2b9e2d2623635e7911c67570baa82f91b57 0bd2f10f2be80dfb99ddd0a8487d2fe5b398152a M app/src/main/kotlin/dev/chungjungsoo
        :040000 040000 98938c693db132d238a6d13d17b85eecd34bdf52 737080d66d287a39f82fbb8a1ed9c5c42746b56c M app/src/main/kotlin/dev/chungjungsoo/gptmobile
        :040000 040000 06caaafe4f18410fe355a3c15e95b6e3faad0506 95d22cf035addf1b6a00e586cbdeda46b1e94ef8 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data
        :040000 040000 30f7a1afbcb0be8190814ca2a01c602d0eb542de ab231dc80f840be2716e6ae0fac6f9efefcd96ef M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent
        :100644 100644 e27e51fd47cd3240323788c836c9ce5d3e6313b4 72bab2497414a718cfa7db5b924a1ddf55f56c00 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceExecutionPolicy.kt
        :100644 100644 1e0c3558653aa6d74af040b4124f50ce3967e214 a33d5de5d5236ab94072e6e3108b2cc9b9736428 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceRunControl.kt
        :040000 040000 9d2a7d14cba35b0cecd4bd5f8eda8160380d28c3 a12e3e356bdafd1f6e65da3c2d83d2b20ccbeab0 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool
        :000000 100644 0000000000000000000000000000000000000000 fb8de0ffb7410f933b9d71502ce1b0a2df4f5fda A app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProDiscoveryStopPolicy.kt
        :040000 040000 3e98d53ffcc520f2f4ac0a5b073bf0c349192b07 0e1781267e67998b793bf622600b725d4435b9e0 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/audit
        :100644 100644 8f67e78e9fd2dbd3dd81b90bf543027c1e1637d1 ab476ca41137eacec2c0aee34eb1018b12ffc398 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/audit/AppAuditSourceInventory.kt
        :040000 040000 539201f828b49b6974a67956a227b3c67e143952 99ebd0a57d6b0337ac946370c5de20437ac56e92 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark
        :100644 100644 66fa516e914dfdef0ae4ed2aecafd606efa11bb6 2ebb54ddc339466a5867616822fc77e96eef6872 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkFinalRepair.kt
        :040000 040000 4fbc47d463dc34ebfe587332b542df076a743f42 becb6c31f96063edb0e112617df6d22f9c8d2d3c M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository
        :100644 100644 0ad98fa7ef44322f373d1bbbb1293d88adbbc236 957dea453e99b65011bf782e5fbecc320eaf8da6 M app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearch.kt
        :040000 040000 bcc68528ceec7972e03a0b6e2fd358da7ef4f99a cda4c61e0e66e85687ec433c2302bfe18c3ada84 M app/src/test
        :040000 040000 e7404f11f6b7478a0331482aceabea856361e467 4b32d35eaa76aa0d3a9a6195efe0ba644505db9e M app/src/test/kotlin
        :040000 040000 c723f46bbb5a8d6254bfa681eeb521ee14a30904 1fb2d22cff7a09427ffd7b93ac37a0764c4f81be M app/src/test/kotlin/dev
        :040000 040000 5cb0b2a9325723ab7ff4492f575ebb855abbb19d 89635a20c93c984e39c69d14771d0b1f9723827c M app/src/test/kotlin/dev/chungjungsoo
        :040000 040000 e2becdc13742ffc6b879b9d8a22623b9bbc5c364 baf34903347c688797ade16e96071ad14e304e9b M app/src/test/kotlin/dev/chungjungsoo/gptmobile
        :040000 040000 33f4da25158200a1065aaae7f541a897b657e70e 461ae44c4c8dcc255218d00956f5dc01df2897d0 M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data
        :040000 040000 4dd184edaa2daaf668c4eceb92225326946d4fd3 c9a203bb876d30542765bc47603109894dda9c0d M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent
        :100644 100644 14e24e9e72632a15e54a6bf6d7d2cbff6991680c eeb0ac39b89c52798b4e545f50c2960bf0366e15 M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceExecutionPolicyTest.kt
        :100644 100644 93555ba8c30a142a150eeab3d30c6ac6bb646c54 d9c7c5ec111b40dcf70cd4477e3234cb078af8bd M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceRunControlTest.kt
        :040000 040000 4b877460450e3df66a9591efb1dd18dd675ba856 a619aef5fd3d5194f358d1c0047a2012dfac1175 M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool
        :000000 100644 0000000000000000000000000000000000000000 3bd4553da65dc45ef1a07d2fbe68933069eda65c A app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProDiscoveryStopPolicyTest.kt
        :040000 040000 be775777b034a8a7b56a68d465539d91b2519581 72beeed8081712307c93211d237bebdd7433be5e M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark
        :100644 100644 4bdd4eac9b0055a346737ee130600240638030be 34fbce658905c3caf5ed3342119f0ab80355392c M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkFixtureRunnerV3Test.kt
        :040000 040000 c00a64eedffd11ff484bcaad6f7b8bba64bc8e8e 0c3d8f5b37e9b6d0bdc4801d05dc3fa2a729e9d4 M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository
        :100644 100644 edb4d25ad13a5e2834a213caec581d84752c05a1 b57730f7f0f524bc958872d042c4ef55c3fde0fa M app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearchTest.kt
        :040000 040000 b08d53b2f7b73647de51b8c8c8091f7db4e5749d 81fc498383cf8f7cae61c9569542677b0d79e323 M app/src/test/resources
        :100644 100644 47a508eb40b73cc5e2d6ac5a365ecc7f9d5a4ae0 0766f86e72fd06ea9d681f7255551d19987532d2 M app/src/test/resources/gateway-v18-capabilities-full.json
        :040000 040000 1934d85db2ca2ff0efb7102424271655d8d8bb79 14290915078592f1aae8d8c31823527f8a3b72c5 M docs
        :040000 040000 a4e94878154670d13e0dc3510020f7d466443915 5e2e307e1a44dfe652a13015019f30131b7152ab M docs/architecture
        :100644 100644 fcd3a3f6badeaf023e889e0400a251e2d1206ca6 a1b30194eb434c4132223cbb0456c4dc793c486a M docs/architecture/feature-map.json
        :100644 100644 f11ddbc0264e1b2e22bc48b205913197c8ad7f5a 19761cdf252b49aa304901c50e2ae827b7985135 M docs/architecture/repository-index.json
        :040000 040000 cec38797102f4168ee96f7dbcc70a5cfaf4ee671 60f81087c78d07b3d7dd20cfc74fe2446d183ba1 M docs/repairs
        :100644 100644 1f77ec39d5b824cd382b51f0fd21f9942e464328 7034d870d7879db8071d0cb0d38ab30528d15359 M docs/repairs/adaptive-intelligence-effort-2026-12-09.md
        :100644 100644 07b900cde91230a8ca4642ac33326e53d7e38d19 69cec47a2e9b514c53afee3a431ca8f732a5f95e M docs/repairs/benchmark-intelligence-60-2026-12-10.json
        :100644 100644 6c85a0a84e380d042a6eb2df09fcf17dab8f5e47 39657878c0843913a0aa5d214bbbec65807ba1a8 M docs/repairs/benchmark-intelligence-80-2026-12-09.md
        :040000 040000 ad21e8bab7c3ce95ceb51522353ba0de9ccc84bc 204d19018c7eefde718b6fa671d9be26a1b74f1b M gateway
        :040000 040000 e1e9c8ac37b4aaab49dd6aeb11fc031ac51033f2 09a31c68347e4584daa667501a7698a856a367ab M gateway/contracts
        :040000 040000 7159e504a5c37ab7e1fa1a31cd537c81c0cc997f 3d85d4d307f5597f122922b0069d2ad960467dcd M gateway/contracts/v18
        :100644 100644 47a508eb40b73cc5e2d6ac5a365ecc7f9d5a4ae0 0766f86e72fd06ea9d681f7255551d19987532d2 M gateway/contracts/v18/gateway-v18-capabilities-full.json
        :100644 100644 d3592a2b4ed16f18d6e2176325a824749c1b8f9b 318b5633f9f472296d6cadbf35f95bddf3473f85 M gateway/manifest-v14.json
        :040000 040000 804a3f304e67448af2e4ef203240eaa528f3dd55 aa94b723f8c03419672d3ec4f8e4b57716fba4ec M gateway/tests
        :100644 100644 cfd5e6bb20be4a6f84389870e234f6d53409fd3e 8d7b86d0314c14b2484f671352ecaec1306f3e54 M gateway/tests/test_gateway_signed_mcp_manifest.py
        :040000 040000 8ecbe1da02b4f5d142843de8487e04dc731efa2c abd3938d45dad163e0eebf48b4ac666813b420a3 M gateway/v14
        :100644 100644 859a1fb2b7eb3b23dae9cc414a60f40ee6c33d53 67f49a3699d05f9ecbc9cb25b3f640ab3a069eab M gateway/v14/package.py
        :100644 100644 749bf1cb76bc1eec0ff4a689d2ec57c67f0f4eeb 656c0737b11351257e0a261f6f2f0176573642e1 M release-scope.json
        :040000 040000 3d68c3fec53baa97bc32bddc5ccc4b39bb46168d d50584978ceab120fd01bf88efe2ddd1ea1461a4 M scripts
        :100644 100644 5db1b97baad5636517e2687541ac604e6273f874 47a5156c5fb52024caecc0bb5fb81da3545674f8 M scripts/qualify_benchmark_exports.py
        :040000 040000 0d37d8bf065a7fde1085d6394c7536772b0caca6 147fdecbee4eb86e090a4794b4ab8b7928347e56 M scripts/tests
        :100644 100644 ef7b906a79763a0ee76e0bc8a38312e9c7f06444 28d33be11f230c0b99b356c15e6ad4e88b250294 M scripts/tests/test_benchmark_export_qualification.py
    """
}
