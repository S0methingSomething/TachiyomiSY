package exh.policy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import exh.pref.DelegateSourcePreferences
import exh.source.ContentMetadataSource
import exh.source.EnhancedHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.service.ChapterPolicyEvaluator
import tachiyomi.domain.chapter.service.ChapterPolicyPreferences
import tachiyomi.domain.manga.interactor.GetAllManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 * Keeps policy text out of saved-instance-state parcels.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ChapterPolicyViewModel(
    private val preferences: ChapterPolicyPreferences,
    private val evaluator: ChapterPolicyEvaluator,
    private val getAllManga: GetAllManga,
    private val getChapters: GetChaptersByMangaId,
    private val contentFilter: ContentFilter,
    sourceManager: SourceManager,
    delegatePreferences: DelegateSourcePreferences,
) : ViewModel() {
    val contentFilterPreferences get() = contentFilter.preferences
    private val mutableState = MutableStateFlow(State(script = preferences.mangaDotRules.get()))
    val state = mutableState.asStateFlow()
    private var work: Job? = null

    init {
        viewModelScope.launch {
            combine(
                sourceManager.sources,
                delegatePreferences.delegateSources.changes().onStart { emit(delegatePreferences.delegateSources.get()) },
            ) { sources, _ ->
                sources.any { source ->
                    val effective = if (source is EnhancedHttpSource) source.source() else source
                    effective is ContentMetadataSource
                }
            }.collect { available ->
                mutableState.update { it.copy(metadataSourceAvailable = available) }
            }
        }
        viewModelScope.launch {
            combine(contentFilterPreferences.enabled.changes(), contentFilterPreferences.excludedTags.changes()) { _, _ -> Unit }
                .collectLatest {
                    work?.cancel()
                    mutableState.update { it.copy(titles = emptyList(), previewManga = null, selection = null) }
                    val titles = getAllManga.await().filter { manga ->
                        getChapters.await(manga.id).any { MangaDotMetadata.MEMO_KEY in it.memo } && contentFilter.allows(manga)
                    }.sortedBy { it.title.lowercase() }
                    mutableState.update { it.copy(titles = titles) }
                }
        }
    }

    fun edit(script: String) {
        work?.cancel()
        mutableState.update { it.copy(script = script, message = null, selection = null) }
    }

    fun save() = runWork {
        evaluator.validate(it.script)
        it.titles.forEach { manga ->
            evaluator.evaluate(manga, getChapters.await(manga.id), it.script)
        }
        preferences.mangaDotRules.set(it.script)
        mutableState.update { current -> current.copy(message = "Saved", selection = null) }
    }

    fun preview(manga: Manga, chapterId: Long? = null) = runWork {
        check(contentFilter.allows(manga)) { "This title is hidden by the metadata filter" }
        val selection = evaluator.evaluate(manga, getChapters.await(manga.id), it.script, chapterId)
        mutableState.update { current -> current.copy(selection = selection, previewManga = manga, message = null) }
    }

    private fun runWork(block: suspend (State) -> Unit) {
        work?.cancel()
        val snapshot = mutableState.value
        work = viewModelScope.launch {
            try {
                block(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(message = e.message ?: e.toString()) }
            }
        }
    }

    data class State(
        val script: String,
        val titles: List<Manga> = emptyList(),
        val previewManga: Manga? = null,
        val selection: ChapterPolicyEvaluator.Selection? = null,
        val message: String? = null,
        val metadataSourceAvailable: Boolean? = null,
    )
}
