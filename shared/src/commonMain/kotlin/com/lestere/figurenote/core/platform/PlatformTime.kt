package com.lestere.figurenote.core.platform

import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
fun platformNowMillis(): Long = Clock.System.now().toEpochMilliseconds()

object FigureId {
    private const val HEX = "0123456789abcdef"

    fun next(): String = buildString(36) {
        repeat(8) { append(HEX[Random.nextInt(16)]) }
        append('-')
        repeat(4) { append(HEX[Random.nextInt(16)]) }
        append("-4")
        repeat(3) { append(HEX[Random.nextInt(16)]) }
        append('-')
        append(HEX[8 + Random.nextInt(4)])
        repeat(3) { append(HEX[Random.nextInt(16)]) }
        append('-')
        repeat(12) { append(HEX[Random.nextInt(16)]) }
    }
}
