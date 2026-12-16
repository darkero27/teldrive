package com.drdisagree.teledrive.data.remote.darkedrive

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.telegram.TelegramException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class DarkeDriveSession(
    val baseUrl: String = DEFAULT_BASE_URL,
    val apiKey: String = "",
    val userId: Long = 0L,
    val username: String = "",
    val displayName: String = "",
    val isPremium: Boolean = false
) {
    val isAuthenticated: Boolean get() = apiKey.isNotBlank()

    companion object {
        const val DEFAULT_BASE_URL = "https://drive.darukero.com"
        const val FALLBACK_BASE_URL = "http://160.187.143.115:8085"
    }
}

data class DarkeDriveRemoteFile(
    val id: String,
    val parentId: String?,
    val name: String,
    val kind: String,
    val size: Long,
    val mimeType: String,
    val category: String,
    val status: String,
    val createdAtMs: Long,
    val modifiedAtMs: Long,
    val encrypted: Boolean
)

data class DarkeDriveFilePage(
    val items: List<DarkeDriveRemoteFile>,
    val nextCursor: String?
)

data class DarkeDriveQrStart(
    val flowId: String,
    val qrUrl: String,
    val state: String
)

data class DarkeDrivePhoneStart(
    val flowId: String,
    val passwordRequired: Boolean
)

