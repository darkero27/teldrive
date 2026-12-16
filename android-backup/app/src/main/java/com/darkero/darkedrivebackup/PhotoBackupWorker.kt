package com.darkero.darkedrivebackup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

class PhotoBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        val baseUrl = prefs.serverUrl.trimEnd('/')
        val apiKey = prefs.apiKey.trim()
        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            prefs.lastStatus = "Silakan login Telegram terlebih dahulu."
            return Result.failure()
        }

        ensureChannel()
        setForeground(createForegroundInfo("Memeriksa foto baru...", 0, 0))

        return try {
            val folderId = ensureFolder(baseUrl, apiKey, prefs.targetFolder)
            val pending = queryPendingPhotos(prefs)
            if (pending.isEmpty()) {
                prefs.lastStatus = "Semua foto sudah ter-backup (${prefs.uploadedCount()} total)."
                return Result.success()
            }

            var successCount = 0
            pending.forEachIndexed { index, photo ->
                setForeground(createForegroundInfo("Upload ${index + 1}/${pending.size}: ${photo.name}", index + 1, pending.size))
                uploadPhoto(baseUrl, apiKey, folderId, photo)
                prefs.markUploaded(photo.key)
                successCount++
            }

            prefs.lastStatus = "Selesai: $successCount foto baru di-backup (total ${prefs.uploadedCount()})."
            Result.success()
        } catch (e: Exception) {
            prefs.lastStatus = "Error: ${e.message ?: "gagal terhubung ke server"}"
            Result.retry()
        }
    }

    private data class PhotoItem(
        val id: Long,
        val name: String,
        val size: Long,
        val mimeType: String,
        val dateModifiedSec: Long,
    ) {
        val key: String get() = "${id}_$dateModifiedSec"
    }

    private fun queryPendingPhotos(prefs: Prefs): List<PhotoItem> {
        val result = mutableListOf<PhotoItem>()
        val selectedBuckets = prefs.selectedBuckets
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        )
        applicationContext.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val bucket = cursor.getString(bucketCol) ?: ""
                if (selectedBuckets.isNotEmpty() && bucket !in selectedBuckets) continue
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "photo_$id.jpg"
                val size = cursor.getLong(sizeCol)
                val mime = cursor.getString(mimeCol) ?: "image/jpeg"
                val mod = cursor.getLong(modCol)
                if (size <= 0) continue
                val item = PhotoItem(id, name, size, mime, mod)
                if (!prefs.isUploaded(item.key)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    private fun ensureFolder(baseUrl: String, apiKey: String, folderName: String): String {
        val listReq = Request.Builder()
            .url("$baseUrl/api/v1/files?limit=200")
            .header("X-Api-Key", apiKey)
            .get()
            .build()
        client.newCall(listReq).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} saat cek folder")
            val json = JSONObject(resp.body?.string() ?: "{}")
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.getJSONObject(i)
                    if (obj.optString("kind") == "folder" && obj.optString("name") == folderName) {
                        return obj.getString("id")
                    }
                }
            }
        }

        val body = JSONObject()
            .put("name", folderName)
            .put("conflictPolicy", "ignore")
            .toString()
            .toRequestBody("application/json".toMediaType())

        val createReq = Request.Builder()
            .url("$baseUrl/api/v1/folders")
            .header("X-Api-Key", apiKey)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .post(body)
            .build()
        client.newCall(createReq).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} saat buat folder")
            val obj = JSONObject(resp.body?.string() ?: "{}")
            return obj.getString("id")
        }
    }

    private fun uploadPhoto(baseUrl: String, apiKey: String, folderId: String, photo: PhotoItem) {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val modTime = isoFormat.format(Date(photo.dateModifiedSec * 1000L))

        val createJson = JSONObject()
            .put("parentId", folderId)
            .put("name", photo.name)
            .put("size", photo.size)
            .put("mimeType", photo.mimeType)
            .put("modTime", modTime)
            .toString()
            .toRequestBody("application/json".toMediaType())

        val createReq = Request.Builder()
            .url("$baseUrl/api/v1/uploads")
            .header("X-Api-Key", apiKey)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .post(createJson)
            .build()

        val uploadId = client.newCall(createReq).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} createUpload (${photo.name})")
            JSONObject(resp.body?.string() ?: "{}").getString("id")
        }

        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
        val partBody = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = photo.size
            override fun writeTo(sink: BufferedSink) {
                applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                    sink.writeAll(input.source())
                } ?: error("Tidak bisa baca ${photo.name}")
            }
        }

        val putReq = Request.Builder()
            .url("$baseUrl/api/v1/uploads/$uploadId/parts/1")
            .header("X-Api-Key", apiKey)
            .put(partBody)
            .build()
        client.newCall(putReq).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} putPart (${photo.name})")
        }

        val completeReq = Request.Builder()
            .url("$baseUrl/api/v1/uploads/$uploadId/complete")
            .header("X-Api-Key", apiKey)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .post("".toRequestBody(null))
            .build()
        client.newCall(completeReq).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} completeUpload (${photo.name})")
        }
    }

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "DarkeDrive Backup", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun createForegroundInfo(text: String, progress: Int, max: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("DarkeDrive Photo Backup")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setProgress(max, progress, max == 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "darkedrive_backup"
        private const val NOTIF_ID = 1001
    }
}
