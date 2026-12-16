package com.darkero.darkedrivebackup

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class RemoteFile(
    val id: String,
    val name: String,
    val kind: String,
    val size: Long,
)

data class LocalPhoto(
    val id: Long,
    val name: String,
    val bucket: String,
    val dateModifiedSec: Long,
) {
    val key: String get() = "${id}_$dateModifiedSec"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var apiKey by remember { mutableStateOf(prefs.apiKey) }
                var username by remember { mutableStateOf(prefs.username) }
                var serverUrl by remember { mutableStateOf(prefs.serverUrl) }

                if (apiKey.isBlank()) {
                    TelegramLoginScreen(
                        serverUrl = serverUrl,
                        onLoggedIn = { key, user, activeUrl ->
                            prefs.serverUrl = activeUrl
                            prefs.apiKey = key
                            prefs.username = user
                            serverUrl = activeUrl
                            apiKey = key
                            username = user
                        },
                    )
                } else {
                    MainApp(
                        prefs = prefs,
                        username = username,
                        onLogout = {
                            prefs.logout()
                            apiKey = ""
                            username = ""
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp(
    prefs: Prefs,
    username: String,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var serverUrl by remember { mutableStateOf(prefs.serverUrl) }
    var targetFolder by remember { mutableStateOf(prefs.targetFolder) }
    var autoBackup by remember { mutableStateOf(prefs.autoBackup) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var selectedBuckets by remember { mutableStateOf(prefs.selectedBuckets) }
    var statusText by remember { mutableStateOf(prefs.lastStatus) }

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

    var hasPermissions by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            },
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        hasPermissions = result.values.all { it }
    }

    fun scheduleAuto(enable: Boolean) {
        prefs.serverUrl = serverUrl
        prefs.targetFolder = targetFolder
        prefs.wifiOnly = wifiOnly
        prefs.autoBackup = enable
        prefs.selectedBuckets = selectedBuckets

        val wm = WorkManager.getInstance(context)
        if (enable) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val work = PeriodicWorkRequestBuilder<PhotoBackupWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork("darkedrive_auto_backup", ExistingPeriodicWorkPolicy.UPDATE, work)
            statusText = "Auto-backup aktif (tiap 15 menit)."
        } else {
            wm.cancelUniqueWork("darkedrive_auto_backup")
            statusText = "Auto-backup dimatikan."
        }
        prefs.lastStatus = statusText
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (tab) {
                            0 -> "DarkeDrive Photos"
                            1 -> "DarkeDrive Files"
                            else -> "Pengaturan"
                        },
                    )
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("Photos") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("Drive") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        when (tab) {
            0 -> PhotosTab(
                prefs = prefs,
                username = username,
                hasPermissions = hasPermissions,
                selectedBuckets = selectedBuckets,
                statusText = statusText,
                onRequestPermissions = { permissionLauncher.launch(requiredPermissions) },
                onToggleBucket = { bucket ->
                    selectedBuckets = if (bucket in selectedBuckets) selectedBuckets - bucket else selectedBuckets + bucket
                    prefs.selectedBuckets = selectedBuckets
                },
                onBackupNow = {
                    prefs.targetFolder = targetFolder
                    prefs.selectedBuckets = selectedBuckets
                    val work = OneTimeWorkRequestBuilder<PhotoBackupWorker>().build()
                    WorkManager.getInstance(context).enqueueUniqueWork(
                        "darkedrive_manual_backup",
                        ExistingWorkPolicy.KEEP,
                        work,
                    )
                    statusText = "Backup berjalan di background (cek notifikasi)..."
                    prefs.lastStatus = statusText
                },
                modifier = Modifier.padding(padding),
            )

            1 -> DriveTab(prefs = prefs, modifier = Modifier.padding(padding))

            2 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Akun terhubung: @$username", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("Server URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = targetFolder,
                        onValueChange = { targetFolder = it; prefs.targetFolder = it },
                        label = { Text("Folder Tujuan Backup") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Backup hanya lewat Wi-Fi")
                        Switch(
                            checked = wifiOnly,
                            onCheckedChange = {
                                wifiOnly = it
                                if (autoBackup) scheduleAuto(true) else prefs.wifiOnly = it
                            },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Auto-Backup Otomatis (15 mnt)")
                        Switch(
                            checked = autoBackup,
                            onCheckedChange = {
                                autoBackup = it
                                scheduleAuto(it)
                            },
                        )
                    }
                    Button(
                        onClick = {
                            prefs.serverUrl = serverUrl
                            Toast.makeText(context, "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Simpan Server URL")
                    }
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(prefs.serverUrl)))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Buka DarkeDrive Web")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onLogout,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Logout / Ganti Akun")
                    }
                }
            }
        }
    }
}

