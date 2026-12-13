package cc.loc.hussein.notes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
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
    private lateinit var emptyState: View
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
    private var pendingNewNote = false
    private var pendingUnlockNoteId: String? = null

    /** Refreshes reminder countdowns once a minute while visible. */
    private val handler = Handler(Looper.getMainLooper())
    private val countdownTick = object : Runnable {
        override fun run() {
            if (visibleNotes.any { it.reminderAt > System.currentTimeMillis() }) {
                refreshList()
            }
            handler.postDelayed(this, 60_000L)
        }
    }
    private var appliedLanguage: String? = null
    private var lockLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        listView = findViewById(R.id.notesList)
        emptyState = findViewById(R.id.emptyState)
        emptyText = findViewById(R.id.emptyText)
        notesCount = findViewById(R.id.notesCount)
        searchInput = findViewById(R.id.searchInput)

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            Haptics.tap(it)
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnTrash).setOnClickListener {
            Haptics.tap(it)
            startActivity(Intent(this, TrashActivity::class.java))
        }
        findViewById<Button>(R.id.btnNewNote).setOnClickListener {
            Haptics.tap(it)
            showCreateSheet()
        }

        listView.adapter = NotesAdapter()
        listView.setOnItemClickListener { _, _, position, _ ->
            visibleNotes.getOrNull(position)?.let { openNote(it) }
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            visibleNotes.getOrNull(position)?.let { showNoteMenu(it) }
            true
        }

        pendingOpenNoteId = intent.getStringExtra(EXTRA_OPEN_NOTE_ID)
        pendingNewNote = intent.getBooleanExtra(EXTRA_NEW_NOTE, false)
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
        NotesStore.purgeExpiredTrash(this)
        allNotes = NotesStore.load(this)
        buildCategoryChips()
        refreshList()
        AutoBackup.checkDue(this)
        NotesWidget.updateAll(this)
        handler.removeCallbacks(countdownTick)
        handler.postDelayed(countdownTick, 60_000L)
        val openId = pendingOpenNoteId
        if (openId != null) {
            pendingOpenNoteId = null
            allNotes.firstOrNull { it.id == openId && !it.isTrashed }
                ?.let { openNote(it) }
        } else if (pendingNewNote) {
            pendingNewNote = false
            openEditor(null)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(countdownTick)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingOpenNoteId = intent.getStringExtra(EXTRA_OPEN_NOTE_ID)
        pendingNewNote = intent.getBooleanExtra(EXTRA_NEW_NOTE, false)
    }

    override fun onStop() {
        super.onStop()
        lockLaunched = false
    }

    /**
     * Lock is asked ONLY once per process: on cold start / process restart.
     * Once unlocked, internal navigation (settings, editor, system pickers)
     * and backgrounding/returning while the process is alive never re-lock.
     * Returns true if the lock screen was launched and UI should stay hidden.
     */
    private fun checkLock(): Boolean {
        if (unlockedThisProcess) return false
        if (lockLaunched) return true
        launchLock(
            if (LockStore.hasPin(this)) LockActivity.MODE_UNLOCK
            else LockActivity.MODE_SETUP
        )
        return true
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
        if (requestCode == REQUEST_UNLOCK_NOTE) {
            val noteId = pendingUnlockNoteId
            pendingUnlockNoteId = null
            if (resultCode == RESULT_OK && noteId != null) openEditor(noteId)
            return
        }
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
            NotesWidget.updateAll(this)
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

    /** Opens a note; a locked note asks for its own PIN/fingerprint first. */
    private fun openNote(note: Note) {
        if (note.isLocked) {
            pendingUnlockNoteId = note.id
            val intent = Intent(this, NoteLockActivity::class.java).apply {
                putExtra(NoteLockActivity.EXTRA_MODE, NoteLockActivity.MODE_UNLOCK)
                putExtra(NoteLockActivity.EXTRA_NOTE_ID, note.id)
            }
            startActivityForResult(intent, REQUEST_UNLOCK_NOTE)
        } else {
            openEditor(note.id)
        }
    }

    private fun openEditor(noteId: String?, startMode: String? = null) {
        val intent = Intent(this, NoteEditorActivity::class.java)
        if (noteId != null) intent.putExtra(NoteEditorActivity.EXTRA_NOTE_ID, noteId)
        if (startMode != null) {
            intent.putExtra(NoteEditorActivity.EXTRA_START_MODE, startMode)
        }
        startActivity(intent)
    }

    /**
     * Clean bottom-sheet create menu from the blue + button:
     * new note / import file / code note / checklist.
     */
    private fun showCreateSheet() {
        val dialog = android.app.Dialog(this, R.style.Theme_Notes_Sheet)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.bottom_sheet_create)
        dialog.setCancelable(true)
        dialog.window?.apply {
            setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            )
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setGravity(android.view.Gravity.BOTTOM)
            setDimAmount(0.55f)
        }
        fun row(id: Int, action: () -> Unit) {
            dialog.findViewById<View>(id).setOnClickListener {
                dialog.dismiss()
                action()
            }
        }
        row(R.id.rowNewNote) { openEditor(null) }
        row(R.id.rowImport) { importFile() }
        row(R.id.rowCodeNote) {
            openEditor(null, NoteEditorActivity.START_CODE)
        }
        row(R.id.rowChecklist) {
            openEditor(null, NoteEditorActivity.START_CHECKLIST)
        }
        dialog.show()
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
        Haptics.tap(listView)
        val items = if (note.isLocked) {
            // Locked: no copy — the body stays hidden until unlocked.
            listOf<Pair<String, () -> Unit>>(
                getString(R.string.note_unlock_open) to { openNote(note) },
                getString(if (note.pinned) R.string.unpin else R.string.pin) to {
                    togglePin(note)
                },
                getString(R.string.delete) to { confirmDelete(note) }
            )
        } else {
            listOf<Pair<String, () -> Unit>>(
                getString(R.string.copy) to { copyNote(note) },
                getString(if (note.pinned) R.string.unpin else R.string.pin) to {
                    togglePin(note)
                },
                getString(R.string.delete) to { confirmDelete(note) }
            )
        }
        ThemedDialog.options(
            activity = this,
            title = note.title.ifBlank { getString(R.string.untitled) },
            items = items,
            destructiveIndex = items.lastIndex
        )
    }

    private fun togglePin(note: Note) {
        note.pinned = !note.pinned
        NotesStore.save(this, allNotes)
        NotesWidget.updateAll(this)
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
                // To the trash for 30 days — images are kept for restore.
                ReminderScheduler.cancel(this, note.id)
                note.deletedAt = System.currentTimeMillis()
                NotesStore.save(this, allNotes)
                NotesWidget.updateAll(this)
                buildCategoryChips()
                refreshList()
                Haptics.confirm(listView)
                Toast.makeText(this, R.string.note_deleted, Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun refreshList() {
        val activeNotes = NotesStore.active(allNotes)
        visibleNotes = NotesStore.sorted(activeNotes.filter { note ->
            // Locked notes match by title only; their body stays hidden.
            (query.isEmpty() ||
                note.title.contains(query, ignoreCase = true) ||
                (!note.isLocked && note.body.contains(query, ignoreCase = true))) &&
                (selectedCategory.isEmpty() || note.category == selectedCategory) &&
                when (typeFilter) {
                    "code" -> !note.isLocked && note.blocks.any { it.type == "code" }
                    "links" -> !note.isLocked &&
                        NotesStore.extractLinks(note.body).isNotEmpty()
                    else -> true
                }
        })
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
        notesCount.text = getString(R.string.notes_count, activeNotes.size)
        emptyState.visibility = if (visibleNotes.isEmpty()) View.VISIBLE else View.GONE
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
        val activeNotes = NotesStore.active(allNotes)
        // Presets that are in use first, then custom categories in use.
        for (preset in Categories.PRESETS) {
            if (activeNotes.any { it.category == preset }) present.add(preset)
        }
        for (note in activeNotes) {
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

    private class NoteHolder(view: View) {
        val title: TextView = view.findViewById(R.id.noteTitle)
        val pin: TextView = view.findViewById(R.id.notePin)
        val body: TextView = view.findViewById(R.id.noteBody)
        val copy: ImageButton = view.findViewById(R.id.noteCopy)
        val delete: ImageButton = view.findViewById(R.id.noteDelete)
        val linkChip: TextView = view.findViewById(R.id.noteLinkChip)
        val thumb: ImageView = view.findViewById(R.id.noteThumb)
        val categoryChip: TextView = view.findViewById(R.id.noteCategoryChip)
        val reminder: TextView = view.findViewById(R.id.noteReminder)
        val date: TextView = view.findViewById(R.id.noteDate)
    }

    private inner class NotesAdapter : BaseAdapter() {
        override fun getCount(): Int = visibleNotes.size
        override fun getItem(position: Int): Note = visibleNotes[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view: View
            val holder: NoteHolder
            if (convertView == null) {
                view = LayoutInflater.from(this@MainActivity)
                    .inflate(R.layout.item_note, parent, false)
                holder = NoteHolder(view)
                view.tag = holder
            } else {
                view = convertView
                holder = view.tag as NoteHolder
            }
            val note = visibleNotes[position]
            val locked = note.isLocked

            // Click handling on the card root itself: focusable child buttons
            // (copy/delete) can stop ListView from dispatching item clicks,
            // so tapping anywhere on the card must open the note here.
            view.setOnClickListener { openNote(note) }
            view.setOnLongClickListener {
                showNoteMenu(note)
                true
            }

            holder.title.text = (if (locked) "🔒 " else "") +
                note.title.ifBlank { getString(R.string.untitled) }
            holder.pin.visibility = if (note.pinned) View.VISIBLE else View.GONE

            if (locked) {
                // Body, thumbnail, links and copy stay hidden until unlocked.
                holder.body.text = getString(R.string.note_locked_preview)
                holder.body.visibility = View.VISIBLE
                holder.copy.visibility = View.GONE
                holder.linkChip.visibility = View.GONE
                holder.thumb.visibility = View.GONE
                holder.thumb.setImageBitmap(null)
            } else {
                holder.body.text = note.body.trim()
                holder.body.visibility =
                    if (note.body.isBlank()) View.GONE else View.VISIBLE
                holder.copy.visibility = View.VISIBLE
                holder.copy.setOnClickListener {
                    Haptics.tap(it)
                    copyNote(note)
                }

                val links = NotesStore.extractLinks(note.body)
                if (links.isEmpty()) {
                    holder.linkChip.visibility = View.GONE
                } else {
                    holder.linkChip.visibility = View.VISIBLE
                    holder.linkChip.text = NotesStore.linkLabel(links.first()) +
                        if (links.size > 1) "  +${links.size - 1}" else ""
                    holder.linkChip.setOnClickListener { openLink(links.first()) }
                    holder.linkChip.setOnLongClickListener {
                        copyToClipboard(links.joinToString("\n"))
                        true
                    }
                }

                val firstImage = note.blocks.firstOrNull { it.type == "image" }
                val bitmap = firstImage?.let {
                    ImageLoader.load(
                        NotesStore.imageFile(this@MainActivity, it.content), 720
                    )
                }
                if (bitmap != null) {
                    holder.thumb.setImageBitmap(bitmap)
                    holder.thumb.visibility = View.VISIBLE
                } else {
                    holder.thumb.visibility = View.GONE
                    holder.thumb.setImageBitmap(null)
                }
            }

            holder.delete.setOnClickListener { confirmDelete(note) }

            if (note.category.isEmpty()) {
                holder.categoryChip.visibility = View.GONE
            } else {
                holder.categoryChip.visibility = View.VISIBLE
                holder.categoryChip.text =
                    "🏷 " + Categories.label(this@MainActivity, note.category)
            }

            if (note.reminderAt > System.currentTimeMillis()) {
                holder.reminder.visibility = View.VISIBLE
                val countdown = ReminderScheduler.countdown(
                    this@MainActivity, note.reminderAt
                )
                val date = DateFormat.getDateTimeInstance(
                    DateFormat.SHORT, DateFormat.SHORT
                ).format(Date(note.reminderAt))
                holder.reminder.text = if (countdown.isEmpty()) {
                    "⏰ $date"
                } else {
                    "⏰ $countdown · $date"
                }
            } else {
                holder.reminder.visibility = View.GONE
            }

            holder.date.text = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT
            ).format(Date(note.updatedAt))
            return view
        }
    }

    companion object {
        const val EXTRA_OPEN_NOTE_ID = "open_note_id"
        const val EXTRA_NEW_NOTE = "new_note"
        private const val REQUEST_IMPORT = 41
        private const val REQUEST_UNLOCK_NOTE = 42

        /**
         * Process-scoped: false on cold start / after the process is killed,
         * true once the user has unlocked (or set up the PIN) in this process.
         * Never reset while the process lives, so the lock shows only when
         * the app is opened, not when moving around inside it.
         */
        var unlockedThisProcess = false
    }
}
