package dev.chungjungsoo.gptmobile.data.research.feature

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResearchFindingPageTest {
    @Test
    fun searchOnlyReturnsPublicCurrentEligibleFindings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ResearchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.research()
            dao.category(ResearchCategory("c", "Methods"))
            dao.topic(ResearchTopic("t", "c", "Comparison"))
            listOf("kept", "private", "retracted", "excluded", "deleted", "withdrawn", "outdated").forEachIndexed { i, key ->
                val url = "https://example.org/$key"
                dao.work(ResearchWork(key, "Study $key", url, retracted = key == "retracted"))
                val version = ResearchWorkVersion(
                    key,
                    key,
                    "v1",
                    sourceUrl = url,
                    retrievedAt = 1,
                    coverage = ArticleCoverage.FULL_TEXT_CAPTURED,
                    authority = if (key == "private") "private" else "public",
                    publicSource = key != "private"
                )
                dao.version(version)
                val latest = if (key == "outdated") {
                    dao.version(version.copy(versionId = "newer", contentHash = "v2"))
                    "newer"
                } else {
                    key
                }
                dao.membership(ArchiveMembership(key, i.toLong(), 1, latest, "t"))
                val state = if (key == "withdrawn") "WITHDRAWN" else "GROUNDED"
                dao.outcome(ResearchOutcome(key, key, key, "frames", "95% success", "Small sample", "[]", state, 1))
            }
            dao.excludeRecall(ResearchRecallExclusion("excluded", 1))
            dao.tombstone(ResearchDeletionTombstone("archive:deleted", 1))
            for (term in listOf("", "95%", "SAMPLE", "Study kept", "frames")) {
                assertEquals(listOf("kept"), dao.matchingFindings(term, 0).first().map { it.outcomeId })
            }
            assertEquals(0, dao.matchingFindings("", 1).first().size)
            assertEquals(0, dao.matchingFindings("_", 0).first().size)
        } finally {
            db.close()
        }
    }
}
