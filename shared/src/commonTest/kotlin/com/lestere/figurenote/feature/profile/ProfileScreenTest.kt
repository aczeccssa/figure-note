package com.lestere.figurenote.feature.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileScreenTest {
    @Test
    fun syncStatusPrioritizesRealErrorsThenPendingWorkThenSuccess() {
        val failed = profileSyncStatus(pendingCount = 3, syncErrorMessage = "Server unreachable")
        assertEquals("Server unreachable", failed.message)
        assertTrue(failed.isError)

        val pending = profileSyncStatus(pendingCount = 3, syncErrorMessage = null)
        assertEquals("3 local operations are waiting for the server.", pending.message)
        assertFalse(pending.isError)

        val synchronized = profileSyncStatus(pendingCount = 0, syncErrorMessage = null)
        assertEquals("Everything is synchronized.", synchronized.message)
        assertFalse(synchronized.isError)
    }
}
