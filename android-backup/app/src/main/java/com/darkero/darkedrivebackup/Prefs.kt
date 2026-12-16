package com.darkero.darkedrivebackup

import android.content.Context

class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("darkedrive_backup", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("server_url", "https://drive.darukero.com") ?: "https://drive.darukero.com"
        set(value) = prefs.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(value) = prefs.edit().putString("api_key", value.trim()).apply()

    var username: String
        get() = prefs.getString("username", "") ?: ""
        set(value) = prefs.edit().putString("username", value.trim()).apply()

    var targetFolder: String
        get() = prefs.getString("target_folder", "Android Photo Backup") ?: "Android Photo Backup"
        set(value) = prefs.edit().putString("target_folder", value.trim().ifEmpty { "Android Photo Backup" }).apply()

    var selectedBuckets: Set<String>
        get() = prefs.getStringSet("selected_buckets", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("selected_buckets", value).apply()

    var autoBackup: Boolean
        get() = prefs.getBoolean("auto_backup", false)
        set(value) = prefs.edit().putBoolean("auto_backup", value).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()

    var lastStatus: String
        get() = prefs.getString("last_status", "Belum pernah backup") ?: "Belum pernah backup"
        set(value) = prefs.edit().putString("last_status", value).apply()

    fun isUploaded(key: String): Boolean {
        val set = prefs.getStringSet("uploaded_keys", emptySet()) ?: emptySet()
        return key in set
    }

    fun markUploaded(key: String) {
        val current = prefs.getStringSet("uploaded_keys", emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(key)
        prefs.edit().putStringSet("uploaded_keys", current).apply()
    }

    fun uploadedCount(): Int =
        (prefs.getStringSet("uploaded_keys", emptySet()) ?: emptySet()).size

    fun logout() {
        prefs.edit().remove("api_key").remove("username").apply()
    }
}
