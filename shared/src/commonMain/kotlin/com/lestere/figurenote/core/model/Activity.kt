package com.lestere.figurenote.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ActivityDay(
    val date: String,
    val privateEdits: Int = 0,
    val publicEdits: Int = 0,
    val created: Int = 0,
    val published: Int = 0,
) {
    init {
        require(privateEdits >= 0 && publicEdits >= 0 && created >= 0 && published >= 0)
    }
}
