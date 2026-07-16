package com.lestere.figurenote.core.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import org.mobilenativefoundation.store.store5.Fetcher
import org.mobilenativefoundation.store.store5.Store
import org.mobilenativefoundation.store.store5.StoreBuilder

class CursorPagingSource<T : Any>(
    private val loader: suspend (String?) -> Page<T>,
) : PagingSource<String, T>() {
    override suspend fun load(params: LoadParams<String>): LoadResult<String, T> = try {
        val page = loader(params.key)
        LoadResult.Page(
            data = page.items,
            prevKey = null,
            nextKey = page.nextCursor,
        )
    } catch (failure: Throwable) {
        LoadResult.Error(failure)
    }

    override fun getRefreshKey(state: PagingState<String, T>): String? = null
}

object StoreAdapter {
    fun <Key : Any, Value : Any> create(
        name: String = "figure-note",
        fetch: suspend (Key) -> Value,
    ): Store<Key, Value> = StoreBuilder.from(
        Fetcher.of(name = name, fetch = fetch),
    ).build()
}
