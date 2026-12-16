package com.darkero.darkedrivebackup

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TelegramLoginScreen(
    serverUrl: String,
    onLoggedIn: (apiKey: String, username: String) -> Unit,
) {
    var manualMode by remember { mutableStateOf(false) }
    var manualKey by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Login menggunakan akun Telegram kamu di bawah ini:") }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var stopped by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { stopped = true }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Login DarkeDrive") },
                actions = {
                    TextButton(onClick = { manualMode = !manualMode }) {
                        Text(if (manualMode) "Login Telegram" else "Pakai API Key")
                    }
                },
            )
        },
    ) { padding ->
        if (manualMode) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Masukkan API Key dari DarkeDrive → Settings → API keys:")
                OutlinedTextField(
                    value = manualKey,
                    onValueChange = { manualKey = it },
                    label = { Text("API Key (tdk_...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { if (manualKey.isNotBlank()) onLoggedIn(manualKey.trim(), "user") },
                    enabled = manualKey.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Hubungkan")
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        CookieManager.getInstance().setAcceptCookie(true)
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            addJavascriptInterface(
                                AuthBridge(
                                    onSuccess = { secret, username ->
                                        mainHandler.post {
                                            if (!stopped) {
                                                stopped = true
                                                onLoggedIn(secret, username)
                                            }
                                        }
                                    },
                                    onError = { msg ->
                                        mainHandler.post { status = msg }
                                    },
                                ),
                                "AndroidBridge",
                            )
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    scheduleCheck(view)
                                }
                            }
                            loadUrl(serverUrl)
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }

    DisposableEffect(webViewRef) {
        val runnable = object : Runnable {
            override fun run() {
                if (!stopped) {
                    checkWebViewSession(webViewRef)
                    mainHandler.postDelayed(this, 2000)
                }
            }
        }
        mainHandler.postDelayed(runnable, 2000)
        onDispose { mainHandler.removeCallbacks(runnable) }
    }
}

private fun checkWebViewSession(view: WebView?) {
    view ?: return
    val js = """
        (async () => {
          if (window.__darkeProvisioning) return;
          try {
            const me = await fetch('/api/v1/me', { credentials: 'include' });
            if (!me.ok) return;
            window.__darkeProvisioning = true;
            const meData = await me.json();
            const username = meData.username || meData.displayName || 'user';
            const keyName = 'android-' + Math.random().toString(36).slice(2, 7);
            const resp = await fetch('/api/v1/api-keys', {
              method: 'POST',
              credentials: 'include',
              headers: {
                'Content-Type': 'application/json',
                'Idempotency-Key': (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()))
              },
              body: JSON.stringify({ name: keyName })
            });
            if (!resp.ok) {
              window.__darkeProvisioning = false;
              AndroidBridge.onAuthError('Login berhasil, gagal membuat API key: HTTP ' + resp.status);
              return;
            }
            const created = await resp.json();
            AndroidBridge.onAuthSuccess(created.secret, username);
          } catch (e) {
            window.__darkeProvisioning = false;
          }
        })();
    """.trimIndent()
    view.evaluateJavascript(js, null)
}

private class AuthBridge(
    private val onSuccess: (String, String) -> Unit,
    private val onError: (String) -> Unit,
) {
    @JavascriptInterface
    fun onAuthSuccess(secret: String, username: String) = onSuccess(secret, username)

    @JavascriptInterface
    fun onAuthError(msg: String) = onError(msg)
}

private fun scheduleCheck(view: WebView?) {
    checkWebViewSession(view)
}
