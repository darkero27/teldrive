package com.drdisagree.teledrive.core.telegram

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.data.remote.darkedrive.DarkeDriveApiClient
import com.drdisagree.teledrive.domain.model.Country
import com.drdisagree.teledrive.domain.model.LinkMetadata
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

class DarkeDriveTelegramClient(
    private val api: DarkeDriveApiClient,
    private val storagePaths: AppStoragePaths
) : TelegramClient {

    val apiClient: DarkeDriveApiClient get() = api

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _authState = MutableStateFlow<TelegramAuthState>(TelegramAuthState.Uninitialized)
    override val authState: StateFlow<TelegramAuthState> = _authState

    private val _sessionRevoked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val sessionRevoked: Flow<Unit> = _sessionRevoked

    private val _connectionState = MutableStateFlow(TelegramConnectionState.READY)
    override val connectionState: StateFlow<TelegramConnectionState> = _connectionState

    private var activeFlowId: String = ""
    private var activePhone: String = ""
    private var qrPollJob: Job? = null

    private data class ResolvedMeta(val remoteId: String, val name: String, val size: Long)
    private val resolvedByIntId = ConcurrentHashMap<Int, ResolvedMeta>()
    private val resolvedByRemoteId = ConcurrentHashMap<String, ResolvedMeta>()

    override suspend fun start(credentials: TelegramCredentials) {
        if (api.currentSession().isAuthenticated) {
            _authState.value = TelegramAuthState.Ready
            _connectionState.value = TelegramConnectionState.READY
        } else {
            _authState.value = TelegramAuthState.WaitingForPhoneNumber
        }
    }

    override suspend fun listStorageChannels(knownChatIds: List<Long>): List<StorageChannel> =
        listOf(StorageChannel(chatId = DARKEDRIVE_CHAT_ID, title = "DarkeDrive", documentCount = 0))

    override suspend fun createStorageChannel(label: String): StorageChannel =
        StorageChannel(chatId = DARKEDRIVE_CHAT_ID, title = label.ifBlank { "DarkeDrive" }, documentCount = 0)

    override suspend fun editDocument(
        chatId: Long,
        messageId: Long,
        localPath: String,
        caption: String
    ): RemoteDocument = error("editDocument not supported in DarkeDrive mode")

    override suspend fun linkPreview(url: String, withImage: Boolean): LinkMetadata? = null

    override suspend fun renameStorageChannel(chatId: Long, label: String): String = label

    override suspend fun deleteStorageChannel(chatId: Long) = Unit

    override suspend fun chatExists(chatId: Long): Boolean = chatId == DARKEDRIVE_CHAT_ID

    override suspend fun fetchChannelPhoto(chatId: Long): String? = null

    override suspend fun setChannelPhoto(chatId: Long, path: String?): String? = null

    override suspend fun countries(): List<Country> = listOf(
        Country("ID", "Indonesia", "62"),
        Country("SG", "Singapore", "65"),
        Country("MY", "Malaysia", "60"),
        Country("US", "United States", "1"),
        Country("GB", "United Kingdom", "44"),
        Country("JP", "Japan", "81"),
        Country("AU", "Australia", "61")
    )

    override suspend fun detectedCountryCode(): String = "ID"

    override suspend fun submitPhoneNumber(phoneNumber: String) {
        qrPollJob?.cancel()
        val normalized = phoneNumber.trim().let {
            if (it.startsWith("+")) it else "+$it"
        }
        val started = api.startPhoneAuth(normalized)
        activeFlowId = started.flowId
        activePhone = normalized
        _authState.value = TelegramAuthState.WaitingForCode(
            phoneNumber = normalized,
            channel = CodeDeliveryChannel.TELEGRAM_APP,
            codeLength = 5,
            resendTimeoutSeconds = 60
        )
    }

    override suspend fun requestQrCodeAuthentication() {
        qrPollJob?.cancel()
        val qr = api.startQrAuth()
        activeFlowId = qr.flowId
        _authState.value = TelegramAuthState.WaitingForQrScan(qr.qrUrl)
        qrPollJob = scope.launch {
            while (_authState.value is TelegramAuthState.WaitingForQrScan) {
                delay(2000)
                runCatching {
                    val (state, nextUrl) = api.pollQrAuth(activeFlowId)
                    when (state) {
                        "ready" -> {
                            _authState.value = TelegramAuthState.Ready
                            return@launch
                        }
                        "password_required" -> {
                            _authState.value = TelegramAuthState.WaitingForPassword(null)
                            return@launch
                        }
                        else -> if (nextUrl.isNotBlank()) {
                            _authState.value = TelegramAuthState.WaitingForQrScan(nextUrl)
                        }
                    }
                }
            }
        }
    }

    override suspend fun restartAuthentication() {
        qrPollJob?.cancel()
        _authState.value = TelegramAuthState.WaitingForPhoneNumber
    }

    override suspend fun submitEmailAddress(email: String) = Unit

    override suspend fun submitEmailCode(code: String) = Unit

    override suspend fun submitCode(code: String) {
        val done = api.verifyCode(activeFlowId, code)
        _authState.value = if (done) {
            TelegramAuthState.Ready
        } else {
            TelegramAuthState.WaitingForPassword(null)
        }
    }

    override suspend fun submitPassword(password: String) {
        api.verifyPassword(activeFlowId, password)
        _authState.value = TelegramAuthState.Ready
    }

    override suspend fun resendCode() {
        if (activePhone.isNotBlank()) submitPhoneNumber(activePhone)
    }

    override suspend fun logout() {
        qrPollJob?.cancel()
        api.clearSession()
        _authState.value = TelegramAuthState.WaitingForPhoneNumber
    }

    override suspend fun getCurrentUser(): TelegramUser {
        val me = if (api.currentSession().userId != 0L) api.currentSession() else api.getMe()
        val parts = me.displayName.trim().split(" ", limit = 2)
        return TelegramUser(
            id = me.userId.takeIf { it != 0L } ?: 1L,
            firstName = parts.getOrElse(0) { me.username.ifBlank { "DarkeDrive" } },
            lastName = parts.getOrElse(1) { "" },
            username = me.username.ifBlank { null },
            phoneNumber = "",
            isPremium = me.isPremium,
            photoPath = null
        )
    }

    override suspend fun getLimits(): TelegramLimits =
        TelegramLimits.forPremium(api.currentSession().isPremium)

    override suspend fun applyProxy(proxy: TelegramProxy?) = Unit

    override suspend fun testProxy(proxy: TelegramProxy) = Unit

    override suspend fun reconnect() {
        _connectionState.value = TelegramConnectionState.READY
    }

    override suspend fun ensureStorageChat(knownChatId: Long?): Long = DARKEDRIVE_CHAT_ID

    override fun uploadDocument(
        chatId: Long,
        localPath: String,
        fileName: String,
        mimeType: String,
        caption: String,
        thumbnailPath: String?
    ): Flow<TelegramUploadEvent> = uploadDocumentToFolder(null, localPath, fileName, mimeType)

    fun uploadDocumentToFolder(
        folderId: String?,
        localPath: String,
        fileName: String,
        mimeType: String
    ): Flow<TelegramUploadEvent> = kotlinx.coroutines.flow.channelFlow {
        val localFile = File(localPath)
        val tempMsgId = System.currentTimeMillis()
        send(TelegramUploadEvent.Started(tempMsgId))
        val remote = api.uploadLocalFile(
            parentId = folderId,
            file = localFile,
            fileName = fileName,
            mimeType = mimeType,
            onProgress = { sent, total ->
                trySend(TelegramUploadEvent.Progress(sent, total))
            }
        )
        send(TelegramUploadEvent.Progress(localFile.length(), localFile.length()))
        send(
            TelegramUploadEvent.Completed(
                RemoteDocument(
                    chatId = DARKEDRIVE_CHAT_ID,
                    messageId = remote.id.hashCode().toLong(),
                    remoteFileId = remote.id,
                    uniqueFileId = remote.id,
                    fileName = remote.name,
                    mimeType = remote.mimeType,
                    sizeBytes = remote.size,
                    caption = "",
                    dateSeconds = (remote.modifiedAtMs / 1000L).toInt()
                )
            )
        )
    }

    override suspend fun copyDocument(
        chatId: Long,
        remoteFileId: String,
        fileName: String,
        mimeType: String,
        caption: String
    ): RemoteDocument {
        val copied = api.copyFile(remoteFileId, null, fileName)
        return RemoteDocument(
            chatId = DARKEDRIVE_CHAT_ID,
            messageId = copied.id.hashCode().toLong(),
            remoteFileId = copied.id,
            uniqueFileId = copied.id,
            fileName = copied.name,
            mimeType = copied.mimeType,
            sizeBytes = copied.size,
            caption = "",
            dateSeconds = (copied.modifiedAtMs / 1000L).toInt()
        )
    }

    override fun downloadDocument(remoteFileId: String): Flow<TelegramDownloadEvent> = flow {
        val meta = resolveMeta(remoteFileId)
        val destDir = File(storagePaths.cacheDir, "darkedrive_downloads").apply { mkdirs() }
        val destFile = File(destDir, "${remoteFileId}_${meta.name}")
        val size = api.downloadFile(remoteFileId, meta.name, destFile) { _, _ -> }
        emit(TelegramDownloadEvent.Progress(size, size))
        emit(TelegramDownloadEvent.Completed(destFile.absolutePath, size))
    }

    override suspend fun fetchThumbnail(chatId: Long, messageId: Long): ByteArray? = null

    override suspend fun resolveFile(remoteFileId: String): TelegramFileInfo {
        val meta = resolveMeta(remoteFileId)
        val intId = remoteFileId.hashCode()
        return TelegramFileInfo(
            fileId = intId,
            sizeBytes = meta.size,
            localPath = null,
            isDownloadingCompleted = false,
            isDownloadingActive = false,
            downloadOffset = 0L,
            downloadedPrefixSize = 0L
        )
    }

    override suspend fun getFileInfo(fileId: Int): TelegramFileInfo {
        val meta = resolvedByIntId[fileId] ?: throw TelegramException(404, "File not resolved")
        return TelegramFileInfo(
            fileId = fileId,
            sizeBytes = meta.size,
            localPath = null,
            isDownloadingCompleted = false,
            isDownloadingActive = false,
            downloadOffset = 0L,
            downloadedPrefixSize = 0L
        )
    }

    override suspend fun requestFileRange(fileId: Int, offset: Long, limit: Long) = Unit

    override suspend fun readFilePart(fileId: Int, offset: Long, count: Long): ByteArray {
        val meta = resolvedByIntId[fileId] ?: throw TelegramException(404, "File not resolved")
        return api.readContentRange(meta.remoteId, meta.name, offset, count)
    }

    override suspend fun cancelFileDownload(fileId: Int) = Unit

    override suspend fun clearDownloadedFiles() {
        File(storagePaths.cacheDir, "darkedrive_downloads").deleteRecursively()
    }

    override suspend fun deleteLocalCopy(remoteFileId: String) = Unit

    override fun fileUpdates(fileId: Int): Flow<TelegramFileInfo> = emptyFlow()

    override suspend fun fetchDocuments(chatId: Long, fromMessageId: Long, limit: Int): RemoteDocumentPage =
        RemoteDocumentPage(documents = emptyList(), nextFromMessageId = 0L)

    override suspend fun getDocument(chatId: Long, messageId: Long): RemoteDocument? = null

    override suspend fun editCaption(chatId: Long, messageId: Long, caption: String) = Unit

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>) = Unit

    override fun messageChanges(chatId: Long): Flow<MessageChange> = emptyFlow()

    override suspend fun openChat(chatId: Long) = Unit

    override suspend fun closeChat(chatId: Long) = Unit

    private suspend fun resolveMeta(remoteFileId: String): ResolvedMeta {
        resolvedByRemoteId[remoteFileId]?.let { return it }
        val file = api.getFile(remoteFileId)
        val meta = ResolvedMeta(file.id, file.name, file.size)
        resolvedByRemoteId[remoteFileId] = meta
        resolvedByIntId[remoteFileId.hashCode()] = meta
        return meta
    }

    companion object {
        const val DARKEDRIVE_CHAT_ID = 1L
    }
}