@Composable
fun PhotosTab(
    prefs: Prefs,
    username: String,
    hasPermissions: Boolean,
    selectedBuckets: Set<String>,
    statusText: String,
    onRequestPermissions: () -> Unit,
    onToggleBucket: (String) -> Unit,
    onBackupNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf<List<LocalPhoto>>(emptyList()) }
    var buckets by remember { mutableStateOf<List<String>>(emptyList()) }
    var previewPhoto by remember { mutableStateOf<LocalPhoto?>(null) }

    LaunchedEffect(hasPermissions) {
        if (hasPermissions) {
            val loaded = withContext(Dispatchers.IO) { loadLocalPhotos(context) }
            photos = loaded
            buckets = loaded.map { it.bucket }.filter { it.isNotBlank() }.distinct().sorted()
        }
    }

    val filteredPhotos = remember(photos, selectedBuckets) {
        if (selectedBuckets.isEmpty()) photos else photos.filter { it.bucket in selectedBuckets }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("@$username · ${prefs.uploadedCount()} ter-backup", style = MaterialTheme.typography.titleSmall)
                    Text(statusText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (hasPermissions) {
                    Button(onClick = onBackupNow) {
                        Text("Backup")
                    }
                } else {
                    Button(onClick = onRequestPermissions) {
                        Text("Izinkan")
                    }
                }
            }
        }

        if (buckets.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(buckets) { bucket ->
                    FilterChip(
                        selected = bucket in selectedBuckets,
                        onClick = { onToggleBucket(bucket) },
                        label = { Text(bucket) },
                    )
                }
            }
        }

        if (!hasPermissions) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Tekan 'Izinkan' di atas untuk melihat & backup foto.")
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filteredPhotos, key = { it.id }) { photo ->
                    PhotoGridCell(
                        photo = photo,
                        backedUp = prefs.isUploaded(photo.key),
                        onClick = { previewPhoto = photo },
                    )
                }
            }
        }
    }

    previewPhoto?.let { photo ->
        ZoomablePhotoDialog(
            photo = photo,
            backedUp = prefs.isUploaded(photo.key),
            onDismiss = { previewPhoto = null },
        )
    }
}

@Composable
fun PhotoGridCell(photo: LocalPhoto, backedUp: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    var thumb by remember(photo.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(photo.id) {
        thumb = withContext(Dispatchers.IO) {
            runCatching {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(uri, Size(280, 280), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Thumbnails.getThumbnail(
                        context.contentResolver,
                        photo.id,
                        MediaStore.Images.Thumbnails.MINI_KIND,
                        null,
                    )
                }
            }.getOrNull()
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF1F1F1F))
            .clickable(onClick = onClick),
    ) {
        thumb?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = photo.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (backedUp) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "Backed up",
                tint = Color(0xFF4ADE80),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            )
        }
    }
}

@Composable
fun ZoomablePhotoDialog(
    photo: LocalPhoto,
    backedUp: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    LaunchedEffect(photo.id) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id)
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        if (nextScale > 1f) {
                            offsetX += pan.x
                            offsetY += pan.y
                        } else {
                            offsetX = 0f
                            offsetY = 0f
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1f) {
                                scale = 1f
                                offsetX = 0f
                                offsetY = 0f
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                },
        ) {
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = photo.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY,
                        ),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(photo.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (backedUp) "Sudah ter-backup" else "Belum ter-backup",
                        color = if (backedUp) Color(0xFF4ADE80) else Color.LightGray,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Tutup", tint = Color.White)
                }
            }
        }
    }
}

