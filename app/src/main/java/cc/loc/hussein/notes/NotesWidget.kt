package cc.loc.hussein.notes

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews

/**
 * Home-screen widget: dark rounded card with a + New note button and the
 * latest pinned/recent notes. Tapping a note opens it in the app (the app
 * lock and per-note lock still apply); locked notes show only 🔒 + title.
 */
class NotesWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildViews(context))
        }
    }

    companion object {
        private val ROW_IDS = intArrayOf(
            R.id.widgetNote0, R.id.widgetNote1, R.id.widgetNote2, R.id.widgetNote3
        )

        /** Refreshes every placed widget; call after notes change. */
        fun updateAll(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, NotesWidget::class.java)
                )
                if (ids.isEmpty()) return
                val views = buildViews(context)
                for (id in ids) manager.updateAppWidget(id, views)
            } catch (e: Exception) {
                // No widget host / not placed: nothing to update.
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            // Strings in the app's chosen language, not just the system one.
            val localized = LocaleHelper.wrap(context)
            val views = RemoteViews(context.packageName, R.layout.widget_notes)
            views.setTextViewText(
                R.id.widgetTitle, localized.getString(R.string.app_name)
            )
            views.setTextViewText(
                R.id.widgetEmpty, localized.getString(R.string.widget_empty)
            )

            // + button: straight into a new note (after the app lock).
            views.setOnClickPendingIntent(
                R.id.widgetNew,
                activityIntent(context, newNote = true, noteId = null, request = 7001)
            )
            // Tapping the header area opens the app.
            views.setOnClickPendingIntent(
                R.id.widgetTitle,
                activityIntent(context, newNote = false, noteId = null, request = 7002)
            )

            val notes = NotesStore.sorted(NotesStore.active(NotesStore.load(context)))
                .take(ROW_IDS.size)
            views.setViewVisibility(
                R.id.widgetEmpty,
                if (notes.isEmpty()) View.VISIBLE else View.GONE
            )
            for (i in ROW_IDS.indices) {
                val note = notes.getOrNull(i)
                if (note == null) {
                    views.setViewVisibility(ROW_IDS[i], View.GONE)
                } else {
                    views.setViewVisibility(ROW_IDS[i], View.VISIBLE)
                    val prefix = when {
                        note.isLocked -> "🔒 "
                        note.pinned -> "📌 "
                        else -> ""
                    }
                    views.setTextViewText(
                        ROW_IDS[i],
                        prefix + note.title.ifBlank {
                            localized.getString(R.string.untitled)
                        }
                    )
                    views.setOnClickPendingIntent(
                        ROW_IDS[i],
                        activityIntent(
                            context, newNote = false, noteId = note.id,
                            request = 7100 + i
                        )
                    )
                }
            }
            return views
        }

        private fun activityIntent(
            context: Context,
            newNote: Boolean,
            noteId: String?,
            request: Int
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (newNote) putExtra(MainActivity.EXTRA_NEW_NOTE, true)
                if (noteId != null) {
                    putExtra(MainActivity.EXTRA_OPEN_NOTE_ID, noteId)
                }
                // Distinct data URI per target so PendingIntents never merge.
                data = Uri.parse(
                    "novanotes://widget/" +
                        (noteId ?: if (newNote) "new" else "home")
                )
            }
            return PendingIntent.getActivity(
                context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
