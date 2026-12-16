package com.darkero.darkedrivebackup

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
    onLoggedIn: (apiKey: String, username: String, activeServerUrl: String) -> Unit,
) {
    var activeUrl by remember { mutableStateOf(serverUrl) }
    var manualMode by remember { mutableStateOf(false) }
    var manualKey by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Login akun Telegram kamu ($activeUrl):") }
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
                    if (!manualMode) {
                        TextButton(onClick = { webViewRef?.reload() }) {
                            Text("Reload")
                        }
                    }
                    TextButton(onClick = { manualMode = !manualMode }) {
                        Text(if (manualMode) "Login Web" else "API Key")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = activeUrl == "https://drive.darukero.com",
                    onClick = {
                        activeUrl = "https://drive.darukero.com"
                        status = "Memuat $activeUrl..."
                        webViewRef?.loadUrl(activeUrl)
                    },
                    label = { Text("drive.darukero.com") },
                )
                FilterChip(
                    selected = activeUrl == "http://160.187.143.115:8085",
                    onClick = {
                        activeUrl = "http://160.187.143.115:8085"
                        status = "Memuat $activeUrl..."
                        webViewRef?.loadUrl(activeUrl)
                    },
                    label = { Text("IP Langsung") },
                )
            }

            if (manualMode) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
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
                        onClick = {
                            if (manualKey.isNotBlank()) onLoggedIn(manualKey.trim(), "darkerooo", activeUrl)
                        },
                        enabled = manualKey.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Hubungkan")
                    }
                }
            } else {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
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
                                                onLoggedIn(secret, username, activeUrl)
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
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val url = request?.url ?: return false
                                    if (url.scheme == "tg" || url.scheme == "https" && url.host == "t.me") {
                                        runCatching {
                                            ctx.startActivity(
                                                android.content.Intent(android.content.Intent.ACTION_VIEW, url),
                                            )
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    scheduleCheck(view)
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        status = "Gagal buka ${request.url}: ${error?.description}. Coba klik chip 'IP Langsung' di atas."
                                    }
                                }
                            }
                            loadUrl(activeUrl)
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
