package com.lestere.figurenote

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform