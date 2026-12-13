package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * Trash: deleted notes wait here for 30 days, then are purged for good.
 * Restore brings a note back; delete-forever and empty-trash remove
 * notes (and their image files) permanently.
 */
class TrashActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private lateinit var listView: ListView
    private lateinit var emptyState: View
    private lateinit var btnEmptyTrash: Button
    private var allNotes: MutableList<Note> = mutableListOf()
    private var trashNotes: List<Note> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trash)

        listView = findViewById(R.id.trashList)
        emptyState = findViewById(R.id.trashEmptyState)
        btnEmptyTrash = findViewById(R.id.btnEmptyTrash)
        listView.adapter = TrashAdapter()

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        btnEmptyTrash.setOnClickListener { confirmEmptyTrash() }
    }

    override fun onResume() {
        super.onResume()
        NotesStore.purgeExpiredTrash(this)
        reload()
    }

    private fun reload() {
        allNotes = NotesStore.load(this)
        trashNotes = NotesStore.trashed(allNotes)
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
        emptyState.visibility = if (trashNotes.isEmpty()) View.VISIBLE else View.GONE
        listView.visibility = if (trashNotes.isEmpty()) View.GONE else View.VISIBLE
        btnEmptyTrash.visibility = if (trashNotes.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun restore(note: Note) {
        note.deletedAt = 0L
        // A restored reminder in the future re-arms; a past one stays off.
        if (note.reminderAt > System.currentTimeMillis()) {
            ReminderScheduler.schedule(this, note)
        }
        NotesStore.save(this, allNotes)
        NotesWidget.updateAll(this)
        Haptics.tap(listView)
        Toast.makeText(this, R.string.trash_restored, Toast.LENGTH_SHORT).show()
        reload()
    }

    private fun confirmDeleteForever(note: Note) {
        val title = note.title.ifBlank { getString(R.string.untitled) }
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.trash_delete_forever_title),
            message = getString(R.string.trash_delete_forever_message, title),
            positiveText = getString(R.string.trash_delete_forever),
            negativeText = getString(R.string.cancel),
            destructive = true,
            onPositive = {
                deleteForever(listOf(note))
                Toast.makeText(
                    this, R.string.trash_deleted_forever, Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    private fun confirmEmptyTrash() {
        if (trashNotes.isEmpty()) return
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.trash_empty_title),
            message = getString(R.string.trash_empty_message, trashNotes.size),
            positiveText = getString(R.string.trash_empty),
            negativeText = getString(R.string.cancel),
            destructive = true,
            onPositive = {
                deleteForever(trashNotes)
                Toast.makeText(
                    this, R.string.trash_emptied, Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    private fun deleteForever(notes: List<Note>) {
        val ids = notes.map { it.id }.toSet()
        for (note in notes) {
            ReminderScheduler.cancel(this, note.id)
            NotesStore.deleteNoteImages(this, note)
        }
        allNotes.removeAll { it.id in ids }
        NotesStore.save(this, allNotes)
        NotesWidget.updateAll(this)
        Haptics.confirm(listView)
        reload()
    }

    private fun daysLeftText(note: Note): String {
        val remainingMs = note.deletedAt + NotesStore.TRASH_KEEP_MS -
            System.currentTimeMillis()
        val days = ((remainingMs + 24L * 60 * 60 * 1000 - 1) /
            (24L * 60 * 60 * 1000)).toInt().coerceAtLeast(0)
        return when {
            days <= 0 -> getString(R.string.trash_days_left_today)
            days == 1 -> getString(R.string.trash_days_left_one)
            else -> getString(R.string.trash_days_left, days)
        }
    }

    private inner class TrashAdapter : BaseAdapter() {
        override fun getCount(): Int = trashNotes.size
        override fun getItem(position: Int): Note = trashNotes[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@TrashActivity)
                .inflate(R.layout.item_trash, parent, false)
            val note = trashNotes[position]

            val lockPrefix = if (note.isLocked) "🔒 " else ""
            view.findViewById<TextView>(R.id.trashTitle).text =
                lockPrefix + note.title.ifBlank { getString(R.string.untitled) }

            val bodyView = view.findViewById<TextView>(R.id.trashBody)
            if (note.isLocked) {
                // Locked notes keep their body hidden even in the trash.
                bodyView.text = getString(R.string.note_locked_preview)
                bodyView.visibility = View.VISIBLE
            } else {
                bodyView.text = note.body.trim()
                bodyView.visibility =
                    if (note.body.isBlank()) View.GONE else View.VISIBLE
            }

            view.findViewById<TextView>(R.id.trashMeta).text = daysLeftText(note)
            view.findViewById<Button>(R.id.btnRestore).setOnClickListener {
                restore(note)
            }
            view.findViewById<Button>(R.id.btnDeleteForever).setOnClickListener {
                confirmDeleteForever(note)
            }
            return view
        }
    }
}
