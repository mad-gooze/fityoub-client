package com.madgooze.fityoub

import android.app.Activity
import android.content.IntentSender
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId

data class HealthAccount(
    val age: Int?,
    val heightCm: Int?,
    val lastWeightKg: Double?,
)

class GoogleHealth(private val activity: Activity, private val sha1: String) {
    fun authorize(onToken: (String?, String?) -> Unit, onResolution: (IntentSender) -> Unit) {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(SCOPES.map { Scope(it) })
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

    fun discard(token: String) {
        GoogleAuthUtil.clearToken(activity, token)
    }

    fun loadAccount(token: String): HealthAccount {
        val profile = getJson(token, "https://health.googleapis.com/v4/users/me/profile")
        val age = profile.optInt("age").takeIf { profile.has("age") && profile.optInt("age") in 1..120 }
        val heightMm = latestNumber(token, "height", "height") { point ->
            val height = point.optJSONObject("height") ?: return@latestNumber null
            val mm = height.optString("heightMillimeters").toDoubleOrNull() ?: return@latestNumber null
            val time = height.optJSONObject("sampleTime")?.optString("physicalTime").orEmpty()
            if (time.isEmpty()) null else time to mm
        }
        val weight = latestNumber(token, "weight", "weight") { point ->
            val body = point.optJSONObject("weight") ?: return@latestNumber null
            val grams = body.optDouble("weightGrams", Double.NaN)
            val time = body.optJSONObject("sampleTime")?.optString("physicalTime").orEmpty()
            if (grams.isNaN() || time.isEmpty()) null else time to grams / 1000.0
        }
        return HealthAccount(
            age = age,
            heightCm = heightMm?.let { (it / 10.0).toInt().takeIf { cm -> cm in 50..250 } },
            lastWeightKg = weight,
        )
    }

    fun upload(
        token: String,
        kg: Double,
        fatPercent: Double?,
        musclePercent: Double?,
        waterPercent: Double?,
        at: String,
    ) {
        val notes = buildList {
            if (fatPercent != null && fatPercent in 0.0..100.0) {
                add("Lean body mass ${"%.1f".format(kg * (1 - fatPercent / 100.0))} kg")
            }
            if (musclePercent != null) add("Muscle ${percent(musclePercent)}")
            if (waterPercent != null) add("Water ${percent(waterPercent)}")
        }.joinToString(". ").ifBlank { "Fityoub Scale" }
        post(token, "weight", weightBody(kg, at, notes))
        if (fatPercent != null && fatPercent in 0.0..100.0) post(token, "body-fat", fatBody(fatPercent, at))
    }

    private fun latestNumber(
        token: String,
        type: String,
        filterName: String,
        read: (JSONObject) -> Pair<String, Double>?,
    ): Double? {
        val since = listOf("2024-01-01T00:00:00Z", "2015-01-01T00:00:00Z")
        for (start in since) {
            val found = walk(token, type, "$filterName.sample_time.physical_time >= \"$start\"", read)
            if (found != null) return found
        }
        return walk(token, type, null, read)
    }

    private fun walk(
        token: String,
        type: String,
        filter: String?,
        read: (JSONObject) -> Pair<String, Double>?,
    ): Double? {
        var page: String? = null
        var best: Pair<String, Double>? = null
        repeat(6) {
            val url = StringBuilder("https://health.googleapis.com/v4/users/me/dataTypes/$type/dataPoints?pageSize=100")
            if (filter != null) url.append("&filter=").append(URLEncoder.encode(filter, "UTF-8"))
            if (page != null) url.append("&pageToken=").append(URLEncoder.encode(page, "UTF-8"))
            val body = getJson(token, url.toString())
            val points = body.optJSONArray("dataPoints")
            if (points != null) {
                for (index in 0 until points.length()) {
                    val sample = read(points.optJSONObject(index) ?: continue) ?: continue
                    if (best == null || sample.first > best!!.first) best = sample
                }
            }
            page = body.optString("nextPageToken").ifBlank { null } ?: return best?.second
        }
        return best?.second
    }

    private fun weightBody(kg: Double, at: String, notes: String): JSONObject {
        return JSONObject().put(
            "weight",
            JSONObject()
                .put("sampleTime", sampleTime(at))
                .put("weightGrams", Math.round(kg * 1000.0))
                .put("notes", notes),
        )
    }

    private fun fatBody(percent: Double, at: String): JSONObject {
        return JSONObject().put(
            "bodyFat",
            JSONObject().put("sampleTime", sampleTime(at)).put("percentage", percent),
        )
    }

    private fun sampleTime(iso: String): JSONObject {
        val instant = Instant.parse(iso)
        val seconds = ZoneId.systemDefault().rules.getOffset(instant).totalSeconds
        return JSONObject().put("physicalTime", instant.toString()).put("utcOffset", "${seconds}s")
    }

    private fun post(token: String, type: String, body: JSONObject) {
        var current = request("POST", "https://health.googleapis.com/v4/users/me/dataTypes/$type/dataPoints", token, body)
        var tries = 0
        while (!current.optBoolean("done", true) && current.optString("name").startsWith("operations/") && tries < 5) {
            Thread.sleep(400)
            current = request("GET", "https://health.googleapis.com/v4/${current.getString("name")}", token, null)
            tries += 1
        }
        if (current.has("error")) {
            throw IllegalStateException(explain(current.getJSONObject("error").optString("message", "Google Health did not save this.")))
        }
    }

    private fun getJson(token: String, url: String): JSONObject {
        return request("GET", url, token, null)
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
            Log.e("GoogleHealth", "$code $url $text")
            val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
            throw IllegalStateException(explain(message ?: "Google Health refused the request ($code)."))
        }
        if (text.isBlank()) return JSONObject()
        return JSONObject(text)
    }

    private fun explain(message: String): String {
        if (message.contains("ACCOUNT_NOT_LINKED", ignoreCase = true) || message.contains("not linked", ignoreCase = true)) {
            return "Open the Google Health app and finish its profile, then try again."
        }
        if (message.contains("scope", ignoreCase = true) || message.contains("accessNotConfigured", ignoreCase = true) || message.contains("disabled", ignoreCase = true)) {
            return "$message ${consentHint()}"
        }
        return message
    }

    private fun consentHint(): String {
        return "In Google Cloud, enable the Google Health API, add the health metrics read and write scopes plus the profile read scope, add your account as a test user, and create an Android OAuth client for com.madgooze.fityoub with SHA-1 $sha1."
    }

    private fun percent(value: Double): String = "%.1f%%".format(value)

    companion object {
        val SCOPES = listOf(
            "https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.readonly",
            "https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.writeonly",
            "https://www.googleapis.com/auth/googlehealth.profile.readonly",
        )
    }
}
