package com.darkero.darkedrivebackup

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
                        onLoggedIn = { key, user ->
                            prefs.apiKey = key
                            prefs.username = user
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    var buckets by remember { mutableStateOf<List<String>>(emptyList()) }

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

    LaunchedEffect(hasPermissions) {
        if (hasPermissions) {
            buckets = withContext(Dispatchers.IO) { loadPhotoBuckets(context) }
        }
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
            statusText = "Auto-backup aktif (cek foto baru tiap 15 menit)."
        } else {
            wm.cancelUniqueWork("darkedrive_auto_backup")
            statusText = "Auto-backup dimatikan."
        }
        prefs.lastStatus = statusText
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DarkeDrive") },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                    label = { Text("Backup") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                    label = { Text("Files") },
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
            0 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Akun: @$username", style = MaterialTheme.typography.titleMedium)
                            Text("Foto ter-backup: ${prefs.uploadedCount()}")
                            Text(statusText, style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    if (!hasPermissions) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Izinkan akses foto (pilih Izinkan Semua) agar auto-backup berjalan.")
                                Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                                    Text("Izinkan Akses Foto")
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = targetFolder,
                        onValueChange = { targetFolder = it; prefs.targetFolder = it },
                        label = { Text("Folder Tujuan di DarkeDrive") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (buckets.isNotEmpty()) {
                        Text("Folder Foto HP (kosong = semua foto):", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            buckets.forEach { bucket ->
                                val selected = bucket in selectedBuckets
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        selectedBuckets = if (selected) selectedBuckets - bucket else selectedBuckets + bucket
                                        prefs.selectedBuckets = selectedBuckets
                                    },
                                    label = { Text(bucket) },
                                )
                            }
                        }
                    }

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
                        Text("Auto-Backup Otomatis")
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
                        enabled = hasPermissions,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Backup Sekarang")
                    }
                }
            }

            1 -> FilesTab(prefs = prefs, modifier = Modifier.padding(padding))

            2 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("Server URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            prefs.serverUrl = serverUrl
                            Toast.makeText(context, "Server URL disimpan", Toast.LENGTH_SHORT).show()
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
                        Text("Buka DarkeDrive di Browser")
                    }
                    Spacer(Modifier.height(12.dp))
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
fun FilesTab(prefs: Prefs, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { OkHttpClient() }
    var files by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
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

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (currentParentId != null) {
                TextButton(onClick = { currentParentId = null }) { Text("← Kembali ke Root") }
            } else {
                Text("File di DarkeDrive", style = MaterialTheme.typography.titleSmall)
            }
            IconButton(onClick = { load(currentParentId) }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh")
            }
        }

        if (loading) {
            Text("Memuat...", modifier = Modifier.padding(16.dp))
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(files, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.name) },
                        supportingContent = {
                            Text(if (item.kind == "folder") "Folder" else "${item.size / 1024} KB")
                        },
                        leadingContent = {
                            Icon(
                                if (item.kind == "folder") Icons.Default.Folder else Icons.Default.InsertDriveFile,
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

private fun loadPhotoBuckets(context: Context): List<String> {
    val set = linkedSetOf<String>()
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Images.Media.BUCKET_DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { c ->
        val col = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        while (c.moveToNext()) {
            val name = c.getString(col)
            if (!name.isNullOrBlank()) set.add(name)
        }
    }
    return set.toList().sorted()
}