@Composable
fun DriveTab(prefs: Prefs, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { OkHttpClient() }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var currentParentId by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var shareTarget by remember { mutableStateOf<RemoteFile?>(null) }
    var customSlug by remember { mutableStateOf("") }

    fun load(parentId: String?) {
        scope.launch {
            loading = true
            files = withContext(Dispatchers.IO) {
                runCatching {
                    val q = if (parentId != null) "?limit=200&parentId=$parentId" else "?limit=200"
                    val req = Request.Builder()
                        .url("${prefs.serverUrl}/api/v1/files$q")
                        .header("X-Api-Key", prefs.apiKey)
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("items")
                        buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val o = arr.getJSONObject(i)
                                    add(
                                        RemoteFile(
                                            id = o.getString("id"),
                                            name = o.getString("name"),
                                            kind = o.getString("kind"),
                                            size = o.optLong("size", 0),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }.getOrDefault(emptyList())
            }
            loading = false
        }
    }

    LaunchedEffect(currentParentId) { load(currentParentId) }

    val filtered = remember(files, search) {
        if (search.isBlank()) files else files.filter { it.name.contains(search, ignoreCase = true) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Telusuri di DarkeDrive") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { load(currentParentId) }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh")
            }
        }

        if (currentParentId != null) {
            TextButton(
                onClick = { currentParentId = null },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("← Kembali ke Root") }
        }

        if (loading) {
            Text("Memuat...", modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(if (item.kind == "folder") "Folder" else "${item.size / 1024} KB")
                        },
                        leadingContent = {
                            Icon(
                                if (item.kind == "folder") Icons.Default.List else Icons.Default.Share,
                                contentDescription = null,
                            )
                        },
                        trailingContent = {
                            if (item.kind == "file") {
                                IconButton(onClick = { shareTarget = item; customSlug = "" }) {
                                    Icon(Icons.Default.Share, contentDescription = "Share")
                                }
                            }
                        },
                        modifier = Modifier.clickable {
                            if (item.kind == "folder") {
                                currentParentId = item.id
                            } else {
                                shareTarget = item
                                customSlug = ""
                            }
                        },
                    )
                }
            }
        }
    }

    shareTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { shareTarget = null },
            title = { Text("Share ${file.name}") },
            text = {
                OutlinedTextField(
                    value = customSlug,
                    onValueChange = { customSlug = it },
                    label = { Text("Custom link (opsional)") },
                    placeholder = { Text("misal: foto-liburan") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    val slug = customSlug.trim()
                    shareTarget = null
                    scope.launch {
                        val url = withContext(Dispatchers.IO) {
                            runCatching {
                                val builder = Request.Builder()
                                    .url("${prefs.serverUrl}/api/v1/files/${file.id}/shares")
                                    .header("X-Api-Key", prefs.apiKey)
                                    .header("Idempotency-Key", UUID.randomUUID().toString())
                                    .post("""{"permission":"read"}""".toRequestBody("application/json".toMediaType()))
                                if (slug.isNotEmpty()) builder.header("X-Share-Slug", slug)
                                client.newCall(builder.build()).execute().use { resp ->
                                    if (!resp.isSuccessful) {
                                        null
                                    } else {
                                        val path = JSONObject(resp.body?.string() ?: "{}").getString("publicUrl")
                                        "${prefs.serverUrl}$path"
                                    }
                                }
                            }.getOrNull()
                        }
                        if (url != null) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("DarkeDrive Share", url))
                            Toast.makeText(context, "Link disalin: $url", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Gagal membuat share link", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Text("Buat Link")
                }
            },
            dismissButton = {
                TextButton(onClick = { shareTarget = null }) { Text("Batal") }
            },
        )
    }
}

private fun loadLocalPhotos(context: Context): List<LocalPhoto> {
    val result = mutableListOf<LocalPhoto>()
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED,
        ),
        null,
        null,
        "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
    )?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
        val bucketCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        val modCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
        while (c.moveToNext() && result.size < 300) {
            result.add(
                LocalPhoto(
                    id = c.getLong(idCol),
                    name = c.getString(nameCol) ?: "photo.jpg",
                    bucket = c.getString(bucketCol) ?: "",
                    dateModifiedSec = c.getLong(modCol),
                ),
            )
        }
    }
    return result
}
