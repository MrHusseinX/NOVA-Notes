package cc.loc.hussein.notes

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock

/**
 * Weekly auto-backup to a file the user picked once (Google Drive or any
 * storage). The picked URI is kept with a persisted SAF permission, so the
 * app can rewrite that same file every week without asking again.
 * No WorkManager (no extra deps): a weekly AlarmManager alarm plus a
 * due-check on every app launch cover phones that were off / restricted.
 */
object AutoBackup {

    private const val PREFS = "auto_backup"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_URI = "uri"
    private const val KEY_LAST = "last_backup_at"
    private const val REQUEST_CODE = 7701
    const val INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun backupUri(context: Context): Uri? =
        prefs(context).getString(KEY_URI, null)?.let { Uri.parse(it) }

    fun lastBackupAt(context: Context): Long =
        prefs(context).getLong(KEY_LAST, 0L)

    /** Stores the picked file + persisted permission and turns backup on. */
    fun enable(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            prefs(context).edit()
                .putBoolean(KEY_ENABLED, true)
                .putString(KEY_URI, uri.toString())
                .apply()
            schedule(context)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) schedule(context) else cancelAlarm(context)
    }

    /** Arms the weekly alarm (inexact is fine for a backup). */
    fun schedule(context: Context) {
        if (!isEnabled(context) || backupUri(context) == null) return
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context)
        val last = lastBackupAt(context)
        val dueIn = if (last == 0L) INTERVAL_MS
        else (last + INTERVAL_MS - System.currentTimeMillis())
            .coerceIn(60_000L, INTERVAL_MS)
        try {
            alarm.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + dueIn,
                pending
            )
        } catch (e: Exception) {
        }
    }

    private fun cancelAlarm(context: Context) {
        try {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            alarm.cancel(pendingIntent(context))
        } catch (e: Exception) {
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, AutoBackupReceiver::class.java)
        return PendingIntent.getBroadcast(
            context, REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** True when a weekly backup is due (or was never done). */
    fun isDue(context: Context): Boolean {
        if (!isEnabled(context) || backupUri(context) == null) return false
        val last = lastBackupAt(context)
        return last == 0L || System.currentTimeMillis() - last >= INTERVAL_MS
    }

    /** Runs the backup on a background thread if it is due. */
    fun checkDue(context: Context) {
        if (!isDue(context)) {
            schedule(context)
            return
        }
        val appContext = context.applicationContext
        Thread {
            if (writeBackup(appContext)) {
                prefs(appContext).edit()
                    .putLong(KEY_LAST, System.currentTimeMillis())
                    .apply()
            }
            schedule(appContext)
        }.start()
    }

    /**
     * Writes the current backup JSON over the picked file.
     * Same Drive-friendly mode fallback as the manual backup.
     */
    fun writeBackup(context: Context): Boolean {
        val uri = backupUri(context) ?: return false
        if (NotesStore.load(context).isEmpty()) return false
        val bytes = NotesStore.exportJson(context).toByteArray(Charsets.UTF_8)
        for (mode in listOf("w", "wt", "wa")) {
            try {
                val out = context.contentResolver.openOutputStream(uri, mode)
                    ?: continue
                out.use {
                    it.write(bytes)
                    it.flush()
                }
                return true
            } catch (e: Exception) {
                // Try the next mode; a revoked permission fails all of them.
            }
        }
        return false
    }
}

/** Weekly alarm target: back up if due, then re-arm for next week. */
class AutoBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext
        Thread {
            try {
                if (AutoBackup.isDue(appContext) &&
                    AutoBackup.writeBackup(appContext)
                ) {
                    appContext.getSharedPreferences("auto_backup", Context.MODE_PRIVATE)
                        .edit()
                        .putLong("last_backup_at", System.currentTimeMillis())
                        .apply()
                }
            } finally {
                AutoBackup.schedule(appContext)
                pending.finish()
            }
        }.start()
    }
}
