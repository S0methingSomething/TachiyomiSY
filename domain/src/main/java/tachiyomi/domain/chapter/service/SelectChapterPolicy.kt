package tachiyomi.domain.chapter.service

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga

/**
 * SY-specific file
 * Evaluates against each complete series before intersecting a caller's visible or queued chapters.
 */
@Inject
class SelectChapterPolicy(
    private val evaluator: ChapterPolicyEvaluator,
    private val preferences: ChapterPolicyPreferences,
    private val getManga: GetManga,
    private val getChapters: GetChaptersByMangaId,
) {
    suspend fun await(chapters: List<Chapter>): List<Chapter> {
        if (preferences.mangaDotRules.get().isBlank()) return chapters
        val selectedIds = chapters.groupBy { it.mangaId }.flatMap { (mangaId, _) ->
            val manga = requireNotNull(getManga.await(mangaId))
            evaluator.select(manga, getChapters.await(mangaId)).map { it.id }
        }.toHashSet()
        return chapters.filter { it.id in selectedIds }
    }
}
