package com.darkero.darkedrivebackup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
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

@Composable
fun TelegramLoginScreen(
    serverUrl: String,
    onLoggedIn: (apiKey: String, username: String, activeServerUrl: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val client = remember {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    var activeUrl by remember { mutableStateOf(serverUrl) }
    var step by remember { mutableIntStateOf(0) } // 0 = phone, 1 = code, 2 = 2FA password
    var phone by remember { mutableStateOf("+62") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var flowId by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun provisionApiKey(accessToken: String): Pair<String, String> {
        val meReq = Request.Builder()
            .url("$activeUrl/api/v1/me")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val username = client.newCall(meReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Gagal ambil profil (HTTP ${resp.code})")
            val j = JSONObject(resp.body?.string() ?: "{}")
            j.optString("username").ifBlank { j.optString("displayName", "user") }
        }

        val keyName = "android-${UUID.randomUUID().toString().take(5)}"
        val keyReq = Request.Builder()
            .url("$activeUrl/api/v1/api-keys")
            .header("Authorization", "Bearer $accessToken")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .post(JSONObject().put("name", keyName).toString().toRequestBody("application/json".toMediaType()))
            .build()
        val secret = client.newCall(keyReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Gagal buat API key (HTTP ${resp.code})")
            JSONObject(resp.body?.string() ?: "{}").getString("secret")
        }
        return secret to username
    }

    fun sendPhoneCode() {
        val normalized = phone.trim().let { if (it.startsWith("0")) "+62${it.drop(1)}" else it }
        phone = normalized
        scope.launch {
            loading = true
            errorMsg = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().put("phoneNumber", normalized).toString()
                    val req = Request.Builder()
                        .url("$activeUrl/api/v1/auth/telegram/start")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val text = resp.body?.string() ?: "{}"
                        if (!resp.isSuccessful) {
                            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                            error(msg ?: "HTTP ${resp.code}")
                        }
                        JSONObject(text).getString("flowId")
                    }
                }
            }
            loading = false
            result.onSuccess {
                flowId = it
                step = 1
            }.onFailure {
                errorMsg = it.message ?: "Gagal mengirim kode"
            }
        }
    }

    fun verifyCode() {
        scope.launch {
            loading = true
            errorMsg = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject()
                        .put("flowId", flowId)
                        .put("code", code.trim())
                        .toString()
                    val req = Request.Builder()
                        .url("$activeUrl/api/v1/auth/telegram/verify-code")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val text = resp.body?.string() ?: "{}"
                        if (resp.code == 202) {
                            return@runCatching Triple(true, "", "")
                        }
                        if (!resp.isSuccessful) {
                            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                            error(msg ?: "Kode salah (HTTP ${resp.code})")
                        }
                        val token = JSONObject(text).getString("accessToken")
                        val (secret, user) = provisionApiKey(token)
                        Triple(false, secret, user)
                    }
                }
            }
            loading = false
            result.onSuccess { (needsPassword, secret, user) ->
                if (needsPassword) {
                    step = 2
                } else {
                    onLoggedIn(secret, user, activeUrl)
                }
            }.onFailure {
                errorMsg = it.message ?: "Verifikasi gagal"
            }
        }
    }

    fun verifyPassword() {
        scope.launch {
            loading = true
            errorMsg = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject()
                        .put("flowId", flowId)
                        .put("password", password)
                        .toString()
                    val req = Request.Builder()
                        .url("$activeUrl/api/v1/auth/telegram/verify-password")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val text = resp.body?.string() ?: "{}"
                        if (!resp.isSuccessful) {
                            val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                            error(msg ?: "Password salah (HTTP ${resp.code})")
                        }
                        val token = JSONObject(text).getString("accessToken")
                        provisionApiKey(token)
                    }
                }
            }
            loading = false
            result.onSuccess { (secret, user) ->
                onLoggedIn(secret, user, activeUrl)
            }.onFailure {
                errorMsg = it.message ?: "Verifikasi password gagal"
            }
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("DarkeDrive", style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(6.dp))
            Text(
                when (step) {
                    0 -> "Masuk dengan nomor Telegram kamu"
                    1 -> "Masukkan kode 5 digit dari chat Telegram"
                    else -> "Masukkan password 2FA Telegram"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))

            when (step) {
                0 -> {
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        label = { Text("Nomor HP Telegram (+62...)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { sendPhoneCode() },
                        enabled = !loading && phone.trim().length >= 8,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        if (loading) CircularProgressIndicator(strokeWidth = 2.dp) else Text("Kirim Kode OTP")
                    }
                }

                1 -> {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Kode OTP (5 digit)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { verifyCode() },
                        enabled = !loading && code.trim().length >= 4,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        if (loading) CircularProgressIndicator(strokeWidth = 2.dp) else Text("Verifikasi & Masuk")
                    }
                    TextButton(onClick = { step = 0; errorMsg = null }) {
                        Text("Ganti Nomor HP")
                    }
                }

                else -> {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password 2FA Telegram") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { verifyPassword() },
                        enabled = !loading && password.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        if (loading) CircularProgressIndicator(strokeWidth = 2.dp) else Text("Masuk")
                    }
                }
            }

            errorMsg?.let { msg ->
                Spacer(Modifier.height(16.dp))
                Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (activeUrl != "http://160.187.143.115:8085") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { activeUrl = "http://160.187.143.115:8085"; errorMsg = null }) {
                        Text("Coba Koneksi IP Langsung")
                    }
                }
            }
        }
    }
}
