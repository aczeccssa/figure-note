package com.lestere.figurenote.core.platform

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DesktopSecureTokenStoreTest {
    @Test
    fun tokenPersistsAcrossStoreInstancesAndCanBeCleared() = runTest {
        val directory = createTempDirectory("figure-note-token-test")
        val tokenFile = directory.resolve("refresh-token")

        DesktopSecureTokenStore(tokenFile).writeRefreshToken("refresh-secret")

        assertEquals("refresh-secret", DesktopSecureTokenStore(tokenFile).readRefreshToken())

        DesktopSecureTokenStore(tokenFile).writeRefreshToken(null)

        assertNull(DesktopSecureTokenStore(tokenFile).readRefreshToken())
        assertFalse(Files.exists(tokenFile))
    }

    @Test
    fun tokenFileIsRestrictedToItsOwnerOnPosixFileSystems() = runTest {
        val directory = createTempDirectory("figure-note-token-permissions")
        val tokenFile = directory.resolve("refresh-token")
        val store = DesktopSecureTokenStore(tokenFile)

        store.writeRefreshToken("refresh-secret")

        val permissions = runCatching { Files.getPosixFilePermissions(tokenFile) }.getOrNull()
            ?: return@runTest
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            permissions,
        )
    }
}
