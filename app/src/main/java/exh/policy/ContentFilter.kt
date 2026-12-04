package exh.policy

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.model.toSManga
import exh.source.ContentMetadataSource
import exh.source.EnhancedHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.ContentFilterPreferences
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 * Unknown, unsupported, or failed metadata never passes an enabled filter.
 */
@Inject
@SingleIn(AppScope::class)
class ContentFilter(
    val preferences: ContentFilterPreferences,
    private val sourceManager: SourceManager,
    private val getManga: tachiyomi.domain.manga.interactor.GetManga,
) {
    private val requests = Semaphore(2)
    private val cache = LinkedHashMap<Pair<Long, String>, Pair<Long, JsonObject>>(200, 0.75f, true)

    suspend fun allows(manga: Manga): Boolean {
        if (!preferences.enabled.get()) return true
        val key = manga.source to manga.url
        return try {
            val source = sourceManager.get(manga.source).let {
                if (it is EnhancedHttpSource) it.source() else it
            } as? ContentMetadataSource ?: return false
            val cached = synchronized(cache) { cache[key]?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.second }
            val metadata = cached ?: requests.withPermit {
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(30_000) { source.getContentMetadata(manga.toSManga()) }
                }
            }?.also {
                synchronized(cache) {
                    cache[key] = System.currentTimeMillis() to it
                    while (cache.size > 200) cache.remove(cache.keys.first())
                }
            } ?: return false
            allowsMetadata(metadata, preferences.excludedTags.get())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun filter(mangas: List<Manga>): List<Manga> = mangas.filter { allows(it) }

    suspend fun allowsId(mangaId: Long): Boolean =
        !preferences.enabled.get() || getManga.await(mangaId)?.let { allows(it) } == true

    companion object {
        internal fun allowsMetadata(metadata: JsonObject, excludedTags: String): Boolean {
            if (!metadata["rating"]?.jsonPrimitive?.content.equals("safe", ignoreCase = true)) return false
            if (metadata["adult"]?.jsonPrimitive?.booleanOrNull != false) return false
            val tags = (metadata["tags"] as? JsonArray)?.map { it.jsonPrimitive.content.lowercase() } ?: return false
            val excluded = excludedTags.split(',', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            return tags.none { it in excluded }
        }
    }
}
