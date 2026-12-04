// Adapted from https://github.com/keiyoushi/extensions-source (5582de79d8)
// Copyright extensions-source contributors, Apache-2.0
package eu.kanade.tachiyomi.source.online.all

import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.policy.MangaDotContentMetadata
import exh.policy.MangaDotMetadata
import exh.source.ContentMetadataSource
import exh.source.DelegatedHttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import tachiyomi.domain.chapter.service.ChapterPolicyPreferences

/**
 * SY-specific file
 * Retains all language-matching candidates; app policies select without deleting history.
 */
class MangaDot(delegate: HttpSource, private val preferences: ChapterPolicyPreferences) :
    DelegatedHttpSource(delegate), ContentMetadataSource {
    companion object {
        // Stable IDs retained by MangaDot's en.mangadotnet → all.mangadotnet migration.
        val SOURCE_IDS = listOf(
            5133570518916566066L, 4728703871864086205L, 4621039982977056475L, 8689086897953658974L,
            4593442970144109426L, 2076066796458496830L, 182506561627032263L, 522919629093846860L,
            5339181991315919474L, 5900936305360403385L, 5536176722691621839L, 7568879765052968178L,
            6544312035114371248L, 7781185259229560796L, 1739134904773959471L, 6280808899001059050L,
            7524478288761759786L, 4686432307246610016L, 2744567066632059507L, 8591108444263884327L,
            8788147393700258423L, 2305771977147956314L, 8733946525904795862L, 5980076819966447323L,
            3456620422576095825L, 2379671138411944871L, 9192319104809604483L, 2111970709663576933L,
            6840185760082019759L, 516446519459282312L, 1374245104599191336L, 6883842335519142390L,
            7223291528565862680L, 8911989140118399619L, 1356109540530417190L, 5046796980408019790L,
            4958143963089747877L, 8348427309728988846L, 5964430973280552505L, 3578850460057110410L,
            3741155905873931805L,
        )
    }

    override suspend fun getContentMetadata(manga: SManga): kotlinx.serialization.json.JsonObject {
        val request = Request.Builder()
            .url("$baseUrl/manga/${manga.url}.data?_routes=pages/MangaDetailPage")
            .headers(delegate.headers)
            .build()
        return delegate.client.newCall(request).awaitSuccess().use {
            MangaDotContentMetadata.parse(it.body.string())
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        // Keep the complete remote list once opted in, even after disabling selection.
        if (preferences.mangaDotRules.get().isBlank() && chapters.none { MangaDotMetadata.MEMO_KEY in it.memo }) {
            return@coroutineScope delegate.getMangaUpdate(manga, chapters, fetchDetails, fetchChapters)
        }
        val details = async {
            if (fetchDetails) {
                delegate.getMangaUpdate(manga, chapters, fetchDetails = true, fetchChapters = false).manga
            } else {
                manga
            }
        }
        val uploads = async {
            if (fetchChapters) {
                val chapterUploads = async { fetchUploads(manga.url, volumes = false) }
                val volumeUploads = async { fetchUploads(manga.url, volumes = true) }
                chapterUploads.await() + volumeUploads.await()
            } else {
                chapters
            }
        }
        SMangaUpdate(details.await(), uploads.await())
    }

    private suspend fun fetchUploads(mangaUrl: String, volumes: Boolean): List<SChapter> {
        val endpoint = if (volumes) "volumes" else "chapters/list"
        val url = "$baseUrl/api/manga/$mangaUrl/$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("lang", MangaDotMetadata.queryLanguage(lang))
            .build()
        val request = Request.Builder().url(url).headers(delegate.headers)
            .header("Accept", "application/json")
            .header("X-Requested-With", "XMLHttpRequest")
            .build()
        return delegate.client.newCall(request).awaitSuccess().use {
            MangaDotMetadata.chapters(it.body.string(), lang, volumes)
        }
    }
}
