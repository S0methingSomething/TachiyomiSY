package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsOne
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

/**
 * SY-specific file
 */
class RecommendationMangaQueriesTest {
    private val db = InMemoryDatabase()
    private val queries = db.database.mangaQueries

    @AfterEach
    fun close() = db.close()

    @Test
    fun `sparse recommendations do not change initialized manga or user details`() = runTest {
        db.create()
        for (favorite in listOf(false, true)) {
            val id = if (favorite) 2L else 1L
            db.execute(
                """
                INSERT INTO manga (
                    id, source_id, remote_url, remote_title, remote_cover, remote_status,
                    remote_update_strategy, remote_memo, user_favorite_at, user_title,
                    user_notes, user_reader_flags, user_chapter_flags,
                    state_chapter_fetch_interval, state_initialized
                ) VALUES ($id, 7, '/$id', 'Detailed', 'cover', 1, 0, X'7B226B223A317D',
                    ${if (favorite) 1000 else "NULL"}, 'Custom', 'Notes', 42, 13, 0, 1)
                """.trimIndent(),
            )
            val before = queries.getMangaById(id, MangaMapper::mapManga).awaitAsOne()
            upsert("/$id", updateInfo = false)
            queries.getMangaById(id, MangaMapper::mapManga).awaitAsOne() shouldBe before
        }
    }

    @Test
    fun `unseen recommendations insert under their associated source`() = runTest {
        db.create()
        val inserted = upsert("/new", updateInfo = false)
        inserted.source shouldBe 7
        inserted.url shouldBe "/new"
        inserted.ogTitle shouldBe "Sparse"
    }

    @Test
    fun `normal browsing still updates permitted remote fields`() = runTest {
        db.create()
        val inserted = upsert("/new", updateInfo = false)
        db.execute("UPDATE manga SET remote_title = 'Old', user_title = 'Custom' WHERE id = ${inserted.id}")
        val updated = upsert("/new", updateInfo = true)
        updated.ogTitle shouldBe "Sparse"
        updated.userTitle shouldBe "Custom"
    }

    private suspend fun upsert(url: String, updateInfo: Boolean) = queries.insertNetworkManga(
        sourceId = 7,
        remoteUrl = url,
        remoteTitle = "Sparse",
        remoteAuthor = null,
        remoteArtist = null,
        remoteDescription = null,
        remoteGenre = null,
        remoteStatus = 0,
        remoteCover = null,
        remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        remoteMemo = JsonObject(emptyMap()),
        userFavoriteAt = null,
        userReaderFlags = 0,
        userChapterFlags = 0,
        stateChapterLastUpdate = null,
        stateChapterNextUpdate = null,
        stateChapterFetchInterval = 0,
        stateCoverLastModified = null,
        stateInitialized = false,
        stateVersion = 0,
        updateTitle = true,
        updateCover = false,
        updateDetails = false,
        updateInfo = updateInfo,
        mapper = MangaMapper::mapManga,
    ).awaitAsOne()
}
