package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.telegram.DarkeDriveTelegramClient
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.local.database.inImmediateTransaction
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.local.entity.FolderEntity
import com.drdisagree.teledrive.data.remote.darkedrive.DarkeDriveApiClient
import com.drdisagree.teledrive.data.remote.darkedrive.DarkeDriveRemoteFile
import com.drdisagree.teledrive.domain.model.BackupState
import com.drdisagree.teledrive.domain.model.FileCategory
import com.drdisagree.teledrive.domain.repository.SyncRepository
import com.drdisagree.teledrive.domain.repository.SyncStats
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DarkeDriveSyncRepository(
    private val api: DarkeDriveApiClient,
    private val fileDao: FileDao,
    private val folderDao: FolderDao,
    private val database: TeleDriveDatabase
) : SyncRepository {

    private val _syncing = MutableStateFlow(false)
    override val syncing: Flow<Boolean> = _syncing

    private val _indexedSoFar = MutableStateFlow(0)
    override val indexedSoFar: Flow<Int> = _indexedSoFar

    private val _lockedFileCounts = MutableStateFlow<Map<Long, Int>>(emptyMap())
    override val lockedFileCounts: Flow<Map<Long, Int>> = _lockedFileCounts

    private val syncMutex = Mutex()

    override suspend fun fullResync(): AppResult<SyncStats> = runSync()

    override suspend fun incrementalSync(): AppResult<SyncStats> = runSync()

    override suspend fun syncOnStart(): AppResult<SyncStats> = runSync()

    override suspend fun catchUpWithRemote(): AppResult<SyncStats>? {
        if (syncMutex.isLocked) return null
        return runSync(quiet = true)
    }

    override suspend fun followRemoteChanges() {
        while (true) {
            delay(30_000L)
            if (api.currentSession().isAuthenticated) {
                runCatching { catchUpWithRemote() }
            }
        }
    }

    private suspend fun runSync(quiet: Boolean = false): AppResult<SyncStats> = syncMutex.withLock {
        if (!api.currentSession().isAuthenticated) {
            return@withLock AppResult.Success(SyncStats(0, 0, 0))
        }
        if (!quiet) {
            _syncing.value = true
            _indexedSoFar.value = 0
        }
        try {
            var inserted = 0
            var updated = 0
            var totalSeen = 0
            val chatId = DarkeDriveTelegramClient.DARKEDRIVE_CHAT_ID
            val now = System.currentTimeMillis()
            val visitedFolders = mutableSetOf<String>()
            var currentLevel = listOf<String?>(null)

            while (currentLevel.isNotEmpty()) {
                val pages = coroutineScope {
                    currentLevel.chunked(10).flatMap { batch ->
                        batch.map { parentId ->
                            async {
                                val items = mutableListOf<DarkeDriveRemoteFile>()
                                var cursor: String? = null
                                do {
                                    val page = api.listFiles(parentId = parentId, cursor = cursor, status = "active")
                                    items.addAll(page.items)
                                    cursor = page.nextCursor
                                } while (!cursor.isNullOrBlank())
                                items
                            }
                        }.awaitAll()
                    }
                }.flatten()

                if (pages.isEmpty()) break
                totalSeen += pages.size
                if (!quiet) _indexedSoFar.value = totalSeen

                val nextLevel = mutableListOf<String?>()
                database.inImmediateTransaction {
                    val folders = pages.filter { it.kind == "folder" }
                    val files = pages.filter { it.kind != "folder" }

                    for (folder in folders) {
                        if (visitedFolders.add(folder.id)) {
                            nextLevel.add(folder.id)
                        }
                        val existing = folderDao.byId(folder.id)
                        val entity = FolderEntity(
                            id = folder.id,
                            chatId = chatId,
                            parentId = folder.parentId,
                            name = folder.name,
                            isHidden = existing?.isHidden ?: false,
                            isArchived = existing?.isArchived ?: false,
                            isFavorite = existing?.isFavorite ?: false,
                            isAvailableOffline = existing?.isAvailableOffline ?: false,
                            icon = existing?.icon,
                            trashedAt = null,
                            preTrashParentId = null,
                            pendingPublish = false,
                            createdAt = folder.createdAtMs,
                            modifiedAt = folder.modifiedAtMs,
                            changedAt = now
                        )
                        folderDao.upsert(entity)
                        if (existing == null) inserted++ else updated++
                    }

                    for (remote in files) {
                        val existing = fileDao.byId(remote.id)
                        val category = FileCategory.fromMimeType(remote.mimeType, remote.name)
                        val entity = FileEntity(
                            id = remote.id,
                            folderId = remote.parentId,
                            name = remote.name,
                            sizeBytes = remote.size,
                            mimeType = remote.mimeType,
                            category = category,
                            localPath = existing?.localPath,
                            contentHash = existing?.contentHash,
                            chatId = chatId,
                            messageId = remote.id.hashCode().toLong(),
                            remoteFileId = remote.id,
                            remoteUniqueId = remote.id,
                            backupState = BackupState.BACKED_UP,
                            isHidden = existing?.isHidden ?: false,
                            isArchived = existing?.isArchived ?: false,
                            isFavorite = existing?.isFavorite ?: false,
                            isAvailableOffline = existing?.isAvailableOffline ?: false,
                            isEncrypted = remote.encrypted,
                            width = existing?.width,
                            height = existing?.height,
                            durationMs = existing?.durationMs,
                            trashedAt = null,
                            preTrashFolderId = null,
                            pendingPublish = false,
                            partCount = 1,
                            iconFileId = remote.id,
                            createdAt = remote.createdAtMs,
                            modifiedAt = remote.modifiedAtMs,
                            addedAt = existing?.addedAt ?: now
                        )
                        fileDao.upsert(entity)
                        if (existing == null) inserted++ else updated++
                    }
                }
                currentLevel = nextLevel
            }

            AppResult.Success(SyncStats(inserted = inserted, updated = updated, detachedFromRemote = 0))
        } catch (e: Exception) {
            SafeLog.w("DarkeDriveSync", "Sync failed", e)
            AppResult.Failure(AppError.TelegramError(500, e.message ?: "Sync failed"))
        } finally {
            _syncing.value = false
        }
    }
}
