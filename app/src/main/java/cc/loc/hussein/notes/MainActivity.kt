package cc.loc.hussein.notes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private lateinit var notesCount: TextView
    private lateinit var searchInput: EditText

    private var allNotes: MutableList<Note> = mutableListOf()
    private var visibleNotes: List<Note> = emptyList()
    private var query = ""
    private var appliedLanguage: String? = null
    private var lockLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        listView = findViewById(R.id.notesList)
        emptyText = findViewById(R.id.emptyText)
        notesCount = findViewById(R.id.notesCount)
        searchInput = findViewById(R.id.searchInput)

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnNewNote).setOnClickListener {
            openEditor(null)
        }
        findViewById<Button>(R.id.btnImport).setOnClickListener {
            importFile()
        }

        listView.adapter = NotesAdapter()
        listView.setOnItemClickListener { _, _, position, _ ->
            visibleNotes.getOrNull(position)?.let { openEditor(it.id) }
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            visibleNotes.getOrNull(position)?.let { copyNote(it) }
            true
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim().orEmpty()
                refreshList()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        val lang = LocaleHelper.language(this)
        if (appliedLanguage == null) {
            appliedLanguage = lang
        } else if (appliedLanguage != lang) {
            appliedLanguage = lang
            recreate()
            return
        }
        if (checkLock()) return
        allNotes = NotesStore.load(this)
        refreshList()
    }

    override fun onStop() {
        super.onStop()
        if (unlockedAt > 0L) backgroundedAt = SystemClock.elapsedRealtime()
        lockLaunched = false
    }

    /** Returns true if the lock screen was launched and UI should stay hidden. */
    private fun checkLock(): Boolean {
        if (lockLaunched) return true
        if (!LockStore.hasPin(this)) {
            launchLock(LockActivity.MODE_SETUP)
            return true
        }
        val now = SystemClock.elapsedRealtime()
        val needsLock = unlockedAt == 0L ||
            (backgroundedAt > unlockedAt && now - backgroundedAt > LOCK_GRACE_MS)
        if (needsLock) {
            launchLock(LockActivity.MODE_UNLOCK)
            return true
        }
        return false
    }

    private fun launchLock(mode: String) {
        lockLaunched = true
        val intent = Intent(this, LockActivity::class.java)
        intent.putExtra(LockActivity.EXTRA_MODE, mode)
        startActivity(intent)
    }

    /** Pick a .txt/.md file; it is arranged into text/code sections. */
    private fun importFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "text/markdown", "text/x-markdown",
                    "application/octet-stream")
            )
        }
        try {
            startActivityForResult(intent, REQUEST_IMPORT)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            var fileName = "Imported"
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    cursor.getString(idx)?.let { fileName = it }
                }
            }
            val text = contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }.orEmpty()
            if (text.isBlank()) {
                Toast.makeText(this, R.string.import_empty, Toast.LENGTH_SHORT).show()
                return
            }
            val note = ImportParser.parse(fileName, text)
            allNotes = NotesStore.load(this)
            allNotes.add(0, note)
            NotesStore.save(this, allNotes)
            refreshList()
            val textCount = note.blocks.count { it.type == "text" }
            val codeCount = note.blocks.count { it.type == "code" }
            Toast.makeText(
                this,
                getString(R.string.import_done, textCount, codeCount),
                Toast.LENGTH_LONG
            ).show()
            openEditor(note.id)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openEditor(noteId: String?) {
        val intent = Intent(this, NoteEditorActivity::class.java)
        if (noteId != null) intent.putExtra(NoteEditorActivity.EXTRA_NOTE_ID, noteId)
        startActivity(intent)
    }

    private fun noteText(note: Note): String =
        listOf(note.title.trim(), note.body.trim())
            .filter { it.isNotEmpty() }.joinToString("\n\n")

    private fun copyToClipboard(text: String) {
        if (text.isEmpty()) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("note", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun copyNote(note: Note) = copyToClipboard(noteText(note))

    private fun refreshList() {
        visibleNotes = if (query.isEmpty()) {
            NotesStore.sorted(allNotes)
        } else {
            NotesStore.sorted(allNotes.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.body.contains(query, ignoreCase = true)
            })
        }
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
        notesCount.text = getString(R.string.notes_count, allNotes.size)
        emptyText.visibility = if (visibleNotes.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = getString(
            if (query.isEmpty()) R.string.no_notes else R.string.no_results
        )
        listView.visibility = if (visibleNotes.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    private inner class NotesAdapter : BaseAdapter() {
        override fun getCount(): Int = visibleNotes.size
        override fun getItem(position: Int): Note = visibleNotes[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@MainActivity)
                .inflate(R.layout.item_note, parent, false)
            val note = visibleNotes[position]

            view.findViewById<TextView>(R.id.noteTitle).text =
                note.title.ifBlank { getString(R.string.untitled) }
            view.findViewById<TextView>(R.id.notePin).visibility =
                if (note.pinned) View.VISIBLE else View.GONE

            val bodyView = view.findViewById<TextView>(R.id.noteBody)
            bodyView.text = note.body.trim()
            bodyView.visibility = if (note.body.isBlank()) View.GONE else View.VISIBLE

            view.findViewById<ImageButton>(R.id.noteCopy).setOnClickListener {
                copyNote(note)
            }

            val chip = view.findViewById<TextView>(R.id.noteLinkChip)
            val links = NotesStore.extractLinks(note.body)
            if (links.isEmpty()) {
                chip.visibility = View.GONE
            } else {
                chip.visibility = View.VISIBLE
                chip.text = NotesStore.linkLabel(links.first()) +
                    if (links.size > 1) "  +${links.size - 1}" else ""
                chip.setOnClickListener { openLink(links.first()) }
                chip.setOnLongClickListener {
                    copyToClipboard(links.joinToString("\n"))
                    true
                }
            }

            val date = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT
            ).format(Date(note.updatedAt))
            view.findViewById<TextView>(R.id.noteDate).text = date
            return view
        }
    }

    companion object {
        private const val LOCK_GRACE_MS = 5_000L
        private const val REQUEST_IMPORT = 41

        var unlockedAt = 0L
        var backgroundedAt = 0L
    }
}
