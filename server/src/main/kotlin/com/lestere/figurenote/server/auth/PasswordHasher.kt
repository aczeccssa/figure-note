package com.lestere.figurenote.server.auth

import de.mkammerer.argon2.Argon2Factory
import io.vertx.core.Vertx
import io.vertx.core.WorkerExecutor
import io.vertx.kotlin.coroutines.coAwait
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

interface PasswordHasher {
    suspend fun hash(password: CharArray): String

    suspend fun verify(encodedHash: String, password: CharArray): Boolean
}

data class Argon2Parameters(
    val memoryKiB: Int = 65_536,
    val iterations: Int = 3,
    val parallelism: Int = 1,
) {
    init {
        require(memoryKiB >= 8) { "Argon2 memory must be at least 8 KiB" }
        require(iterations >= 1) { "Argon2 iterations must be positive" }
        require(parallelism >= 1) { "Argon2 parallelism must be positive" }
    }
}

interface BlockingExecutor {
    suspend fun <T> execute(block: () -> T): T
}

class VertxBlockingExecutor(
    vertx: Vertx,
    name: String = "figure-note-password-hashing",
    poolSize: Int = 2,
    maxExecuteTime: Long = 60,
    maxExecuteTimeUnit: TimeUnit = TimeUnit.SECONDS,
) : BlockingExecutor, AutoCloseable {
    private val worker: WorkerExecutor

    init {
        require(name.isNotBlank()) { "Worker executor name must not be blank" }
        require(poolSize in 1..16) { "Worker executor pool size must be between 1 and 16" }
        require(maxExecuteTime > 0) { "Worker executor max execution time must be positive" }
        worker = vertx.createSharedWorkerExecutor(
            name,
            poolSize,
            maxExecuteTime,
            maxExecuteTimeUnit,
        )
    }

    override suspend fun <T> execute(block: () -> T): T =
        worker.executeBlocking(Callable(block), false).coAwait()

    override fun close() {
        worker.close()
    }
}

class Argon2PasswordHasher(
    private val blockingExecutor: BlockingExecutor,
    private val parameters: Argon2Parameters = Argon2Parameters(),
) : PasswordHasher {
    override suspend fun hash(password: CharArray): String {
        require(password.isNotEmpty()) { "Password must not be empty" }
        val material = password.copyOf()
        return blockingExecutor.execute {
            val argon2 = Argon2Factory.create(Argon2Factory.Argon2Types.ARGON2id)
            try {
                argon2.hash(
                    parameters.iterations,
                    parameters.memoryKiB,
                    parameters.parallelism,
                    material,
                )
            } finally {
                argon2.wipeArray(material)
            }
        }
    }

    override suspend fun verify(encodedHash: String, password: CharArray): Boolean {
        if (!encodedHash.startsWith(ARGON2ID_PREFIX) || password.isEmpty()) return false
        val material = password.copyOf()
        return blockingExecutor.execute {
            val argon2 = Argon2Factory.create(Argon2Factory.Argon2Types.ARGON2id)
            try {
                runCatching { argon2.verify(encodedHash, material) }.getOrDefault(false)
            } finally {
                argon2.wipeArray(material)
            }
        }
    }

    private companion object {
        const val ARGON2ID_PREFIX = "\$argon2id\$v=19\$"
    }
}
