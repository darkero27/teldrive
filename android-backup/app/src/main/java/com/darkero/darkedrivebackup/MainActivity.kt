package com.darkero.darkedrivebackup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)

        setContent {
            MaterialTheme {
                val context = LocalContext.current
                var serverUrl by remember { mutableStateOf(prefs.serverUrl) }
                var apiKey by remember { mutableStateOf(prefs.apiKey) }
                var targetFolder by remember { mutableStateOf(prefs.targetFolder) }
                var autoBackup by remember { mutableStateOf(prefs.autoBackup) }
                var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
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

                fun saveAndSchedule(enableAuto: Boolean) {
                    prefs.serverUrl = serverUrl
                    prefs.apiKey = apiKey
                    prefs.targetFolder = targetFolder
                    prefs.wifiOnly = wifiOnly
                    prefs.autoBackup = enableAuto

                    val wm = WorkManager.getInstance(context)
                    if (enableAuto) {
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

                Scaffold { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("DarkeDrive Photo Backup", style = MaterialTheme.typography.headlineSmall)

                        if (!hasPermissions) {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Izin akses foto & notifikasi diperlukan untuk auto-backup.")
                                    Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                                        Text("Izinkan Akses Foto")
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            label = { Text("Server URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("API Key (dari Settings -> API keys)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = targetFolder,
                            onValueChange = { targetFolder = it },
                            label = { Text("Folder Tujuan di DarkeDrive") },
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
                                    if (autoBackup) saveAndSchedule(true) else prefs.wifiOnly = it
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
                                    saveAndSchedule(it)
                                },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    prefs.serverUrl = serverUrl
                                    prefs.apiKey = apiKey
                                    prefs.targetFolder = targetFolder
                                    prefs.wifiOnly = wifiOnly
                                    val work = OneTimeWorkRequestBuilder<PhotoBackupWorker>().build()
                                    WorkManager.getInstance(context).enqueueUniqueWork(
                                        "darkedrive_manual_backup",
                                        ExistingWorkPolicy.KEEP,
                                        work,
                                    )
                                    statusText = "Backup dimulai di background (cek notifikasi)..."
                                    prefs.lastStatus = statusText
                                },
                                enabled = hasPermissions && apiKey.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Backup Sekarang")
                            }

                            OutlinedButton(
                                onClick = {
                                    prefs.serverUrl = serverUrl
                                    prefs.apiKey = apiKey
                                    prefs.targetFolder = targetFolder
                                    prefs.wifiOnly = wifiOnly
                                    statusText = "Pengaturan disimpan."
                                },
                            ) {
                                Text("Simpan")
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("Status", style = MaterialTheme.typography.titleSmall)
                                Text(statusText)
                                Text("Foto ter-backup: ${prefs.uploadedCount()}")
                            }
                        }
                    }
                }
            }
        }
    }
}
