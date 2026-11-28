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
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var scale: ScaleBluetooth
    private lateinit var google: GoogleHealth
    private val main = Handler(Looper.getMainLooper())
    private var account: HealthAccount? = null
    private var token: String? = null
    private var session: ScaleSession? = null
    private var signedIn = false
    private var promptShown = false
    private var discardedStale = false
    private var uploading = false
    private var saved = false
    private var male: Boolean? = null
    private var caucasian: Boolean? = null
    private var measuring = false
    private var reading: BodyComposition.Reading? = null
    private var measuredAt: String? = null
    private var armed = true
    private var celebrated = false
    private var reconnecting = false

    private lateinit var healthCard: View
    private lateinit var healthAgeView: TextView
    private lateinit var healthHeightView: TextView
    private lateinit var healthWeightView: TextView
    private lateinit var sexGroup: MaterialButtonToggleGroup
    private lateinit var peopleGroup: MaterialButtonToggleGroup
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
        else showStatus("Allow Bluetooth to find the scale.", true)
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
        sexGroup = findViewById(R.id.sexGroup)
        sexGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) applySex(checkedId == R.id.sexMale)
        }
        peopleGroup = findViewById(R.id.peopleGroup)
        peopleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) applyPeople(checkedId == R.id.peopleCaucasian)
        }
        statusView = findViewById(R.id.status)
        weightView = findViewById(R.id.weight)
        fatView = findViewById(R.id.fat)
        muscleView = findViewById(R.id.muscle)
        waterView = findViewById(R.id.water)
        heartView = findViewById(R.id.heart)
        uploadButton = findViewById(R.id.upload)
        retryButton = findViewById(R.id.retry)
        retryButton.setOnClickListener { signIn() }
        uploadButton.setOnClickListener { upload() }

        scale = ScaleBluetooth(this)
        google = GoogleHealth(this, signingSha1())
        scale.onPacket = { bytes -> onPacket(bytes) }
        scale.onDisconnect = { scheduleReconnect() }
        scale.onStatus = { text, failed ->
            if (signedIn) showStatus(text, failed)
            if (failed && signedIn && text.startsWith("No ")) main.postDelayed({ connectScale() }, 1000)
        }
        signIn()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun signIn() {
        signedIn = false
        measuring = false
        promptShown = false
        discardedStale = false
        sexGroup.visibility = View.GONE
        peopleGroup.visibility = View.GONE
        retryButton.visibility = android.view.View.GONE
        showStatus("Signing in to Google Health", false)
        requestAccess(afterSheet = false)
    }

    private fun recoverSignIn() {
        showStatus("Checking Google Health access", false)
        requestAccess(afterSheet = true)
    }

    private fun requestAccess(afterSheet: Boolean) {
        google.authorize(
            onToken = { access, error ->
                if (access == null) {
                    showStatus(error ?: "Google sign-in failed.", true)
                } else {
                    token = access
                    Thread {
                        try {
                            val loaded = google.loadAccount(access)
                            runOnUiThread { signedIn(loaded) }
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
                                runOnUiThread { showStatus(message.ifBlank { "Google Health did not return your data." }, true) }
                            }
                        }
                    }.start()
                }
            },
            onResolution = { sender ->
                if (afterSheet || promptShown) {
                    showStatus("The Google account sheet was closed before access was granted.", true)
                } else {
                    promptShown = true
                    googleSignIn.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
                }
            },
        )
    }

    private fun signedIn(loaded: HealthAccount) {
        account = loaded
        signedIn = true
        showHealth(loaded)
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        male = when (prefs.getString(SEX, null)) {
            "male" -> true
            "female" -> false
            else -> null
        }
        caucasian = when (prefs.getString(PEOPLE, null)) {
            "caucasian" -> true
            "asian" -> false
            else -> null
        }
        sexGroup.visibility = View.VISIBLE
        peopleGroup.visibility = View.VISIBLE
        when (male) {
            true -> sexGroup.check(R.id.sexMale)
            false -> sexGroup.check(R.id.sexFemale)
            null -> Unit
        }
        when (caucasian) {
            true -> peopleGroup.check(R.id.peopleCaucasian)
            false -> peopleGroup.check(R.id.peopleAsian)
            null -> Unit
        }
        if (male == null || caucasian == null) {
            showStatus("Choose sex and people, then step on the scale.", false)
        }
    }

    private fun applySex(chosenMale: Boolean) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SEX, if (chosenMale) "male" else "female")
            .apply()
        male = chosenMale
        if (caucasian == null) {
            showStatus("Choose sex and people, then step on the scale.", false)
            return
        }
        beginMeasuring(chosenMale)
    }

    private fun applyPeople(chosenCaucasian: Boolean) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PEOPLE, if (chosenCaucasian) "caucasian" else "asian")
            .apply()
        caucasian = chosenCaucasian
        if (session != null) {
            refreshBody(session ?: return)
            return
        }
        val chosenMale = male ?: run {
            showStatus("Choose sex and people, then step on the scale.", false)
            return
        }
        beginMeasuring(chosenMale)
    }

    private fun beginMeasuring(chosenMale: Boolean) {
        val loaded = account ?: return
        session = ScaleSession(chosenMale, loaded.heightCm ?: 170, loaded.age ?: 30)
        reading = null
        fatView.text = "Body fat    —"
        muscleView.text = "Muscle    —"
        waterView.text = "Water    —"
        showStatus("Step on the scale.", false)
        if (measuring) return
        measuring = true
        main.removeCallbacks(tick)
        main.post(tick)
        connectScale()
    }

    private fun showHealth(loaded: HealthAccount) {
        healthCard.visibility = View.VISIBLE
        healthAgeView.text = loaded.age?.toString() ?: "—"
        healthHeightView.text = loaded.heightCm?.let { "$it cm" } ?: "—"
        healthWeightView.text = loaded.lastWeightKg?.let { "${one(it)} kg" } ?: "—"
    }

    private fun onPacket(bytes: ByteArray) {
        val current = session ?: return
        current.ingest(bytes).forEach { scale.write(it) }
        if (current.lockedKg == null) {
            armed = true
        } else if (armed) {
            armed = false
            saved = false
            reading = null
            celebrated = false
            measuredAt = null
            heartView.text = "Heart rate    —"
            uploadButton.text = "Upload to Google Health"
        }
        val kg = current.lockedKg ?: current.liveKg
        if (kg != null) weightView.text = "${one(kg)} kg"
        heartView.text = current.heart?.let { "Heart rate    $it bpm" } ?: if (armed) "Heart rate    —" else heartView.text
        refreshBody(current)
        if (measuredAt == null && (current.done || reading != null)) measuredAt = Instant.now().toString()
        val ready = canUpload(current)
        if (!celebrated && (reading != null && current.impedance.complete() || current.done && !current.fatRequested)) {
            celebrated = true
            vibrate()
        }
        uploadButton.isEnabled = ready
        if (!uploading && current.lockedKg == null) showStatus("Step on the scale.", false)
        else if (!saved && !uploading) showStatus(if (ready) "Measurement complete." else "Measuring.", false)
    }

    private fun scheduleReconnect() {
        if (!signedIn || reconnecting) return
        reconnecting = true
        main.postDelayed({
            reconnecting = false
            if (!signedIn) return@postDelayed
            val sex = male ?: return@postDelayed
            val loaded = account ?: return@postDelayed
            session = ScaleSession(sex, loaded.heightCm ?: 170, loaded.age ?: 30)
            armed = true
            celebrated = false
            connectScale()
        }, 800)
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
        val sex = male
        val people = caucasian
        val profile = account
        val held = current.lockedKg
        if (sex != null && people != null && profile?.age != null && profile.heightCm != null && held != null && current.impedance.complete()) {
            reading = BodyComposition.read(held, profile.age, profile.heightCm, sex, people, current.impedance)
        }
        val body = reading
        fatView.text = body?.let { "Body fat    ${one(it.fatPercent)}%" } ?: "Body fat    —"
        muscleView.text = body?.let { "Muscle    ${one(it.musclePercent)}%" } ?: "Muscle    —"
        waterView.text = body?.let { "Water    ${one(it.waterPercent)}%" } ?: "Water    —"
    }

    private fun canUpload(current: ScaleSession): Boolean {
        val kg = current.lockedKg ?: return false
        if (kg < 1 || uploading || saved) return false
        if (current.fatRequested && !current.impedance.complete() && !current.fatAcked) return false
        return current.done || current.stable
    }

    private fun upload() {
        val access = token ?: return
        val current = session ?: return
        val kg = current.lockedKg ?: return
        uploading = true
        uploadButton.isEnabled = false
        showStatus("Uploading to Google Health.", false)
        val at = measuredAt ?: Instant.now().toString()
        val body = reading
        Thread {
            try {
                google.upload(access, kg, body?.fatPercent, body?.musclePercent, body?.waterPercent, at)
                runOnUiThread {
                    saved = true
                    uploading = false
                    uploadButton.text = "Saved"
                    showStatus("Saved to Google Health.", false)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    uploading = false
                    uploadButton.isEnabled = true
                    showStatus(error.message ?: "Google Health did not save this.", true)
                }
            }
        }.start()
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

    private fun showStatus(text: String, failed: Boolean) {
        statusView.text = text
        val color = if (failed) {
            MaterialColors.getColor(statusView, com.google.android.material.R.attr.colorError)
        } else {
            MaterialColors.getColor(statusView, com.google.android.material.R.attr.colorOnSurface)
        }
        statusView.setTextColor(color)
        retryButton.visibility = if (failed && !signedIn) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun one(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private fun signingSha1(): String {
        val info = if (Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            return ""
        }
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return ""
        val digest = MessageDigest.getInstance("SHA-1").digest(cert.toByteArray())
        return digest.joinToString(":") { "%02X".format(it) }
    }

    companion object {
        private const val PREFS = "fityoub"
        private const val SEX = "sex"
        private const val PEOPLE = "people"
    }
}
