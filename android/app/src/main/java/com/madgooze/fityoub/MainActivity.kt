package com.madgooze.fityoub

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import java.time.Instant
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var scale: ScaleBluetooth
    private lateinit var google: GoogleHealth
    private val main = Handler(Looper.getMainLooper())
    private var account: HealthAccount? = null
    private var token: String? = null
    private var session: ScaleSession? = null
    private var connectingGoogle = false
    private var promptShown = false
    private var discardedStale = false
    private var uploading = false
    private lateinit var profile: ScaleProfile
    private var measurement: Measurement? = null
    private var reading: BodyComposition.Reading? = null
    private var measuredAt: String? = null
    private lateinit var sessionProfile: ScaleProfile
    private var autoConnectAfterBluetooth = false
    private var armed = true
    private var celebrated = false
    private var reconnecting = false

    private lateinit var healthCard: View
    private lateinit var healthAgeView: TextView
    private lateinit var healthHeightView: TextView
    private lateinit var healthWeightView: TextView
    private lateinit var googleButton: MaterialButton
    private lateinit var googleStatus: TextView
    private lateinit var statusView: TextView
    private lateinit var weightView: TextView
    private lateinit var fatView: TextView
    private lateinit var muscleView: TextView
    private lateinit var waterView: TextView
    private lateinit var heartView: TextView
    private lateinit var uploadButton: MaterialButton
    private lateinit var retryButton: MaterialButton

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) scale.connect()
        else showStatus("Allow Bluetooth in app settings to find the scale.", true)
        autoConnectGoogle()
    }

    private val googleSignIn = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        // The account sheet often closes with a cancel result after a successful choice.
        // Ask Google once more. A finished grant returns a token and no new sheet.
        recoverSignIn()
    }

    private val tick = object : Runnable {
        override fun run() {
            session?.pollWrites()?.forEach { scale.write(it) }
            main.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        healthCard = findViewById(R.id.healthCard)
        healthAgeView = findViewById(R.id.healthAge)
        healthHeightView = findViewById(R.id.healthHeight)
        healthWeightView = findViewById(R.id.healthWeight)
        profile = loadProfile()
        googleStatus = findViewById(R.id.googleStatus)
        googleButton = findViewById(R.id.connectGoogleHealth)
        googleButton.setOnClickListener { signIn() }
        findViewById<MaterialButton>(R.id.editProfile).setOnClickListener { editProfile() }
        statusView = findViewById(R.id.status)
        weightView = findViewById(R.id.weight)
        fatView = findViewById(R.id.fat)
        muscleView = findViewById(R.id.muscle)
        waterView = findViewById(R.id.water)
        heartView = findViewById(R.id.heart)
        uploadButton = findViewById(R.id.upload)
        retryButton = findViewById(R.id.retry)
        retryButton.setOnClickListener { connectScale() }
        uploadButton.setOnClickListener { upload() }

        scale = ScaleBluetooth(this)
        google = GoogleHealth(this)
        scale.onPacket = { bytes -> onPacket(bytes) }
        scale.onDisconnect = { scheduleReconnect() }
        scale.onStatus = { text, failed ->
            showStatus(text, failed)
            if (failed && text.startsWith("No ")) scheduleReconnect()
        }
        resetScaleSession()
        main.post(tick)
        autoConnectAfterBluetooth = savedInstanceState == null
        connectScale()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        scale.close()
        super.onDestroy()
    }

    private fun autoConnectGoogle() {
        if (!autoConnectAfterBluetooth) return
        autoConnectAfterBluetooth = false
        signIn()
    }

    private fun signIn() {
        if (connectingGoogle || uploading) return
        connectingGoogle = true
        googleButton.isEnabled = false
        updateUploadButton()
        promptShown = false
        discardedStale = false
        showGoogleStatus("Connecting to Google Health…")
        requestAccess(afterSheet = false)
    }

    private fun recoverSignIn() {
        connectingGoogle = true
        googleButton.isEnabled = false
        updateUploadButton()
        showGoogleStatus("Checking Google Health access…")
        requestAccess(afterSheet = true)
    }

    private fun requestAccess(afterSheet: Boolean) {
        google.authorize(
            onToken = { access, error ->
                if (access == null) {
                    finishSignIn(error ?: "Google sign-in failed.")
                } else {
                    Thread {
                        try {
                            val loaded = google.loadAccount(access)
                            runOnUiThread { connectedGoogle(access, loaded) }
                        } catch (error: Exception) {
                            val message = error.message.orEmpty()
                            val stale = message.contains("invalid authentication", ignoreCase = true) ||
                                message.contains("UNAUTHENTICATED", ignoreCase = true)
                            if (stale && !discardedStale) {
                                discardedStale = true
                                runCatching { google.discard(access) }
                                runOnUiThread {
                                    promptShown = false
                                    requestAccess(afterSheet = false)
                                }
                            } else {
                                runOnUiThread { finishSignIn(message.ifBlank { "Google Health did not return your data." }) }
                            }
                        }
                    }.start()
                }
            },
            onResolution = { sender ->
                if (afterSheet || promptShown) {
                    finishSignIn("Google Health access was not granted.")
                } else {
                    promptShown = true
                    googleSignIn.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                }
            },
        )
    }

    private fun connectedGoogle(access: String, loaded: HealthAccount) {
        token = access
        account = loaded
        if (session?.liveKg == null) resetScaleSession()
        showHealth(loaded)
        finishSignIn(null)
    }

    private fun finishSignIn(error: String?) {
        connectingGoogle = false
        googleButton.isEnabled = true
        googleButton.text = if (token == null) "Connect Google Health" else "Reconnect Google Health"
        showGoogleStatus(error ?: "Connected to Google Health.", error != null)
        updateUploadButton()
    }

    private fun loadProfile(): ScaleProfile {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return ScaleProfile(
            prefs.getInt("age", 0).takeIf { it in 12..94 },
            prefs.getInt("heightCm", 0).takeIf { it in 120..220 },
            when (prefs.getString(SEX, null)) { "male" -> true; "female" -> false; else -> null },
            when (prefs.getString(PEOPLE, null)) { "caucasian" -> true; "asian" -> false; else -> null },
        )
    }

    private fun effectiveProfile(): ScaleProfile = profile.copy(
        age = profile.age ?: account?.age?.takeIf { it in 12..94 },
        heightCm = profile.heightCm ?: account?.heightCm?.takeIf { it in 120..220 },
    )

    private fun editProfile() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
        }
        fun number(label: String, value: Int?): TextInputEditText {
            val field = TextInputLayout(this).apply { hint = label }
            val input = TextInputEditText(field.context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(value?.toString().orEmpty())
            }
            field.addView(input)
            form.addView(field)
            return input
        }
        fun selector(label: String, first: String, second: String, value: Boolean?): Spinner {
            form.addView(TextView(this).apply { text = label })
            return Spinner(this).apply {
                contentDescription = label
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Not set", first, second))
                setSelection(when (value) { true -> 1; false -> 2; null -> 0 })
                form.addView(this)
            }
        }
        val suggested = effectiveProfile()
        val age = number("Age (years)", suggested.age)
        val height = number("Height (cm)", suggested.heightCm)
        val sex = selector("Sex used by the formula", "Male", "Female", profile.male)
        val people = selector("Body composition formula", "Caucasian", "Asian", profile.caucasian)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Body composition profile")
            .setView(android.widget.ScrollView(this).apply { addView(form) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
        val loaded = account
        if (loaded?.age != null || loaded?.heightCm != null) {
            dialog.setNeutralButton("Use Google profile", null)
        }
        val shown = dialog.show()
        shown.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
            loaded?.age?.takeIf { it in 12..94 }?.let { age.setText(it.toString()) }
            loaded?.heightCm?.takeIf { it in 120..220 }?.let { height.setText(it.toString()) }
        }
        shown.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val ageValue = age.text.toString().toIntOrNull()
            val heightValue = height.text.toString().toIntOrNull()
            if (!age.text.isNullOrBlank() && (ageValue == null || ageValue !in 12..94)) {
                age.error = "Enter an age from 12 to 94 or leave it blank."
                return@setOnClickListener
            }
            if (!height.text.isNullOrBlank() && (heightValue == null || heightValue !in 120..220)) {
                height.error = "Enter a height from 120 to 220 cm or leave it blank."
                return@setOnClickListener
            }
            fun selected(spinner: Spinner): Boolean? = when (spinner.selectedItemPosition) { 1 -> true; 2 -> false; else -> null }
            val updated = ScaleProfile(
                if (profile.age == null && ageValue == suggested.age) null else ageValue,
                if (profile.heightCm == null && heightValue == suggested.heightCm) null else heightValue,
                selected(sex),
                selected(people),
            )
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("age", updated.age ?: 0)
                .putInt("heightCm", updated.heightCm ?: 0)
                .putString(SEX, updated.male?.let { if (it) "male" else "female" })
                .putString(PEOPLE, updated.caucasian?.let { if (it) "caucasian" else "asian" })
                .apply()
            if (updated != profile) {
                profile = updated
                if (session?.liveKg == null) {
                    resetScaleSession()
                }
            }
            shown.dismiss()
        }
    }

    private fun showHealth(loaded: HealthAccount) {
        healthCard.visibility = View.VISIBLE
        healthAgeView.text = loaded.age?.toString() ?: "—"
        healthHeightView.text = loaded.heightCm?.let { "$it cm" } ?: "—"
        healthWeightView.text = loaded.lastWeightKg?.let { "${one(it)} kg" } ?: "—"
    }

    private fun onPacket(bytes: ByteArray) {
        val current = session ?: return
        val hadWeight = current.lockedKg != null
        current.ingest(bytes).forEach { scale.write(it) }
        if (current.lockedKg == null && hadWeight) {
            if (sessionProfile != effectiveProfile()) resetScaleSession() else armed = true
            showStatus("Step on the scale.", false)
            return
        }
        val lockedKg = current.lockedKg
        if (armed && lockedKg != null) {
            armed = false
            measurement = null
            reading = null
            celebrated = false
            measuredAt = null
            heartView.text = "Heart rate    —"
        }
        val kg = current.lockedKg ?: current.liveKg
        if (kg != null) weightView.text = "${one(kg)} kg"
        current.heart?.let { heartView.text = "Heart rate    $it bpm" }
        if (lockedKg != null) {
            refreshBody(current)
            val at = measuredAt ?: Instant.now().toString().also { measuredAt = it }
            if (current.done || current.stable && (!current.fatRequested || current.impedance.complete())) {
                val latest = measurement
                if (latest == null || !latest.uploadStarted && latest.kg != lockedKg) {
                    measurement = Measurement(lockedKg, at, reading)
                } else if (!latest.uploadStarted) {
                    latest.body = reading
                }
            }
        }
        if (!celebrated && (reading != null && current.impedance.complete() || current.done && !current.fatRequested)) {
            celebrated = true
            vibrate()
        }
        updateUploadButton()
        if (kg != null) showStatus(if (measurement != null) "Measurement ready." else "Measuring…", false)
    }

    private fun resetScaleSession() {
        sessionProfile = effectiveProfile()
        session = sessionProfile.newSession()
        armed = true
        celebrated = false
    }

    private fun scheduleReconnect() {
        if (reconnecting || isDestroyed) return
        reconnecting = true
        main.postDelayed({
            reconnecting = false
            resetScaleSession()
            connectScale()
        }, 1000)
    }

    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(250)
        }
    }

    private fun refreshBody(current: ScaleSession) {
        val body = sessionProfile.estimate(current)
        reading = body
        fatView.text = body?.let { "Body fat    ${one(it.fatPercent)}%" } ?: "Body fat    —"
        muscleView.text = body?.let { "Muscle    ${one(it.musclePercent)}%" } ?: "Muscle    —"
        waterView.text = body?.let { "Water    ${one(it.waterPercent)}%" } ?: "Water    —"
    }

    private fun updateUploadButton() {
        val latest = measurement
        uploadButton.visibility = if (token != null) View.VISIBLE else View.GONE
        uploadButton.isEnabled = latest != null && !latest.saved && !uploading && !connectingGoogle
        uploadButton.text = if (latest?.saved == true) "Saved to Google Health" else "Save to Google Health"
    }

    private fun upload() {
        val access = token ?: return
        val latest = measurement ?: return
        if (latest.saved || uploading || connectingGoogle) return
        latest.uploadStarted = true
        uploading = true
        updateUploadButton()
        showGoogleStatus("Saving to Google Health…")
        val body = latest.body
        Thread {
            val error = runCatching {
                if (!latest.weightSaved) {
                    google.uploadWeight(access, latest.kg, body, latest.at)
                    latest.weightSaved = true
                }
                body?.let { google.uploadFat(access, it.fatPercent, latest.at) }
            }.exceptionOrNull()
            runOnUiThread {
                uploading = false
                latest.saved = error == null
                updateUploadButton()
                val prefix = if (latest.weightSaved && error != null) "Weight saved. Body fat was not confirmed. " else ""
                showGoogleStatus(if (error == null) "Saved to Google Health." else prefix + (error.message ?: "Could not save to Google Health."), error != null)
            }
        }.start()
    }

    private class Measurement(val kg: Double, val at: String, var body: BodyComposition.Reading?) {
        var uploadStarted = false
        var weightSaved = false
        var saved = false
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
        if (missing.isEmpty()) {
            scale.connect()
            autoConnectGoogle()
        } else {
            permissions.launch(missing.toTypedArray())
        }
    }

    private fun showStatus(text: String, failed: Boolean) {
        statusView.text = text
        val color = if (failed) {
            MaterialColors.getColor(statusView, com.google.android.material.R.attr.colorError)
        } else {
            MaterialColors.getColor(statusView, com.google.android.material.R.attr.colorOnSurface)
        }
        statusView.setTextColor(color)
        retryButton.visibility = if (failed) View.VISIBLE else View.GONE
    }

    private fun showGoogleStatus(text: String, failed: Boolean = false) {
        googleStatus.text = text
        val attr = if (failed) com.google.android.material.R.attr.colorError else com.google.android.material.R.attr.colorOnSurface
        googleStatus.setTextColor(MaterialColors.getColor(googleStatus, attr))
    }

    private fun one(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    companion object {
        private const val PREFS = "fityoub"
        private const val SEX = "sex"
        private const val PEOPLE = "people"
    }
}
