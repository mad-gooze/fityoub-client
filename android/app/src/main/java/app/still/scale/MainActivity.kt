package app.still.scale

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.security.MessageDigest

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var scale: ScaleBluetooth
    private lateinit var google: GoogleHealth
    private var pendingHealth: JSONObject? = null
    private var googlePromptShown = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) scale.connect()
        else status("Allow Bluetooth to find the scale.", true)
    }

    private val googleSignIn = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == RESULT_OK) beginUpload()
        else finishHealth(false, "Google sign-in was cancelled.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scale = ScaleBluetooth(this)
        google = GoogleHealth(this, signingSha1())
        scale.onPacket = { bytes -> packet(bytes) }
        scale.onStatus = { text, failed -> status(text, failed) }
        scale.onDevice = { name ->
            val payload = JSONObject().put("name", name)
            web.evaluateJavascript("window.stillOnDevice&&window.stillOnDevice($payload)", null)
        }
        scale.onDisconnect = {
            web.evaluateJavascript("window.stillOnDisconnect&&window.stillOnDisconnect()", null)
        }
        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(0xFFD5E3E4.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Still")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host != "still.app") return null
                val path = url.path?.removePrefix("/")?.ifEmpty { "index.html" } ?: "index.html"
                if (path.contains("..")) return null
                val mime = when {
                    path.endsWith(".html") -> "text/html"
                    path.endsWith(".js") -> "text/javascript"
                    path.endsWith(".css") -> "text/css"
                    path.endsWith(".ttf") -> "font/ttf"
                    else -> "application/octet-stream"
                }
                return try {
                    WebResourceResponse(mime, "utf-8", assets.open("www/$path"))
                } catch (_: Exception) {
                    null
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript("window.stillNative=true;window.stillProvider='Google Health';", null)
            }
        }
        web.loadUrl("https://still.app/index.html")
    }

    @SuppressLint("MissingPermission")
    private fun connectScale() {
        val needed = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) scale.connect()
        else permissions.launch(missing.toTypedArray())
    }

    private fun beginUpload() {
        val body = pendingHealth ?: return
        google.authorize(
            onToken = { token, error ->
                if (token == null) {
                    finishHealth(false, error ?: "Google Health did not sign in.")
                } else Thread {
                    try {
                        val kg = body.optDouble("kg").takeIf { body.has("kg") && !body.isNull("kg") }
                        val heart = body.optInt("heart").takeIf { body.has("heart") && !body.isNull("heart") }
                        google.upload(token, kg, heart, body.getString("at"))
                        runOnUiThread { finishHealth(true, null) }
                    } catch (error: Exception) {
                        runOnUiThread { finishHealth(false, error.message ?: "Google Health did not save this.") }
                    }
                }.start()
            },
            onResolution = { sender ->
                if (googlePromptShown) {
                    finishHealth(false, "Google Health did not grant access.")
                } else {
                    googlePromptShown = true
                    googleSignIn.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                }
            },
        )
    }

    private fun finishHealth(ok: Boolean, error: String?) {
        val id = pendingHealth?.optString("id").orEmpty()
        val heartSent = pendingHealth?.let { it.has("heart") && !it.isNull("heart") } == true
        val result = JSONObject()
            .put("id", id)
            .put("ok", ok)
            .put("weightId", if (ok) "saved" else JSONObject.NULL)
            .put("heartId", if (ok && heartSent) "saved" else JSONObject.NULL)
            .put("error", error ?: "")
        web.evaluateJavascript("window.stillHealth&&window.stillHealth($result)", null)
        if (ok) pendingHealth = null
    }

    private fun packet(bytes: ByteArray) {
        val list = bytes.joinToString(prefix = "[", postfix = "]") { (it.toInt() and 0xff).toString() }
        web.evaluateJavascript("window.stillOnPacket&&window.stillOnPacket($list)", null)
    }

    private fun status(text: String, failed: Boolean) {
        val payload = JSONObject().put("text", text).put("failed", failed)
        web.evaluateJavascript("window.stillOnStatus&&window.stillOnStatus($payload)", null)
    }

    private inner class Bridge {
        @JavascriptInterface
        fun postMessage(json: String) {
            val body = JSONObject(json)
            when (body.optString("cmd")) {
                "connect" -> runOnUiThread { connectScale() }
                "write" -> runOnUiThread {
                    val data = body.getJSONArray("data")
                    val bytes = ByteArray(data.length()) { index -> data.getInt(index).toByte() }
                    scale.write(bytes)
                }
                "health" -> runOnUiThread {
                    googlePromptShown = false
                    pendingHealth = body
                    beginUpload()
                }
            }
        }
    }

    @Suppress("unused")
    private fun signingSha1(): String {
        val info = if (Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            return ""
        }
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return ""
        val digest = MessageDigest.getInstance("SHA-1").digest(cert.toByteArray())
        return digest.joinToString(":") { "%02X".format(it) }
    }
}
