package dev.chungjungsoo.gptmobile.data.photos

import android.app.Application
import android.graphics.Bitmap
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.privacy.ConversationDeletion
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedPhotosTest {
    @get:Rule val files = TemporaryFolder()

    private val hour = 60 * 60 * 1000L
    private val jobs = SupervisorJob()
    private var now = 1_800_000_000_000L
    private var online = true
    private val downloads = mutableListOf<String>()
    private val messages = mutableMapOf<Int, MessageV2>()
    private val pixels by lazy {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
            it.toByteArray()
        }
    }
    private val photos by lazy { store() }

    private fun store(download: (suspend (PhotoHit) -> ByteArray?)? = null) = SavedPhotos(
        files.root,
        CoroutineScope(jobs + Dispatchers.IO),
        favorites = { messages.values.filter { it.isFavorite }.map { it.id } },
        reply = { messages[it] },
        download = { hit, _ ->
            downloads += hit.thumbnail
            if (download != null) download(hit) else pixels.takeIf { online }
        },
        clock = { now }
    )

    /** The memory cache is shared by the process, so every test uses its own photo names. */
    private fun photo(name: String) = PhotoHit(
        title = name,
        thumbnail = "https://imgs.search.brave.com/$name",
        page = "https://example.org/$name",
        creator = "example.org",
        license = "",
        licenseUrl = "",
        provider = "Brave Images",
        previewId = name.padEnd(43, '_')
    )

    private fun timeline(vararg hits: PhotoHit) = listOf(
        AssistantTimelineItem(type = AssistantTimelineItemType.TOOL, photoGroups = listOf(PhotoGroup("Paris", hits.toList())))
    )

    private fun reply(id: Int, chat: Int, favorite: Boolean, vararg hits: PhotoHit) =
        MessageV2(id = id, chatId = chat, content = "Paris", platformType = "main", timeline = timeline(*hits), isFavorite = favorite)
            .also { messages[id] = it }

    private suspend fun remember(chat: Int, hit: PhotoHit) {
        photos.remember(chat, hit.previewId, pixels)
        settle()
    }

    private suspend fun settle() = jobs.children.toList().joinAll()

    private fun stored() = files.root.walkTopDown().filter { it.isFile }.map { it.relativeTo(files.root).path }.toSet()

    @After fun stop() {
        jobs.cancel()
        SavedPhotos.shared = null
    }

    @Test(timeout = 10_000)
    fun openingTheHeroViewerAndFavouriteTogetherSharesOneTransfer() = runBlocking {
        val hit = photo("shared-preview")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = store {
            started.complete(Unit)
            finish.await()
            pixels
        }
        reply(9, 4, true, hit)
        val hero = async(Dispatchers.IO) { slow.load(hit, 4) }
        started.await()
        val viewer = async(Dispatchers.IO) { slow.load(hit, 4) }
        val favorite = async(Dispatchers.IO) { slow.sync(9) }
        finish.complete(Unit)
        assertArrayEquals(pixels, hero.await())
        assertArrayEquals(pixels, viewer.await())
        favorite.await()
        assertEquals(listOf(hit.thumbnail), downloads)
        assertEquals(setOf("answer-photos-v1/4/kept/9/${hit.previewId}"), stored())
    }

    @Test(timeout = 10_000)
    fun aCancelledReadDoesNotStrandTheNextViewer() = runBlocking {
        val hit = photo("cancelled-preview")
        val started = CompletableDeferred<Unit>()
        val slow = store {
            if (started.complete(Unit)) kotlinx.coroutines.awaitCancellation()
            pixels
        }
        val hero = async(Dispatchers.IO) { slow.load(hit, 4) }
        started.await()
        val viewer = async(Dispatchers.IO) { slow.load(hit, 4) }
        hero.cancelAndJoin()
        assertArrayEquals(pixels, viewer.await())
        assertEquals(2, downloads.size)
    }

    @Test
    fun damagedLocalFilesFallBackToOtherCopiesBeforeDownloading() = runBlocking {
        val hit = photo("other-copy")
        remember(4, hit)
        val file = files.root.resolve(stored().single())
        val kept = files.root.resolve("answer-photos-v1/4/kept/9/${hit.previewId}")
        file.copyTo(kept)
        file.writeText("incomplete")
        file.setLastModified(now)
        assertArrayEquals(pixels, photos.load(hit, 4))
        assertTrue(downloads.isEmpty())
        val missing = photo("damaged-copy")
        remember(4, missing)
        val invalid = file.resolveSibling(missing.previewId)
        invalid.writeBytes(ByteArray(MAX_PREVIEW + 1))
        invalid.setLastModified(now)
        assertArrayEquals(pixels, photos.load(missing, 4))
        assertEquals(listOf(missing.thumbnail), downloads)
        assertEquals(MAX_PREVIEW + 1L, invalid.length())
    }

    @Test
    fun aPhotoStaysForADayAndThenComesFromItsAddress() = runBlocking {
        val early = photo("day-early")
        val late = photo("day-late")
        remember(4, early)
        remember(4, late)
        now += 24 * hour - 1
        assertArrayEquals(pixels, photos.load(early, 4))
        assertTrue(downloads.isEmpty())

        now += 1
        assertArrayEquals(pixels, photos.load(late, 4))
        assertEquals(listOf(late.thumbnail), downloads)
        photos.prune()
        // Opening an older message shows the photo without starting another day on the phone.
        assertTrue(stored().isEmpty())
        assertEquals(emptyList<File>(), files.root.resolve("answer-photos-v1").listFiles().orEmpty().toList())
    }

    @Test
    fun aFavouriteKeepsItsPhotosWithoutANetworkUntilTheStarIsRemoved() = runBlocking {
        val first = photo("star-first")
        val earlier = photo("star-earlier-version")
        remember(4, first)
        remember(4, earlier)
        messages[9] = reply(9, 4, true, first).copy(revisions = listOf(AssistantRevision("Before", createdAt = 1, timeline = timeline(earlier))))
        photos.sync(9)
        online = false
        now += 400 * 24 * hour
        photos.reconcile()
        assertEquals(
            setOf("answer-photos-v1/4/kept/9/${first.previewId}", "answer-photos-v1/4/kept/9/${earlier.previewId}"),
            stored()
        )
        assertArrayEquals(pixels, photos.load(first, 4))
        assertTrue(downloads.isEmpty())

        messages[9] = reply(9, 4, false, first)
        photos.sync(9)
        assertTrue(stored().isEmpty())
    }

    @Test
    fun anOlderFavouriteDownloadsItsPhotosAndAFailedDownloadIsTriedAgain() = runBlocking {
        val hit = photo("older-favourite")
        reply(9, 4, true, hit)
        online = false
        photos.sync(9)
        assertTrue(stored().isEmpty())
        online = true
        photos.reconcile()
        assertEquals(setOf("answer-photos-v1/4/kept/9/${hit.previewId}"), stored())
        photos.reconcile()
        assertEquals(2, downloads.size)
    }

    @Test
    fun aStarRemovedDuringASlowDownloadLeavesNothingBehind() = runBlocking {
        val hit = photo("slow-download")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = store {
            started.complete(Unit)
            finish.await()
            pixels
        }
        reply(9, 4, true, hit)
        val saving = async(Dispatchers.IO) { slow.sync(9) }
        started.await()
        reply(9, 4, false, hit)
        finish.complete(Unit)
        saving.await()
        assertTrue(stored().isEmpty())
    }

    @Test
    fun cleanupRemovesCopiesOfEditedMissingAndReusedReplies() = runBlocking {
        val old = photo("edited-old")
        val new = photo("edited-new")
        val gone = photo("deleted-reply")
        reply(9, 4, true, old)
        reply(10, 4, true, gone)
        photos.reconcile()
        assertEquals(2, stored().size)
        messages.clear()
        // A restored backup can give the same number to a reply in another chat.
        reply(9, 7, true, new)
        photos.reconcile()
        assertEquals(setOf("answer-photos-v1/7/kept/9/${new.previewId}"), stored())
    }

    @Test
    fun deletingAChatRemovesOnlyItsPhotos() = runBlocking {
        val hit = photo("deleted-chat")
        val other = photo("other-chat")
        remember(4, hit)
        reply(9, 4, true, hit)
        photos.sync(9)
        remember(44, other)
        assertTrue(SavedPhotos.deleteChat(files.root, 4))
        assertTrue(SavedPhotos.deleteChat(files.root, 5))
        assertEquals(setOf("answer-photos-v1/44/recent/${other.previewId}"), stored())
    }

    @Test
    fun unsafeNamesBlankAddressesAndInvalidImagesAreIgnored() = runBlocking {
        val unsafe = photo("x").copy(previewId = "../../../../databases/chat".padEnd(43, '_'))
        photos.remember(4, unsafe.previewId, pixels)
        settle()
        assertNull(photos.load(unsafe, 4))
        // Gateway photos and messages from earlier versions have no address.
        assertNull(photos.load(photo("no-address").copy(thumbnail = ""), 4))
        assertTrue(downloads.isEmpty())
        assertNull(store { "<html>blocked</html>".encodeToByteArray() }.load(photo("not-an-image"), 4))
        assertTrue(stored().isEmpty())
    }

    @Test
    fun aSearchStoresPhotosOnlyForASavedChat() = runBlocking {
        SavedPhotos.shared = photos
        val temporary = requireNotNull(PhotoPreviewSession().admit(photo("temporary"), pixels))
        settle()
        assertTrue(stored().isEmpty())
        val saved = requireNotNull(PhotoPreviewSession(4).admit(photo("saved"), pixels))
        settle()
        assertEquals(setOf("answer-photos-v1/4/recent/${saved.previewId}"), stored())
        for (hit in listOf(temporary, saved)) requireNotNull(loadPhotoPreview(hit, 4)).recycle()
        // An older message reaches its address through the same call.
        requireNotNull(loadPhotoPreview(photo("older-message"), 4)).recycle()
        assertEquals(1, downloads.size)
    }

    @Test
    fun decodedPhotoQualityDistinguishesFlatAndDetailedPixelsWithoutRejectingSavedPhotos() {
        val flat = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val detailed = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        try {
            flat.eraseColor(android.graphics.Color.GRAY)
            for (y in 0 until 256) {
                for (x in 0 until 256) {
                    detailed.setPixel(x, y, if ((x / 16 + y / 16) % 2 == 0) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
                }
            }
            assertEquals(0, decodedPhotoQuality(flat, false))
            assertTrue(decodedPhotoQuality(detailed, false) > decodedPhotoQuality(flat, false))
        } finally {
            flat.recycle()
            detailed.recycle()
        }
    }

    @Test
    fun reloadFollowsTheSameSwitchesAsPhotoSearch() {
        val on = AppFeatureSettings(toolPluginStates = mapOf(ToolPluginId.WEB_ACCESS to true))
        assertTrue(on.allowsPhotoReload(4))
        assertTrue(on.allowsPhotoReload(null))
        assertFalse(on.copy(toolPluginStates = mapOf(ToolPluginId.WEB_ACCESS to false)).allowsPhotoReload(4))
        assertFalse(on.copy(pluginExecution = mapOf(ToolPluginId.WEB_SEARCH to PluginExecutionSettings(freePhotoSearch = false))).allowsPhotoReload(4))
        val gateway = on.copy(gatewayExclusiveChats = mapOf(4 to "gateway"))
        assertFalse(gateway.allowsPhotoReload(4))
        assertTrue(gateway.allowsPhotoReload(5))
    }

    @Test
    fun theDatabaseFindsFavouritesWithPhotosAndDeletionRemovesTheirFiles() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabaseV2::class.java).build()
        try {
            val room = ChatRoomV2(title = "Paris")
            val chat = db.chatRoomDao().addChatRoom(room).toInt()
            suspend fun add(favorite: Boolean, timeline: List<AssistantTimelineItem>) = db.agentPersistenceDao().insertMessage(
                MessageV2(chatId = chat, content = "Paris", platformType = "main", timeline = timeline, isFavorite = favorite)
            ).toInt()
            val hit = photo("database")
            val starred = add(true, timeline(hit))
            add(true, emptyList())
            add(false, timeline(hit))
            val archived = add(true, timeline(hit))
            withContext(Dispatchers.IO) {
                val sql = db.openHelper.writableDatabase
                val encoded = sql.query("SELECT timeline FROM messages_v2 WHERE message_id = $archived").use {
                    it.moveToFirst()
                    it.getString(0)
                }
                val compressed = ArchivedTextCodec.encode(encoded.padEnd(4096))
                assertTrue(compressed.startsWith(ArchivedTextCodec.PREFIX))
                sql.execSQL("UPDATE messages_v2 SET timeline = ? WHERE message_id = ?", arrayOf<Any>(compressed, archived))
            }
            assertEquals(listOf(starred, archived), db.messageDao().favoriteRepliesWithPhotos().sorted())

            val store = SavedPhotos(
                context.noBackupFilesDir,
                CoroutineScope(jobs + Dispatchers.IO),
                favorites = db.messageDao()::favoriteRepliesWithPhotos,
                reply = db.messageDao()::rawMessage,
                download = { _, _ -> pixels }
            )
            store.reconcile()
            val folder = File(context.noBackupFilesDir, "answer-photos-v1/$chat")
            for (id in listOf(starred, archived)) assertTrue(File(folder, "kept/$id/${hit.previewId}").isFile)
            assertNotNull(store.load(hit, chat))
            ConversationDeletion(db, context).delete(listOf(requireNotNull(db.chatRoomDao().getChatRoom(chat))))
            assertFalse(folder.exists())
        } finally {
            db.close()
        }
    }
}
