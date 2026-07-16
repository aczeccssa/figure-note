package com.lestere.figurenote.core.platform

import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DesktopSecureTokenStore(
    private val tokenFile: Path = defaultTokenFile(),
) : SecureTokenStore {
    private val mutex = Mutex()

    override suspend fun readRefreshToken(): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!Files.isRegularFile(tokenFile)) return@withContext null
            restrictFile(tokenFile)
            Files.readString(tokenFile, StandardCharsets.UTF_8)
        }
    }

    override suspend fun writeRefreshToken(value: String?) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (value == null) {
                Files.deleteIfExists(tokenFile)
                return@withContext
            }

            val directory = tokenFile.parent
                ?: error("Desktop token path must have a parent directory")
            Files.createDirectories(directory)
            restrictDirectory(directory)

            val temporaryFile = Files.createTempFile(directory, ".refresh-token-", ".tmp")
            try {
                restrictFile(temporaryFile)
                Files.writeString(
                    temporaryFile,
                    value,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                )
                runCatching {
                    Files.move(
                        temporaryFile,
                        tokenFile,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }.getOrElse {
                    Files.move(temporaryFile, tokenFile, StandardCopyOption.REPLACE_EXISTING)
                }
                restrictFile(tokenFile)
            } finally {
                Files.deleteIfExists(temporaryFile)
            }
        }
    }

    private companion object {
        val ownerFilePermissions = setOf(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
        )
        val ownerDirectoryPermissions = ownerFilePermissions + PosixFilePermission.OWNER_EXECUTE

        fun defaultTokenFile(): Path = Paths.get(
            System.getProperty("user.home"),
            ".figure-note",
            "credentials",
            "refresh-token",
        )

        fun restrictDirectory(path: Path) = restrict(path, ownerDirectoryPermissions)

        fun restrictFile(path: Path) = restrict(path, ownerFilePermissions)

        fun restrict(path: Path, posixPermissions: Set<PosixFilePermission>) {
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(path, posixPermissions)
                return
            }

            val aclView = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                ?: error("This file system cannot provide private desktop credential storage")
            val ownerOnly = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(Files.getOwner(path))
                .setPermissions(EnumSet.allOf(AclEntryPermission::class.java))
                .build()
            aclView.acl = listOf(ownerOnly)
        }
    }
}
