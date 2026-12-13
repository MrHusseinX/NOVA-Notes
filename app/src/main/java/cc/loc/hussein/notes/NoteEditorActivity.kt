package cc.loc.hussein.notes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** Create / edit one note. Auto-saves on every change and on pause. */
class NoteEditorActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private lateinit var titleInput: EditText
    private lateinit var bodyInput: EditText
    private lateinit var charCount: TextView
    private lateinit var editorDate: TextView
    private lateinit var linkChips: LinearLayout
    private lateinit var btnPin: Button

    private var notes: MutableList<Note> = mutableListOf()
    private var note: Note? = null
    private var loading = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)

        titleInput = findViewById(R.id.titleInput)
        bodyInput = findViewById(R.id.bodyInput)
        charCount = findViewById(R.id.charCount)
        editorDate = findViewById(R.id.editorDate)
        linkChips = findViewById(R.id.linkChips)
        btnPin = findViewById(R.id.btnPin)

        notes = NotesStore.load(this)
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        note = notes.firstOrNull { it.id == noteId }

        val current = note
        if (current != null) {
            titleInput.setText(current.title)
            bodyInput.setText(current.body)
        } else {
            bodyInput.requestFocus()
        }
        loading = false
        updateMeta()
        updatePinButton()
        updateLinkChips()

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!loading) {
                    persist()
                    updateMeta()
                    updateLinkChips()
                }
            }
        }
        titleInput.addTextChangedListener(watcher)
        bodyInput.addTextChangedListener(watcher)

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        btnPin.setOnClickListener {
            ensureNote()
            note?.let {
                it.pinned = !it.pinned
                it.updatedAt = System.currentTimeMillis()
                NotesStore.save(this, notes)
                updatePinButton()
                Toast.makeText(
                    this,
                    if (it.pinned) R.string.pinned else R.string.unpin,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyNote() }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareNote() }
        findViewById<Button>(R.id.btnDelete).setOnClickListener { confirmDelete() }
    }

    override fun onPause() {
        super.onPause()
        if (!loading) persist()
    }

    private fun ensureNote(): Note {
        var current = note
        if (current == null) {
            val now = System.currentTimeMillis()
            current = Note(
                id = UUID.randomUUID().toString(),
                title = "",
                body = "",
                pinned = false,
                createdAt = now,
                updatedAt = now
            )
            notes.add(current)
            note = current
        }
        return current
    }

    /** Auto-save. A brand-new note that stays completely empty is not kept. */
    private fun persist() {
        val title = titleInput.text.toString()
        val body = bodyInput.text.toString()
        if (note == null && title.isBlank() && body.isBlank()) return
        val current = ensureNote()
        if (current.title != title || current.body != body) {
            current.title = title
            current.body = body
            current.updatedAt = System.currentTimeMillis()
        }
        if (current.title.isBlank() && current.body.isBlank()) {
            notes.removeAll { it.id == current.id }
            note = null
        }
        NotesStore.save(this, notes)
    }

    private fun updateMeta() {
        val count = titleInput.text.length + bodyInput.text.length
        charCount.text = getString(R.string.characters, count)
        val updated = note?.updatedAt
        editorDate.text = if (updated != null) {
            val date = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT
            ).format(Date(updated))
            getString(R.string.edited, date)
        } else {
            getString(R.string.new_note)
        }
    }

    private fun updatePinButton() {
        val pinned = note?.pinned == true
        btnPin.alpha = if (pinned) 1f else 0.45f
        btnPin.contentDescription = getString(if (pinned) R.string.unpin else R.string.pin)
    }

    /** Tappable link chips under the title for every link in the body. */
    private fun updateLinkChips() {
        val links = NotesStore.extractLinks(bodyInput.text.toString())
        linkChips.removeAllViews()
        linkChips.visibility = if (links.isEmpty()) View.GONE else View.VISIBLE
        val density = resources.displayMetrics.density
        for (link in links) {
            val chip = TextView(this).apply {
                text = NotesStore.linkLabel(link)
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.accent))
                textSize = 13f
                setBackgroundResource(R.drawable.chip_bg)
                setPadding(
                    (14 * density).toInt(), (8 * density).toInt(),
                    (14 * density).toInt(), (8 * density).toInt()
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * density).toInt() }
                setOnClickListener { openLink(link) }
                setOnLongClickListener {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("link", link))
                    Toast.makeText(
                        this@NoteEditorActivity, R.string.copied, Toast.LENGTH_SHORT
                    ).show()
                    true
                }
            }
            linkChips.addView(chip)
        }
    }

    private fun noteText(): String {
        val title = titleInput.text.toString().trim()
        val body = bodyInput.text.toString().trim()
        return listOf(title, body).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun copyNote() {
        val text = noteText()
        if (text.isEmpty()) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("note", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareNote() {
        val text = noteText()
        if (text.isEmpty()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, titleInput.text.toString().trim())
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete() {
        val current = note
        if (current == null) {
            finish()
            return
        }
        val title = current.title.ifBlank { getString(R.string.untitled) }
        ThemedDialog.confirm(
            activity = this,
            title = getString(R.string.delete_title),
            message = getString(R.string.delete_message, title),
            positiveText = getString(R.string.delete),
            negativeText = getString(R.string.cancel),
            destructive = true,
            onPositive = {
                notes.removeAll { it.id == current.id }
                NotesStore.save(this, notes)
                note = null
                loading = true // stop onPause from re-saving the deleted note
                finish()
            }
        )
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
    }
}
