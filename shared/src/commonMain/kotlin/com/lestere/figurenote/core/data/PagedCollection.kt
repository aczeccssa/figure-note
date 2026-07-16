package com.lestere.figurenote.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PageLoadState {
    data object Idle : PageLoadState
    data object Loading : PageLoadState
    data object EndReached : PageLoadState
    data class Error(val message: String) : PageLoadState
}

class PagedCollection<T : Any>(
    private val keyOf: (T) -> String,
    private val loader: suspend (String?) -> Page<T>,
) {
    private val mutex = Mutex()
    private val mutableItems = MutableStateFlow<List<T>>(emptyList())
    private val mutableState = MutableStateFlow<PageLoadState>(PageLoadState.Idle)
    private var cursor: String? = null

    val items: StateFlow<List<T>> = mutableItems.asStateFlow()
    val state: StateFlow<PageLoadState> = mutableState.asStateFlow()

    suspend fun refresh() = mutex.withLock {
        cursor = null
        mutableItems.value = emptyList()
        mutableState.value = PageLoadState.Idle
        loadNextLocked()
    }

    suspend fun loadNext() = mutex.withLock { loadNextLocked() }

    private suspend fun loadNextLocked() {
        if (mutableState.value is PageLoadState.EndReached ||
            mutableState.value is PageLoadState.Loading
        ) return
        mutableState.value = PageLoadState.Loading
        try {
            val page = loader(cursor)
            val existing = mutableItems.value.associateBy(keyOf).toMutableMap()
            page.items.forEach { existing[keyOf(it)] = it }
            mutableItems.value = existing.values.toList()
            cursor = page.nextCursor
            mutableState.value = if (cursor == null) {
                PageLoadState.EndReached
            } else {
                PageLoadState.Idle
            }
        } catch (failure: Throwable) {
            mutableState.value = PageLoadState.Error(
                failure::class.simpleName ?: "Unable to load",
            )
        }
    }
}

data class Page<T>(
    val items: List<T>,
    val nextCursor: String?,
)
