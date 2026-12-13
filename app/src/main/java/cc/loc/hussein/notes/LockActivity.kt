package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor

/**
 * PIN lock screen. Modes (Intent extra "mode"):
 *  - "setup": first launch, choose + confirm a new PIN
 *  - "unlock": enter PIN (or fingerprint) to open the app
 *  - "change": verify current PIN, then choose + confirm a new one
 */
class LockActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var errorText: TextView
    private lateinit var dots: List<View>
    private val keyButtons = mutableListOf<Button>()
    private var fingerprintButton: Button? = null

    private var mode = MODE_UNLOCK
    private var step = 0 // setup/change: 0=first entry, 1=confirm; change step -1 = verify current
    private var firstPin = ""
    private val entered = StringBuilder()
    private var failCount = 0
    private var lockedUntil = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var cancellationSignal: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_lock)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_UNLOCK
        if (mode == MODE_CHANGE) step = -1

        titleText = findViewById(R.id.lockTitle)
        subtitleText = findViewById(R.id.lockSubtitle)
        errorText = findViewById(R.id.lockError)
        dots = listOf(
            findViewById(R.id.dot0), findViewById(R.id.dot1),
            findViewById(R.id.dot2), findViewById(R.id.dot3)
        )
        buildKeypad()
        updateTexts()
        updateDots()

        if (mode == MODE_UNLOCK && LockStore.fingerprintEnabled(this) && biometricAvailable(this)) {
            handler.postDelayed({ showBiometricPrompt() }, 300)
        }
    }

    override fun onDestroy() {
        try {
            cancellationSignal?.cancel()
        } catch (e: Exception) {
            // ignore
        }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (mode == MODE_CHANGE) {
            finish()
        } else {
            // Do not let Back bypass the lock.
            moveTaskToBack(true)
        }
    }

    private fun buildKeypad() {
        val keypad = findViewById<LinearLayout>(R.id.keypad)
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(KEY_FINGERPRINT, "0", KEY_BACKSPACE)
        )
        val sizePx = (76 * resources.displayMetrics.density).toInt()
        val marginPx = (10 * resources.displayMetrics.density).toInt()
        for (row in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (key in row) {
                val button = Button(this).apply {
                    layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                        setMargins(marginPx, marginPx, marginPx, marginPx)
                    }
                    background = ContextCompat.getDrawable(this@LockActivity, R.drawable.key_bg)
                    setTextColor(ContextCompat.getColor(this@LockActivity, R.color.text))
                    textSize = 26f
                    isAllCaps = false
                    stateListAnimator = null
                }
                when (key) {
                    KEY_BACKSPACE -> {
                        button.text = "⌫"
                        button.setOnClickListener { onBackspace() }
                    }
                    KEY_FINGERPRINT -> {
                        button.text = ""
                        button.foreground = ContextCompat.getDrawable(this@LockActivity, R.drawable.ic_fingerprint)
                        button.foregroundGravity = Gravity.CENTER
                        fingerprintButton = button
                        val show = mode == MODE_UNLOCK &&
                            LockStore.fingerprintEnabled(this) && biometricAvailable(this)
                        button.visibility = if (show) View.VISIBLE else View.INVISIBLE
                        button.setOnClickListener { showBiometricPrompt() }
                    }
                    else -> {
                        button.text = key
                        button.setOnClickListener { onDigit(key) }
                    }
                }
                keyButtons.add(button)
                rowLayout.addView(button)
            }
            keypad.addView(rowLayout)
        }
    }

    private fun updateTexts() {
        when {
            mode == MODE_SETUP && step == 0 -> {
                titleText.text = getString(R.string.set_pin_title)
                subtitleText.text = getString(R.string.pin_no_recovery)
            }
            mode == MODE_SETUP && step == 1 -> {
                titleText.text = getString(R.string.confirm_pin_title)
                subtitleText.text = getString(R.string.pin_no_recovery)
            }
            mode == MODE_CHANGE && step == -1 -> {
                titleText.text = getString(R.string.current_pin_title)
                subtitleText.text = ""
            }
            mode == MODE_CHANGE && step == 0 -> {
                titleText.text = getString(R.string.new_pin_title)
                subtitleText.text = getString(R.string.pin_no_recovery)
            }
            mode == MODE_CHANGE && step == 1 -> {
                titleText.text = getString(R.string.confirm_pin_title)
                subtitleText.text = getString(R.string.pin_no_recovery)
            }
            else -> {
                titleText.text = getString(R.string.lock_title)
                subtitleText.text = getString(R.string.enter_pin)
            }
        }
    }

    private fun updateDots() {
        for (i in dots.indices) {
            dots[i].setBackgroundResource(
                if (i < entered.length) R.drawable.dot_accent else R.drawable.dot_grey
            )
        }
    }

    private fun onDigit(digit: String) {
        if (SystemClock.elapsedRealtime() < lockedUntil) return
        if (entered.length >= PIN_LENGTH) return
        errorText.text = ""
        entered.append(digit)
        updateDots()
        if (entered.length == PIN_LENGTH) {
            handler.postDelayed({ onPinComplete(entered.toString()) }, 150)
        }
    }

    private fun onBackspace() {
        if (entered.isNotEmpty()) {
            entered.deleteCharAt(entered.length - 1)
            updateDots()
        }
    }

    private fun onPinComplete(pin: String) {
        when {
            mode == MODE_UNLOCK -> {
                if (LockStore.checkPin(this, pin)) {
                    unlockSuccess()
                } else {
                    wrongPin()
                }
            }
            mode == MODE_CHANGE && step == -1 -> {
                if (LockStore.checkPin(this, pin)) {
                    step = 0
                    resetEntry()
                    updateTexts()
                } else {
                    wrongPin()
                }
            }
            step == 0 -> {
                firstPin = pin
                step = 1
                resetEntry()
                updateTexts()
            }
            step == 1 -> {
                if (pin == firstPin) {
                    LockStore.setPin(this, pin)
                    Toast.makeText(this, R.string.pin_set_done, Toast.LENGTH_SHORT).show()
                    if (mode == MODE_SETUP && biometricAvailable(this) &&
                        !LockStore.fingerprintEnabled(this)
                    ) {
                        askEnableFingerprint()
                    } else {
                        unlockSuccess()
                    }
                } else {
                    step = 0
                    firstPin = ""
                    resetEntry()
                    updateTexts()
                    showError(getString(R.string.pin_mismatch))
                }
            }
        }
    }

    private fun resetEntry() {
        entered.setLength(0)
        updateDots()
    }

    private fun wrongPin() {
        failCount++
        resetEntry()
        try {
            val shake = AnimationUtils.loadAnimation(this, android.R.anim.slide_in_left)
            shake.duration = 120
            findViewById<View>(R.id.keypad).startAnimation(shake)
        } catch (e: Exception) {
            // ignore
        }
        if (failCount >= 5) {
            failCount = 0
            lockedUntil = SystemClock.elapsedRealtime() + 30_000
            setKeypadEnabled(false)
            showError(getString(R.string.pin_locked_wait))
            handler.postDelayed({
                setKeypadEnabled(true)
                errorText.text = ""
            }, 30_000)
        } else {
            showError(getString(R.string.pin_wrong))
        }
    }

    private fun setKeypadEnabled(enabled: Boolean) {
        for (b in keyButtons) b.isEnabled = enabled
    }

    private fun showError(message: String) {
        errorText.text = message
    }

    private fun askEnableFingerprint() {
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.fingerprint_unlock),
            message = getString(R.string.fingerprint_ask),
            positiveText = getString(R.string.yes),
            negativeText = getString(R.string.no),
            cancelable = false,
            onPositive = {
                LockStore.setFingerprintEnabled(this, true)
                unlockSuccess()
            },
            onNegative = { unlockSuccess() }
        )
    }

    private fun unlockSuccess() {
        MainActivity.unlockedAt = SystemClock.elapsedRealtime()
        finish()
    }


    private fun showBiometricPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (!biometricAvailable(this)) return
        val executor = Executor { command -> handler.post(command) }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.biometric_title))
            .setSubtitle(getString(R.string.biometric_subtitle))
            .setNegativeButton(getString(R.string.use_pin), executor) { _, _ -> }
            .build()
        cancellationSignal = CancellationSignal()
        prompt.authenticate(
            cancellationSignal!!,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult?
                ) {
                    unlockSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    // User cancelled or no fingerprint enrolled: PIN pad stays available.
                }

                override fun onAuthenticationFailed() {
                    showError(getString(R.string.biometric_failed))
                }
            }
        )
    }

    companion object {
        fun biometricAvailable(context: android.content.Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            val hasHardware =
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            if (!hasHardware) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val manager = context.getSystemService(BiometricManager::class.java)
                    ?: return false
                @Suppress("DEPRECATION")
                return manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
            return true
        }

        const val EXTRA_MODE = "mode"
        const val MODE_SETUP = "setup"
        const val MODE_UNLOCK = "unlock"
        const val MODE_CHANGE = "change"
        private const val PIN_LENGTH = 4
        private const val KEY_BACKSPACE = "back"
        private const val KEY_FINGERPRINT = "finger"
    }
}
