package exh.recs.sources

import androidx.paging.PagingState
import exh.metadata.metadata.RaisedSearchMetadata
import exh.recs.RecommendationRepository
import exh.recs.RecommendationRequest
import kotlinx.coroutines.CancellationException
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource

/**
 * SY-specific file
 * Paging owns only its cursor and seen identities; repository snapshots outlive adapters.
 */
class RepositoryRecommendationPagingSource(
    private val repository: RecommendationRepository,
    private val request: RecommendationRequest,
    private val refresh: Boolean = false,
) : SourcePagingSource() {
    private val seen = hashSetOf<Pair<Long, String>>()

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>> {
        val pageNumber = params.key ?: 1
        return try {
            val page = repository.await(request, pageNumber.toInt(), refresh && pageNumber == 1L)
            LoadResult.Page(
                page.items.filter { seen.add(it.manga.source to it.manga.url) }.map { it.manga to it.metadata() },
                prevKey = null,
                nextKey = if (page.hasNextPage) pageNumber + 1 else null,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            LoadResult.Error(error)
        }
    }

    override fun getRefreshKey(state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>): Long? = null
}
