package com.lestere.figurenote.server.auth

import io.vertx.core.Context
import io.vertx.core.Vertx
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasswordHasherTest {
    @Test
    fun argon2idHashVerifiesOnlyTheOriginalPassword() = runBlocking {
        val executor = RecordingBlockingExecutor()
        val hasher = Argon2PasswordHasher(
            blockingExecutor = executor,
            parameters = Argon2Parameters(memoryKiB = 4_096, iterations = 2, parallelism = 1),
        )

        val hash = hasher.hash("correct horse battery staple".toCharArray())

        assertTrue(hash.startsWith("\$argon2id\$v=19\$"))
        assertTrue(hasher.verify(hash, "correct horse battery staple".toCharArray()))
        assertFalse(hasher.verify(hash, "wrong password".toCharArray()))
    }

    @Test
    fun everyHashingOperationCrossesTheInjectedBlockingBoundary() = runBlocking {
        val executor = RecordingBlockingExecutor()
        val hasher = Argon2PasswordHasher(
            blockingExecutor = executor,
            parameters = Argon2Parameters(memoryKiB = 4_096, iterations = 1, parallelism = 1),
        )

        val hash = hasher.hash("boundary password".toCharArray())
        hasher.verify(hash, "boundary password".toCharArray())

        assertTrue(executor.executionCount == 2)
    }

    @Test
    fun productionExecutorRunsWorkOnABoundedWorkerInsteadOfTheEventLoop() = runBlocking {
        val vertx = Vertx.vertx()
        val executor = VertxBlockingExecutor(vertx, name = "password-hasher-test", poolSize = 1)
        try {
            val executionContext = executor.execute {
                Context.isOnWorkerThread() to Context.isOnEventLoopThread()
            }

            assertTrue(executionContext.first)
            assertFalse(executionContext.second)
        } finally {
            executor.close()
            vertx.close().await()
        }
    }

    private class RecordingBlockingExecutor : BlockingExecutor {
        var executionCount = 0

        override suspend fun <T> execute(block: () -> T): T {
            executionCount += 1
            return block()
        }
    }
}
