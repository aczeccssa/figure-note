package com.lestere.figurenote.core.data

import com.lestere.figurenote.contract.sync.SyncPullResponse
import com.lestere.figurenote.contract.sync.SyncPushRequest
import com.lestere.figurenote.contract.sync.SyncPushResponse
import com.lestere.figurenote.core.network.ApiClient

class SyncRemoteDataSource(
    private val apiClient: ApiClient,
) {
    suspend fun push(request: SyncPushRequest): SyncPushResponse =
        apiClient.post("sync/push", request)

    suspend fun pull(cursor: String? = null): SyncPullResponse = apiClient.get(
        path = "sync/pull",
        parameters = mapOf("cursor" to cursor),
    )
}
