@file:OptIn(
    kotlinx.cinterop.BetaInteropApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)

package com.lestere.figurenote.core.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringGetCString
import platform.CoreFoundation.CFStringGetLength
import platform.CoreFoundation.CFStringGetMaximumSizeForEncoding
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal class IosKeychainSecureTokenStore(
    private val service: String = NSBundle.mainBundle.bundleIdentifier
        ?: "com.lestere.figurenote",
) : SecureTokenStore {
    override suspend fun readRefreshToken(): String? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = (baseQuery() + mapOf(
            kSecReturnData.asString() to true,
            kSecMatchLimit.asString() to kSecMatchLimitOne.asString(),
        )).useCFDictionary { query ->
            SecItemCopyMatching(query, result.ptr)
        }
        when (status) {
            errSecItemNotFound -> null
            errSecSuccess -> (CFBridgingRelease(result.value) as? NSData)
                ?.toByteArray()
                ?.decodeToString()
            else -> error("Unable to read iOS refresh credential (OSStatus $status)")
        }
    }

    override suspend fun writeRefreshToken(value: String?) {
        if (value == null) {
            val status = baseQuery().useCFDictionary { query -> SecItemDelete(query) }
            check(status == errSecSuccess || status == errSecItemNotFound) {
                "Unable to delete iOS refresh credential (OSStatus $status)"
            }
            return
        }

        val data = value.encodeToByteArray().toNSData()
        val updateStatus = baseQuery().useCFDictionary { query ->
            mapOf(kSecValueData.asString() to data).useCFDictionary { attributes ->
                SecItemUpdate(query, attributes)
            }
        }
        if (updateStatus == errSecSuccess) return
        check(updateStatus == errSecItemNotFound) {
            "Unable to update iOS refresh credential (OSStatus $updateStatus)"
        }

        val addStatus = (baseQuery() + mapOf(
            kSecValueData.asString() to data,
            kSecAttrAccessible.asString() to
                kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly.asString(),
        )).useCFDictionary { attributes ->
            SecItemAdd(attributes, null)
        }
        check(addStatus == errSecSuccess) {
            "Unable to save iOS refresh credential (OSStatus $addStatus)"
        }
    }

    private fun baseQuery(): Map<Any?, Any?> = mapOf(
        kSecClass.asString() to kSecClassGenericPassword.asString(),
        kSecAttrService.asString() to service,
        kSecAttrAccount.asString() to ACCOUNT,
    )

    private companion object {
        const val ACCOUNT = "refresh-token"
    }
}

private inline fun <T> Map<*, *>.useCFDictionary(block: (CFDictionaryRef) -> T): T {
    val retained = requireNotNull(CFBridgingRetain(this))
    return try {
        block(retained.reinterpret())
    } finally {
        CFRelease(retained)
    }
}

private fun CFStringRef?.asString(): String {
    val value = requireNotNull(this)
    val capacity = CFStringGetMaximumSizeForEncoding(
        CFStringGetLength(value),
        kCFStringEncodingUTF8,
    ) + 1
    return memScoped {
        val buffer = allocArray<ByteVar>(capacity)
        check(CFStringGetCString(value, buffer, capacity, kCFStringEncodingUTF8))
        buffer.toKString()
    }
}

private fun NSData.toByteArray(): ByteArray {
    if (length == 0uL) return ByteArray(0)
    val pointer = bytes?.reinterpret<ByteVar>() ?: return ByteArray(0)
    return pointer.readBytes(length.toInt())
}

private fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinnedBytes { pointer ->
        NSData.create(bytes = pointer, length = size.toULong())
    }
}

private inline fun <T> ByteArray.usePinnedBytes(block: (CPointer<ByteVar>) -> T): T =
    usePinned {
        block(it.addressOf(0))
    }
