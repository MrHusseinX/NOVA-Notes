package cc.loc.hussein.notes

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

object LockStore {
    private const val PREFS = "lock"
    private const val KEY_HASH = "pin_hash"
    private const val KEY_SALT = "pin_salt"
    private const val KEY_FINGERPRINT = "fingerprint_enabled"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasPin(context: Context): Boolean =
        prefs(context).getString(KEY_HASH, null) != null

    fun setPin(context: Context, pin: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        prefs(context).edit()
            .putString(KEY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_HASH, hash(pin, salt))
            .apply()
    }

    fun checkPin(context: Context, pin: String): Boolean {
        val p = prefs(context)
        val storedHash = p.getString(KEY_HASH, null) ?: return false
        val saltB64 = p.getString(KEY_SALT, null) ?: return false
        val salt = try {
            Base64.decode(saltB64, Base64.NO_WRAP)
        } catch (e: Exception) {
            return false
        }
        return MessageDigest.isEqual(
            hash(pin, salt).toByteArray(Charsets.UTF_8),
            storedHash.toByteArray(Charsets.UTF_8)
        )
    }

    fun fingerprintEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FINGERPRINT, false)

    fun setFingerprintEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FINGERPRINT, enabled).apply()
    }

    private fun hash(pin: String, salt: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        val bytes = digest.digest(pin.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}

/**
 * Per-note PIN lock helpers. Each locked note carries its own random salt
 * and salted SHA-256 hash (stored on the note itself), independent from
 * the app-wide PIN in [LockStore].
 */
object NoteLock {

    /** Returns (saltBase64, hashBase64) for a new note PIN. */
    fun create(pin: String): Pair<String, String> {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        return Base64.encodeToString(salt, Base64.NO_WRAP) to hash(pin, salt)
    }

    fun check(note: Note, pin: String): Boolean {
        if (note.lockHash.isEmpty() || note.lockSalt.isEmpty()) return false
        val salt = try {
            Base64.decode(note.lockSalt, Base64.NO_WRAP)
        } catch (e: Exception) {
            return false
        }
        return MessageDigest.isEqual(
            hash(pin, salt).toByteArray(Charsets.UTF_8),
            note.lockHash.toByteArray(Charsets.UTF_8)
        )
    }

    private fun hash(pin: String, salt: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        val bytes = digest.digest(pin.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}
