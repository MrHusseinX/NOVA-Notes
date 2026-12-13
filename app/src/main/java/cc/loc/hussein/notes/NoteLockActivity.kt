package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.content.Intent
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
 * PIN screen for ONE locked note. Modes (Intent extra "mode"):
 *  - "set": choose + confirm a new PIN for the note; the resulting
 *    salt/hash/fingerprint choice is returned to the caller, which owns
 *    saving it (so the editor's in-memory copy never goes stale).
 *  - "unlock": verify the note PIN (or fingerprint) to open the note.
 *  - "remove": verify the note PIN before the caller removes the lock.
 */
class NoteLockActivity : Activity() {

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
    private var note: Note? = null
    private var step = 0 // set: 0=first entry, 1=confirm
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
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        note = NotesStore.load(this).firstOrNull { it.id == noteId }
        if (mode != MODE_SET && note?.isLocked != true) {
            // Nothing to verify (lock already removed): let the caller proceed.
            setResult(RESULT_OK)
            finish()
            return
        }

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

        if (mode == MODE_UNLOCK && note?.lockFingerprint == true &&
            LockActivity.biometricAvailable(this)
        ) {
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
        // Back cancels: the note stays locked / unchanged.
        setResult(RESULT_CANCELED)
        finish()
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
                    background = ContextCompat.getDrawable(
                        this@NoteLockActivity, R.drawable.key_bg
                    )
                    setTextColor(
                        ContextCompat.getColor(this@NoteLockActivity, R.color.text)
                    )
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
                        button.foreground = ContextCompat.getDrawable(
                            this@NoteLockActivity, R.drawable.ic_fingerprint
                        )
                        button.foregroundGravity = Gravity.CENTER
                        fingerprintButton = button
                        val show = mode == MODE_UNLOCK &&
                            note?.lockFingerprint == true &&
                            LockActivity.biometricAvailable(this)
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

    private fun noteTitle(): String =
        note?.title?.ifBlank { null } ?: getString(R.string.untitled)

    private fun updateTexts() {
        when {
            mode == MODE_SET && step == 0 -> {
                titleText.text = getString(R.string.note_lock_set_title)
                subtitleText.text = getString(R.string.note_lock_set_sub)
            }
            mode == MODE_SET && step == 1 -> {
                titleText.text = getString(R.string.confirm_pin_title)
                subtitleText.text = getString(R.string.note_lock_set_sub)
            }
            mode == MODE_REMOVE -> {
                titleText.text = getString(R.string.note_lock_remove_title)
                subtitleText.text = noteTitle()
            }
            else -> {
                titleText.text = "🔒 " + noteTitle()
                subtitleText.text = getString(R.string.note_lock_enter)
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
        when (mode) {
            MODE_SET -> {
                if (step == 0) {
                    firstPin = pin
                    step = 1
                    resetEntry()
                    updateTexts()
                } else if (pin == firstPin) {
                    if (LockActivity.biometricAvailable(this)) {
                        askEnableFingerprint(pin)
                    } else {
                        finishSet(pin, fingerprint = false)
                    }
                } else {
                    step = 0
                    firstPin = ""
                    resetEntry()
                    updateTexts()
                    showError(getString(R.string.pin_mismatch))
                }
            }
            else -> {
                val current = note
                if (current != null && NoteLock.check(current, pin)) {
                    success()
                } else {
                    wrongPin()
                }
            }
        }
    }

    private fun askEnableFingerprint(pin: String) {
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.fingerprint_unlock),
            message = getString(R.string.note_lock_fingerprint_ask),
            positiveText = getString(R.string.yes),
            negativeText = getString(R.string.no),
            cancelable = false,
            onPositive = { finishSet(pin, fingerprint = true) },
            onNegative = { finishSet(pin, fingerprint = false) }
        )
    }

    /** Returns the new lock material to the caller, which saves it. */
    private fun finishSet(pin: String, fingerprint: Boolean) {
        val (salt, hash) = NoteLock.create(pin)
        val result = Intent().apply {
            putExtra(EXTRA_SALT, salt)
            putExtra(EXTRA_HASH, hash)
            putExtra(EXTRA_FINGERPRINT, fingerprint)
        }
        Haptics.confirm(window.decorView)
        Toast.makeText(this, R.string.note_lock_done, Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK, result)
        finish()
    }

    private fun success() {
        Haptics.confirm(window.decorView)
        setResult(RESULT_OK)
        finish()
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

    private fun showBiometricPrompt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (!LockActivity.biometricAvailable(this)) return
        val executor = Executor { command -> handler.post(command) }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.note_lock_biometric_title))
            .setSubtitle(noteTitle())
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
                    success()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    // User cancelled: PIN pad stays available.
                }

                override fun onAuthenticationFailed() {
                    showError(getString(R.string.biometric_failed))
                }
            }
        )
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_SALT = "lock_salt"
        const val EXTRA_HASH = "lock_hash"
        const val EXTRA_FINGERPRINT = "lock_fingerprint"
        const val MODE_SET = "set"
        const val MODE_UNLOCK = "unlock"
        const val MODE_REMOVE = "remove"
        private const val PIN_LENGTH = 4
        private const val KEY_BACKSPACE = "back"
        private const val KEY_FINGERPRINT = "finger"
    }
}
