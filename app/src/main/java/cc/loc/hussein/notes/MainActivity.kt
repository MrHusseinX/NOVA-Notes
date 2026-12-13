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
import android.graphics.BitmapFactory
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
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
    /** "" = all categories; otherwise preset key or custom category text. */
    private var selectedCategory = ""
    /** "all" / "code" / "links" search type filter. */
    private var typeFilter = "all"
    private var pendingOpenNoteId: String? = null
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
            visibleNotes.getOrNull(position)?.let { showNoteMenu(it) }
            true
        }

        pendingOpenNoteId = intent.getStringExtra(EXTRA_OPEN_NOTE_ID)
        buildTypeChips()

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
        buildCategoryChips()
        refreshList()
        AutoBackup.checkDue(this)
        val openId = pendingOpenNoteId
        if (openId != null) {
            pendingOpenNoteId = null
            if (allNotes.any { it.id == openId }) openEditor(openId)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingOpenNoteId = intent.getStringExtra(EXTRA_OPEN_NOTE_ID)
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
        // Returning from a system file picker (backup/import) is not
        // "leaving the app": never re-lock for it, however long it took.
        if (unlockedAt > 0L && pickerReturnAt > backgroundedAt &&
            now - pickerReturnAt < PICKER_SUPPRESS_MS
        ) {
            unlockedAt = now
            backgroundedAt = 0L
            return false
        }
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
            markPickerReturn()
            startActivityForResult(intent, REQUEST_IMPORT)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        markPickerReturn()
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

    /** Long-press menu on a note card: Copy / Pin / Delete. */
    private fun showNoteMenu(note: Note) {
        ThemedDialog.options(
            activity = this,
            title = note.title.ifBlank { getString(R.string.untitled) },
            items = listOf(
                getString(R.string.copy) to { copyNote(note) },
                getString(if (note.pinned) R.string.unpin else R.string.pin) to {
                    togglePin(note)
                },
                getString(R.string.delete) to { confirmDelete(note) }
            ),
            destructiveIndex = 2
        )
    }

    private fun togglePin(note: Note) {
        note.pinned = !note.pinned
        NotesStore.save(this, allNotes)
        refreshList()
    }

    private fun confirmDelete(note: Note) {
        val title = note.title.ifBlank { getString(R.string.untitled) }
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.delete_title),
            message = getString(R.string.delete_message, title),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            destructive = true,
            onPositive = {
                ReminderScheduler.cancel(this, note.id)
                NotesStore.deleteNoteImages(this, note)
                allNotes.removeAll { it.id == note.id }
                NotesStore.save(this, allNotes)
                refreshList()
                Toast.makeText(this, R.string.note_deleted, Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun refreshList() {
        visibleNotes = NotesStore.sorted(allNotes.filter { note ->
            (query.isEmpty() ||
                note.title.contains(query, ignoreCase = true) ||
                note.body.contains(query, ignoreCase = true)) &&
                (selectedCategory.isEmpty() || note.category == selectedCategory) &&
                when (typeFilter) {
                    "code" -> note.blocks.any { it.type == "code" }
                    "links" -> NotesStore.extractLinks(note.body).isNotEmpty()
                    else -> true
                }
        })
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
        notesCount.text = getString(R.string.notes_count, allNotes.size)
        emptyText.visibility = if (visibleNotes.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = getString(
            if (query.isEmpty() && selectedCategory.isEmpty() && typeFilter == "all") {
                R.string.no_notes
            } else {
                R.string.no_results
            }
        )
        listView.visibility = if (visibleNotes.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun chipButton(label: String, selected: Boolean, onClick: () -> Unit): Button {
        val density = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity, if (selected) R.color.accent else R.color.text
                )
            )
            setBackgroundResource(
                if (selected) R.drawable.fmt_btn_active else R.drawable.btn_ghost
            )
            stateListAnimator = null
            setPadding((16 * density).toInt(), 0, (16 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, (40 * density).toInt()
            ).apply { marginEnd = (8 * density).toInt() }
            setOnClickListener { onClick() }
        }
    }

    private fun buildCategoryChips() {
        val container = findViewById<LinearLayout>(R.id.categoryChips)
        container.removeAllViews()
        val present = linkedSetOf<String>()
        // Presets that are in use first, then custom categories in use.
        for (preset in Categories.PRESETS) {
            if (allNotes.any { it.category == preset }) present.add(preset)
        }
        for (note in allNotes) {
            if (note.category.isNotEmpty()) present.add(note.category)
        }
        if (selectedCategory.isNotEmpty() && selectedCategory !in present) {
            selectedCategory = ""
        }
        container.addView(
            chipButton(getString(R.string.category_all), selectedCategory.isEmpty()) {
                selectedCategory = ""
                buildCategoryChips()
                refreshList()
            }
        )
        for (category in present) {
            container.addView(
                chipButton(
                    "🏷 " + Categories.label(this, category),
                    selectedCategory == category
                ) {
                    selectedCategory = category
                    buildCategoryChips()
                    refreshList()
                }
            )
        }
    }

    private fun buildTypeChips() {
        val container = findViewById<LinearLayout>(R.id.typeChips)
        container.removeAllViews()
        val options = listOf(
            "all" to R.string.filter_all,
            "code" to R.string.filter_code,
            "links" to R.string.filter_links
        )
        for ((value, labelRes) in options) {
            container.addView(
                chipButton(getString(labelRes), typeFilter == value) {
                    typeFilter = value
                    buildTypeChips()
                    refreshList()
                }
            )
        }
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

            // Click handling on the card root itself: focusable child buttons
            // (copy/delete) can stop ListView from dispatching item clicks,
            // so tapping anywhere on the card must open the editor here.
            view.setOnClickListener { openEditor(note.id) }
            view.setOnLongClickListener {
                showNoteMenu(note)
                true
            }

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
            view.findViewById<ImageButton>(R.id.noteDelete).setOnClickListener {
                confirmDelete(note)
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

            val thumb = view.findViewById<ImageView>(R.id.noteThumb)
            val firstImage = note.blocks.firstOrNull { it.type == "image" }
            if (firstImage == null) {
                thumb.visibility = View.GONE
                thumb.setImageBitmap(null)
            } else {
                try {
                    val f = NotesStore.imageFile(this@MainActivity, firstImage.content)
                    val bitmap = if (f.exists()) {
                        BitmapFactory.decodeFile(f.absolutePath)
                    } else null
                    if (bitmap != null) {
                        thumb.setImageBitmap(bitmap)
                        thumb.visibility = View.VISIBLE
                    } else {
                        thumb.visibility = View.GONE
                    }
                } catch (e: Exception) {
                    thumb.visibility = View.GONE
                }
            }

            val categoryChip = view.findViewById<TextView>(R.id.noteCategoryChip)
            if (note.category.isEmpty()) {
                categoryChip.visibility = View.GONE
            } else {
                categoryChip.visibility = View.VISIBLE
                categoryChip.text = "🏷 " + Categories.label(this@MainActivity, note.category)
            }

            val reminderView = view.findViewById<TextView>(R.id.noteReminder)
            if (note.reminderAt > System.currentTimeMillis()) {
                reminderView.visibility = View.VISIBLE
                reminderView.text = "⏰ " + DateFormat.getDateTimeInstance(
                    DateFormat.SHORT, DateFormat.SHORT
                ).format(Date(note.reminderAt))
            } else {
                reminderView.visibility = View.GONE
            }

            val date = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT
            ).format(Date(note.updatedAt))
            view.findViewById<TextView>(R.id.noteDate).text = date
            return view
        }
    }

    companion object {
        const val EXTRA_OPEN_NOTE_ID = "open_note_id"
        private const val LOCK_GRACE_MS = 5_000L
        private const val REQUEST_IMPORT = 41

        var unlockedAt = 0L
        var backgroundedAt = 0L

        /** Last time a system file picker was launched / returned from. */
        var pickerReturnAt = 0L
        private const val PICKER_SUPPRESS_MS = 180_000L

        fun markPickerReturn() {
            pickerReturnAt = SystemClock.elapsedRealtime()
            if (unlockedAt > 0L) unlockedAt = pickerReturnAt
        }
    }
}
