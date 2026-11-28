package app.still.scale

import android.app.Activity
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId

class GoogleHealth(private val activity: Activity, private val sha1: String) {
    fun authorize(onToken: (String?, String?) -> Unit, onResolution: (IntentSender) -> Unit) {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .build()
        Identity.getAuthorizationClient(activity)
            .authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution() && result.pendingIntent != null) {
                    onResolution(result.pendingIntent!!.intentSender)
                } else if (!result.accessToken.isNullOrBlank()) {
                    onToken(result.accessToken, null)
                } else {
                    onToken(null, consentHint())
                }
            }
            .addOnFailureListener { error ->
                onToken(null, error.localizedMessage ?: "Google sign-in failed.")
            }
    }

    fun upload(token: String, kg: Double?, heart: Int?, at: String) {
        if (kg != null) post(token, "weight", weightBody(kg, at))
        if (heart != null) post(token, "heart-rate", heartBody(heart, at))
    }

    private fun weightBody(kg: Double, at: String): JSONObject {
        val grams = Math.round(kg * 1000.0)
        return JSONObject().put(
            "weight",
            JSONObject()
                .put("sampleTime", sampleTime(at))
                .put("weightGrams", grams)
                .put("notes", "Still scale"),
        )
    }

    private fun heartBody(heart: Int, at: String): JSONObject {
        return JSONObject().put(
            "heartRate",
            JSONObject()
                .put("sampleTime", sampleTime(at))
                .put("beatsPerMinute", heart.toString())
                .put(
                    "metadata",
                    JSONObject().put("motionContext", "SEDENTARY").put("sensorLocation", "FOOT"),
                ),
        )
    }

    private fun sampleTime(iso: String): JSONObject {
        val instant = Instant.parse(iso)
        val seconds = ZoneId.systemDefault().rules.getOffset(instant).totalSeconds
        return JSONObject()
            .put("physicalTime", instant.toString())
            .put("utcOffset", "${seconds}s")
    }

    private fun post(token: String, type: String, body: JSONObject) {
        var current = request("POST", "https://health.googleapis.com/v4/users/me/dataTypes/$type/dataPoints", token, body)
        var tries = 0
        while (current.optBoolean("done", true).not() && current.optString("name").startsWith("operations/") && tries < 5) {
            Thread.sleep(400)
            current = request("GET", "https://health.googleapis.com/v4/${current.getString("name")}", token, null)
            tries += 1
        }
        if (current.has("error")) {
            throw IllegalStateException(current.getJSONObject("error").optString("message", "Google Health did not save this."))
        }
    }

    private fun request(method: String, url: String, token: String, body: JSONObject?): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        connection.connectTimeout = 20000
        connection.readTimeout = 20000
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()
            ?.readText()
            .orEmpty()
        if (code !in 200..299) {
            val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
            throw IllegalStateException(message ?: "Google Health refused the reading ($code). ${consentHint()}")
        }
        if (text.isBlank()) return JSONObject()
        return JSONObject(text)
    }

    private fun consentHint(): String {
        return "In Google Cloud, enable the Google Health API, add the health metrics write scope, add your account as a test user, and create an Android OAuth client for app.still.scale with SHA-1 $sha1."
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.writeonly"
    }
}
