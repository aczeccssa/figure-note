package com.lestere.figurenote.server.activity

data class ActivityDelta(
    val privateEdits: Int = 0,
    val publicEdits: Int = 0,
    val created: Int = 0,
    val published: Int = 0,
) {
    init {
        require(privateEdits >= 0)
        require(publicEdits >= 0)
        require(created >= 0)
        require(published >= 0)
    }

    val isEmpty: Boolean
        get() = privateEdits == 0 && publicEdits == 0 && created == 0 && published == 0
}
