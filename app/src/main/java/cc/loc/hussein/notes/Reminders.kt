package cc.loc.hussein.notes

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/** Schedules / cancels per-note reminder alarms. */
object ReminderScheduler {

    fun schedule(context: Context, note: Note) {
        cancel(context, note.id)
        if (note.reminderAt <= System.currentTimeMillis()) return
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(context, note)
        try {
            val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, note.reminderAt, pending
                )
            } else {
                // No exact-alarm permission: inexact fallback still fires,
                // possibly a few minutes late while the phone sleeps.
                alarm.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, note.reminderAt, pending
                )
            }
        } catch (e: SecurityException) {
            try {
                alarm.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, note.reminderAt, pending
                )
            } catch (ignored: Exception) {
            }
        } catch (e: Exception) {
            // Alarm service unavailable: reminder stays stored on the note.
        }
    }

    fun cancel(context: Context, noteId: String) {
        try {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(context, ReminderReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context, requestCode(noteId), intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                alarm.cancel(pending)
                pending.cancel()
            }
        } catch (e: Exception) {
        }
    }

    /** Re-arms every future reminder (used after reboot). */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        for (note in NotesStore.load(context)) {
            if (!note.isTrashed && note.reminderAt > now) schedule(context, note)
        }
    }

    /**
     * Human countdown to a reminder, e.g. "in 25m", "in 2h 15m",
     * "tomorrow", "in 3d". Empty when the time already passed.
     */
    fun countdown(context: Context, reminderAt: Long): String {
        val diffMs = reminderAt - System.currentTimeMillis()
        if (diffMs <= 0) return ""
        val localized = LocaleHelper.wrap(context)
        val totalMinutes = (diffMs / 60_000L).toInt()
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        val days = hours / 24
        return when {
            totalMinutes < 1 -> localized.getString(R.string.reminder_in_soon)
            hours < 1 -> localized.getString(R.string.reminder_in_minutes, minutes)
            hours < 24 && minutes == 0 ->
                localized.getString(R.string.reminder_in_hours, hours)
            hours < 24 -> localized.getString(
                R.string.reminder_in_hours_minutes, hours, minutes
            )
            days == 1 -> localized.getString(R.string.reminder_tomorrow)
            else -> localized.getString(R.string.reminder_in_days, days)
        }
    }

    private fun requestCode(noteId: String): Int =
        (noteId.hashCode() and 0x3FFFFFFF) + 1000

    private fun pendingIntent(context: Context, note: Note): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_NOTE_ID, note.id)
            putExtra(ReminderReceiver.EXTRA_TITLE, note.title)
        }
        return PendingIntent.getBroadcast(
            context, requestCode(note.id), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** Fires at the reminder time and posts the notification. */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID) ?: return
        val note = NotesStore.load(context).firstOrNull { it.id == noteId }
        // A trashed note's reminder never notifies.
        if (note?.isTrashed == true) return
        val title = note?.title?.ifBlank { null }
            ?: intent.getStringExtra(EXTRA_TITLE)?.ifBlank { null }
            ?: context.getString(R.string.untitled)
        // A locked note's body stays hidden in the notification too.
        val body = if (note?.isLocked == true) {
            context.getString(R.string.note_locked_preview)
        } else {
            note?.body?.trim()?.lineSequence()?.firstOrNull { it.isNotBlank() }
                ?: context.getString(R.string.reminder_notification_text)
        }

        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.reminder_channel),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_NOTE_ID, noteId)
        }
        val pending = PendingIntent.getActivity(
            context, noteId.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("⏰ $title")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            manager.notify(noteId.hashCode(), notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted: nothing to show.
        }

        // One-shot: clear the stored reminder so it does not re-arm.
        if (note != null && note.reminderAt != 0L) {
            val notes = NotesStore.load(context)
            notes.firstOrNull { it.id == noteId }?.let {
                it.reminderAt = 0L
                NotesStore.save(context, notes)
            }
        }
    }

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_TITLE = "note_title"
        private const val CHANNEL_ID = "reminders"
    }
}

/** Re-arms reminders and the weekly auto-backup after a reboot. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        NotesStore.purgeExpiredTrash(context)
        ReminderScheduler.rescheduleAll(context)
        AutoBackup.schedule(context)
    }
}