class DarkeDriveApiClient(
    private val storagePaths: AppStoragePaths
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val sessionFile: File
        get() = File(storagePaths.filesDir, "darkedrive_session.json")

    @Volatile
    private var cachedSession: DarkeDriveSession? = null

    fun currentSession(): DarkeDriveSession {
        cachedSession?.let { return it }
        val loaded = runCatching {
            if (sessionFile.exists()) {
                json.decodeFromString<DarkeDriveSession>(sessionFile.readText())
            } else {
                DarkeDriveSession()
            }
        }.getOrDefault(DarkeDriveSession())
        cachedSession = loaded
        return loaded
    }

    fun saveSession(session: DarkeDriveSession) {
        cachedSession = session
        sessionFile.parentFile?.mkdirs()
        sessionFile.writeText(json.encodeToString(session))
    }

    fun clearSession() {
        val baseUrl = currentSession().baseUrl
        saveSession(DarkeDriveSession(baseUrl = baseUrl))
    }

    suspend fun startPhoneAuth(phoneNumber: String): DarkeDrivePhoneStart = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("phoneNumber", phoneNumber.trim()) }.toString()
        val (code, text) = request("POST", "/api/v1/auth/telegram/start", body = body, idempotent = true)
        ensureSuccess(code, text)
        val obj = json.parseToJsonElement(text).jsonObject
        DarkeDrivePhoneStart(
            flowId = obj["flowId"]?.jsonPrimitive?.content.orEmpty(),
            passwordRequired = obj["passwordRequired"]?.jsonPrimitive?.booleanOrNull ?: false
        )
    }

    suspend fun verifyCode(flowId: String, otpCode: String): Boolean = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("flowId", flowId)
            put("code", otpCode.trim())
        }.toString()
        val (code, text) = request("POST", "/api/v1/auth/telegram/verify-code", body = body, idempotent = true)
        if (code == 202) return@withContext false
        ensureSuccess(code, text)
        val accessToken = json.parseToJsonElement(text).jsonObject["accessToken"]?.jsonPrimitive?.content.orEmpty()
        provisionWithBearer(accessToken)
        true
    }

    suspend fun verifyPassword(flowId: String, password: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("flowId", flowId)
            put("password", password)
        }.toString()
        val (code, text) = request("POST", "/api/v1/auth/telegram/verify-password", body = body, idempotent = true)
        ensureSuccess(code, text)
        val accessToken = json.parseToJsonElement(text).jsonObject["accessToken"]?.jsonPrimitive?.content.orEmpty()
        provisionWithBearer(accessToken)
    }

    suspend fun startQrAuth(): DarkeDriveQrStart = withContext(Dispatchers.IO) {
        val (code, text) = request("POST", "/api/v1/auth/telegram/qr/start", body = null, idempotent = true)
        ensureSuccess(code, text)
        val obj = json.parseToJsonElement(text).jsonObject
        DarkeDriveQrStart(
            flowId = obj["flowId"]?.jsonPrimitive?.content.orEmpty(),
            qrUrl = obj["qrUrl"]?.jsonPrimitive?.content.orEmpty(),
            state = obj["state"]?.jsonPrimitive?.content.orEmpty()
        )
    }

    suspend fun pollQrAuth(flowId: String): Pair<String, String> = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("flowId", flowId) }.toString()
        val (code, text) = request("POST", "/api/v1/auth/telegram/qr/poll", body = body, idempotent = true)
        if (code == 202) {
            val obj = json.parseToJsonElement(text).jsonObject
            return@withContext (obj["state"]?.jsonPrimitive?.content ?: "pending") to (obj["qrUrl"]?.jsonPrimitive?.content ?: "")
        }
        ensureSuccess(code, text)
        val accessToken = json.parseToJsonElement(text).jsonObject["accessToken"]?.jsonPrimitive?.content.orEmpty()
        provisionWithBearer(accessToken)
        "ready" to ""
    }

    private fun provisionWithBearer(accessToken: String) {
        val (meCode, meText) = request("GET", "/api/v1/me", bearerToken = accessToken)
        ensureSuccess(meCode, meText)
        val meObj = json.parseToJsonElement(meText).jsonObject
        val userId = meObj["userId"]?.jsonPrimitive?.longOrNull ?: 1L
        val username = meObj["username"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val displayName = meObj["displayName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isPremium = meObj["premium"]?.jsonPrimitive?.booleanOrNull ?: false

        val keyBody = buildJsonObject {
            put("name", "teledrive-${UUID.randomUUID().toString().take(6)}")
        }.toString()
        val (keyCode, keyText) = request(
            "POST",
            "/api/v1/api-keys",
            body = keyBody,
            bearerToken = accessToken,
            idempotent = true
        )
        ensureSuccess(keyCode, keyText)
        val secret = json.parseToJsonElement(keyText).jsonObject["secret"]?.jsonPrimitive?.content.orEmpty()

        saveSession(
            currentSession().copy(
                apiKey = secret,
                userId = userId,
                username = username,
                displayName = displayName,
                isPremium = isPremium
            )
        )
    }

    suspend fun getMe(): DarkeDriveSession = withContext(Dispatchers.IO) {
        val (code, text) = request("GET", "/api/v1/me")
        ensureSuccess(code, text)
        val meObj = json.parseToJsonElement(text).jsonObject
        val updated = currentSession().copy(
            userId = meObj["userId"]?.jsonPrimitive?.longOrNull ?: currentSession().userId,
            username = meObj["username"]?.jsonPrimitive?.contentOrNull ?: currentSession().username,
            displayName = meObj["displayName"]?.jsonPrimitive?.contentOrNull ?: currentSession().displayName,
            isPremium = meObj["premium"]?.jsonPrimitive?.booleanOrNull ?: currentSession().isPremium
        )
        saveSession(updated)
        updated
    }

    suspend fun listFiles(
        parentId: String? = null,
        cursor: String? = null,
        status: String = "active",
        limit: Int = 200
    ): DarkeDriveFilePage = withContext(Dispatchers.IO) {
        val params = buildList {
            add("limit=$limit")
            if (status.isNotBlank()) add("status=${encode(status)}")
            if (!parentId.isNullOrBlank()) add("parentId=${encode(parentId)}")
            if (!cursor.isNullOrBlank()) add("cursor=${encode(cursor)}")
        }.joinToString("&")
        val (code, text) = request("GET", "/api/v1/files?$params")
        ensureSuccess(code, text)
        val obj = json.parseToJsonElement(text).jsonObject
        val items = obj["items"]?.jsonArray?.map { parseRemoteFile(it.jsonObject) }.orEmpty()
        val next = obj["nextCursor"]?.jsonPrimitive?.contentOrNull
        DarkeDriveFilePage(items = items, nextCursor = next)
    }

    suspend fun getFile(fileId: String): DarkeDriveRemoteFile = withContext(Dispatchers.IO) {
        val (code, text) = request("GET", "/api/v1/files/${encode(fileId)}")
        ensureSuccess(code, text)
        parseRemoteFile(json.parseToJsonElement(text).jsonObject)
    }

    suspend fun createFolder(parentId: String?, name: String): DarkeDriveRemoteFile = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            if (!parentId.isNullOrBlank()) put("parentId", parentId)
            put("name", name)
            put("conflictPolicy", "fail")
        }.toString()
        val (code, text) = request("POST", "/api/v1/folders", body = body, idempotent = true)
        ensureSuccess(code, text)
        parseRemoteFile(json.parseToJsonElement(text).jsonObject)
    }

    suspend fun renameFile(fileId: String, newName: String): DarkeDriveRemoteFile = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("name", newName) }.toString()
        val (code, text) = request("PATCH", "/api/v1/files/${encode(fileId)}", body = body)
        ensureSuccess(code, text)
        parseRemoteFile(json.parseToJsonElement(text).jsonObject)
    }

    suspend fun moveFile(fileId: String, parentId: String?): DarkeDriveRemoteFile = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            if (!parentId.isNullOrBlank()) put("parentId", parentId)
            put("conflictPolicy", "fail")
        }.toString()
        val (code, text) = request("POST", "/api/v1/files/${encode(fileId)}/move", body = body, idempotent = true)
        ensureSuccess(code, text)
        parseRemoteFile(json.parseToJsonElement(text).jsonObject)
    }

    suspend fun copyFile(fileId: String, parentId: String?, newName: String? = null): DarkeDriveRemoteFile =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                if (!parentId.isNullOrBlank()) put("parentId", parentId)
                if (!newName.isNullOrBlank()) put("name", newName)
                put("conflictPolicy", "rename")
            }.toString()
            val (code, text) = request("POST", "/api/v1/files/${encode(fileId)}/copy", body = body, idempotent = true)
            ensureSuccess(code, text)
            parseRemoteFile(json.parseToJsonElement(text).jsonObject)
        }

    suspend fun trashFiles(ids: List<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val body = buildJsonObject {
            put("ids", JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        }.toString()
        val (code, text) = request("POST", "/api/v1/files/bulk/trash", body = body, idempotent = true)
        ensureSuccess(code, text)
    }

    suspend fun restoreFile(fileId: String) = withContext(Dispatchers.IO) {
        val (code, text) = request("POST", "/api/v1/files/${encode(fileId)}/restore", body = "{}", idempotent = true)
        ensureSuccess(code, text)
    }

    suspend fun purgeFile(fileId: String) = withContext(Dispatchers.IO) {
        val (code, text) = request("DELETE", "/api/v1/files/${encode(fileId)}/purge")
        ensureSuccess(code, text)
    }

    suspend fun createShareLink(fileId: String, customSlug: String? = null): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("permission", "read") }.toString()
        val extra = if (!customSlug.isNullOrBlank()) mapOf("X-Share-Slug" to customSlug.trim()) else emptyMap()
        val (code, text) = request(
            "POST",
            "/api/v1/files/${encode(fileId)}/shares",
            body = body,
            idempotent = true,
            extraHeaders = extra
        )
        ensureSuccess(code, text)
        val path = json.parseToJsonElement(text).jsonObject["publicUrl"]?.jsonPrimitive?.content.orEmpty()
        "${currentSession().baseUrl}$path"
    }

    suspend fun uploadLocalFile(
        parentId: String?,
        file: File,
        fileName: String,
        mimeType: String,
        onProgress: (Long, Long) -> Unit
    ): DarkeDriveRemoteFile = withContext(Dispatchers.IO) {
        val size = file.length()
        val modTime = Instant.ofEpochMilli(file.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()).toString()
        val createBody = buildJsonObject {
            if (!parentId.isNullOrBlank()) put("parentId", parentId)
            put("name", fileName)
            put("size", size)
            put("mimeType", mimeType)
            put("modTime", modTime)
            put("encryption", false)
            put("conflictPolicy", "rename")
        }.toString()
        val (createCode, createText) = request(
            "POST",
            "/api/v1/uploads",
            body = createBody,
            idempotent = true,
            overrideBaseUrl = uploadBaseUrl()
        )
        ensureSuccess(createCode, createText)
        val uploadObj = json.parseToJsonElement(createText).jsonObject
        val uploadId = uploadObj["id"]?.jsonPrimitive?.content.orEmpty()
        val partSize = uploadObj["partSize"]?.jsonPrimitive?.longOrNull ?: (64L * 1024L * 1024L)

        var offset = 0L
        var partNo = 1
        while (offset < size || (size == 0L && partNo == 1)) {
            val chunkLen = minOf(partSize, size - offset)
            putPart(uploadId, partNo, file, offset, chunkLen) { sentInPart ->
                onProgress(offset + sentInPart, size)
            }
            offset += chunkLen
            partNo++
            if (size == 0L) break
        }

        val (compCode, compText) = request(
            "POST",
            "/api/v1/uploads/${encode(uploadId)}/complete",
            body = null,
            idempotent = true,
            overrideBaseUrl = uploadBaseUrl()
        )
        ensureSuccess(compCode, compText)
        parseRemoteFile(json.parseToJsonElement(compText).jsonObject)
    }

    suspend fun readContentRange(fileId: String, fileName: String, offset: Long, count: Long): ByteArray =
        withContext(Dispatchers.IO) {
            if (count <= 0) return@withContext ByteArray(0)
            val end = offset + count - 1
            val url = URL("${currentSession().baseUrl}/api/v1/files/${encode(fileId)}/content/${encode(fileName)}")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("X-Api-Key", currentSession().apiKey)
                setRequestProperty("Range", "bytes=$offset-$end")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                    throw TelegramException(code, err.ifBlank { "HTTP $code" })
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

    suspend fun downloadFile(
        fileId: String,
        fileName: String,
        destFile: File,
        onProgress: (Long, Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val url = URL("${currentSession().baseUrl}/api/v1/files/${encode(fileId)}/content/${encode(fileName)}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 120_000
            setRequestProperty("X-Api-Key", currentSession().apiKey)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw TelegramException(code, err.ifBlank { "HTTP $code" })
            }
            val total = conn.contentLengthLong
            destFile.parentFile?.mkdirs()
            var copied = 0L
            conn.inputStream.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        copied += read
                        onProgress(copied, total)
                    }
                }
            }
            copied
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchThumbnail(fileId: String, fileName: String, width: Int = 280): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("${currentSession().baseUrl}/api/v1/files/${encode(fileId)}/content/${encode(fileName)}?w=$width&q=80")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("X-Api-Key", currentSession().apiKey)
                }
                try {
                    if (conn.responseCode !in 200..299) return@runCatching null
                    conn.inputStream.use { it.readBytes() }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }

    private fun uploadBaseUrl(): String {
        val current = currentSession().baseUrl
        return if (current == DarkeDriveSession.DEFAULT_BASE_URL) {
            DarkeDriveSession.FALLBACK_BASE_URL
        } else {
            current
        }
    }

    private fun putPart(
        uploadId: String,
        partNo: Int,
        file: File,
        offset: Long,
        length: Long,
        onPartProgress: (Long) -> Unit
    ) {
        val url = URL("${uploadBaseUrl()}/api/v1/uploads/${encode(uploadId)}/parts/$partNo")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 300_000
            setFixedLengthStreamingMode(length)
            setRequestProperty("X-Api-Key", currentSession().apiKey)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            conn.outputStream.use { out ->
                FileInputStream(file).use { fis ->
                    if (offset > 0) fis.skip(offset)
                    val buf = ByteArray(64 * 1024)
                    var remaining = length
                    var sent = 0L
                    while (remaining > 0) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val read = fis.read(buf, 0, toRead)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        remaining -= read
                        sent += read
                        onPartProgress(sent)
                    }
                }
            }
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream?.bufferedReader()?.readText().orEmpty()
            } else {
                conn.errorStream?.bufferedReader()?.readText().orEmpty()
            }
            ensureSuccess(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        bearerToken: String? = null,
        idempotent: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
        overrideBaseUrl: String? = null
    ): Pair<Int, String> {
        val base = overrideBaseUrl ?: currentSession().baseUrl
        val url = URL("$base$path")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 60_000
            if (bearerToken != null) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            } else if (currentSession().apiKey.isNotBlank()) {
                setRequestProperty("X-Api-Key", currentSession().apiKey)
            }
            if (idempotent) {
                setRequestProperty("Idempotency-Key", UUID.randomUUID().toString())
            }
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            }
        }
        return try {
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream?.bufferedReader()?.readText().orEmpty()
            } else {
                conn.errorStream?.bufferedReader()?.readText().orEmpty()
            }
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun ensureSuccess(code: Int, text: String) {
        if (code in 200..299) return
        val msg = runCatching {
            val err = json.parseToJsonElement(text).jsonObject["error"]?.jsonObject
            err?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: text.ifBlank { "HTTP $code" }
        throw TelegramException(code, msg)
    }

    private fun parseRemoteFile(obj: JsonObject): DarkeDriveRemoteFile {
        val createdAt = obj["createdAt"]?.jsonPrimitive?.contentOrNull
            ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            ?: System.currentTimeMillis()
        val modifiedAt = obj["modTime"]?.jsonPrimitive?.contentOrNull
            ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            ?: createdAt
        return DarkeDriveRemoteFile(
            id = obj["id"]?.jsonPrimitive?.content.orEmpty(),
            parentId = obj["parentId"]?.jsonPrimitive?.contentOrNull,
            name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
            kind = obj["kind"]?.jsonPrimitive?.content ?: "file",
            size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            mimeType = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream",
            category = obj["category"]?.jsonPrimitive?.contentOrNull ?: "other",
            status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "active",
            createdAtMs = createdAt,
            modifiedAtMs = modifiedAt,
            encrypted = obj["encrypted"]?.jsonPrimitive?.booleanOrNull ?: false
        )
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
