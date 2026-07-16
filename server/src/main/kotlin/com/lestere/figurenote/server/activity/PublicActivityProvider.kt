package com.lestere.figurenote.server.activity

import com.lestere.figurenote.contract.activity.PublicActivityDto

fun interface PublicActivityProvider {
    suspend fun publicActivity(handle: String): PublicActivityDto?
}
