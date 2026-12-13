package cc.loc.hussein.notes

import android.app.Activity
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.MotionEvent
import android.provider.MediaStore
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID

/**
 * Create / edit one note with rich-text formatting.
 * Auto-saves on every change and on pause; spans persist as HTML
 * (see [RichText]) alongside the plain text used for search/copy.
 */
class NoteEditorActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private lateinit var titleInput: EditText
    /** Currently focused text block (formatting target). */
    private lateinit var bodyInput: RichEditText
    private lateinit var blocksContainer: LinearLayout
    private lateinit var editorScroll: ScrollView
    private var activeIsCode = false

    private class BlockView(
        val type: String,
        val edit: EditText,
        val root: View,
        val header: View
    )
    private val blockViews = mutableListOf<BlockView>()
    private lateinit var charCount: TextView
    private lateinit var editorDate: TextView
    private lateinit var linkChips: LinearLayout
    private lateinit var categoryChip: TextView
    private lateinit var reminderChip: TextView
    private var pendingCameraFile: File? = null
    private lateinit var btnUndo: Button
    private lateinit var btnRedo: Button

    private var notes: MutableList<Note> = mutableListOf()
    private var note: Note? = null
    /** True when the note already existed on disk when the editor opened. */
    private var existedAtLoad = false
    private var loading = true
    private var suppress = false

    /** Styles toggled with no selection/word: applied to the next typed text. */
    private val pending = mutableSetOf<Fmt>()

    // Undo/redo snapshots of (title, bodyHtml, selection).
    private data class Snapshot(
        val title: String,
        val blocksJson: String,
        val activeIndex: Int,
        val selStart: Int,
        val selEnd: Int
    )
    private val undoStack = mutableListOf<Snapshot>()
    private var undoIndex = -1
    private val handler = Handler(Looper.getMainLooper())
    private val snapshotRunnable = Runnable { pushSnapshot() }

    private class FmtButton(
        val button: Button,
        val kind: Fmt?,
        val listKind: String? // "bullet" / "numbered" / "check" / null
    )
    private val fmtButtons = mutableListOf<FmtButton>()

    // Last body insertion, captured for pending styles + list continuation.
    private var insertStart = -1
    private var insertCount = 0
    private var insertedText = ""
    private var applyingAutoList = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)

        titleInput = findViewById(R.id.titleInput)
        blocksContainer = findViewById(R.id.blocksContainer)
        editorScroll = findViewById(R.id.editorScroll)
        charCount = findViewById(R.id.charCount)
        editorDate = findViewById(R.id.editorDate)
        linkChips = findViewById(R.id.linkChips)
        categoryChip = findViewById(R.id.categoryChip)
        reminderChip = findViewById(R.id.reminderChip)
        btnUndo = findViewById(R.id.btnUndo)
        btnRedo = findViewById(R.id.btnRedo)

        notes = NotesStore.load(this)
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        note = notes.firstOrNull { it.id == noteId && !it.isTrashed }
        existedAtLoad = note != null

        val current = note
        if (current != null) {
            titleInput.setText(current.title)
            rebuildBlocks(current.blocks)
        } else {
            when (intent.getStringExtra(EXTRA_START_MODE)) {
                START_CODE -> {
                    rebuildBlocks(
                        listOf(NoteBlock("code", ""), NoteBlock("text", ""))
                    )
                    blockViews.firstOrNull { it.type == "code" }?.edit?.requestFocus()
                }
                START_CHECKLIST -> {
                    rebuildBlocks(listOf(NoteBlock("text", "☐ ")))
                    bodyInput.requestFocus()
                    bodyInput.setSelection(bodyInput.text?.length ?: 0)
                }
                else -> {
                    rebuildBlocks(listOf(NoteBlock("text", "")))
                    bodyInput.requestFocus()
                }
            }
        }
        loading = false
        buildFormatBar()
        updateMeta()
        updateLinkChips()
        pushSnapshot()
        updateToolbar()

        // Gentle fade/slide-in, Muse style.
        val root = findViewById<View>(R.id.editorRoot)
        root.alpha = 0f
        root.translationY = 24f * resources.displayMetrics.density
        root.animate().alpha(1f).translationY(0f).setDuration(260).start()

        titleInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!loading && !suppress) {
                    persist(); updateMeta(); scheduleSnapshot()
                }
            }
        })
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnOverflow).setOnClickListener { showOverflowMenu() }
        findViewById<Button>(R.id.btnAddSection).setOnClickListener { showAddSectionMenu() }
        titleInput.setOnLongClickListener { copyNote(); true }
        categoryChip.setOnClickListener { pickCategory() }
        reminderChip.setOnClickListener { pickReminder() }
        updateMetaChips()
        btnUndo.setOnClickListener { undo() }
        btnRedo.setOnClickListener { redo() }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(snapshotRunnable)
        if (!loading) {
            persist()
            NotesWidget.updateAll(this)
        }
    }

    // ---------- Blocks (text / code sections) ----------

    private fun rebuildBlocks(blocks: List<NoteBlock>) {
        blocksContainer.removeAllViews()
        blockViews.clear()
        val list = if (blocks.isEmpty()) listOf(NoteBlock("text", "")) else blocks
        for (block in list) createBlockView(block.type, block.content, -1)
        if (blockViews.none { it.type == "text" }) {
            createBlockView("text", "", -1)
        }
        // Formatting target starts as the first text block.
        val firstText = blockViews.first { it.type == "text" }
        bodyInput = firstText.edit as RichEditText
        activeIsCode = false
        updateBlockHeaders()
    }

    private fun createBlockView(type: String, content: String, index: Int): BlockView {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (type == "code") {
                setBackgroundResource(R.drawable.code_bg)
                setPadding(dp(14), dp(6), dp(14), dp(10))
            } else {
                // Clean body: no card box around text / image sections.
                setPadding(0, dp(2), 0, dp(2))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = getString(
                when (type) {
                    "code" -> R.string.code_block
                    "image" -> R.string.image_block
                    else -> R.string.text_block
                }
            )
            setTextColor(
                ContextCompat.getColor(
                    this@NoteEditorActivity,
                    if (type == "text") R.color.muted else R.color.accent
                )
            )
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        header.addView(label)

        val edit: EditText = if (type == "image") {
            // Hidden holder for the image file name; the picture itself is
            // shown in an ImageView below the header.
            EditText(this).apply {
                setText(content)
                visibility = View.GONE
            }
        } else if (type == "code") {
            EditText(this).apply {
                setText(content)
                typeface = Typeface.MONOSPACE
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
                setHintTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.muted))
                hint = getString(R.string.code_hint)
                setBackgroundColor(0)
                gravity = Gravity.TOP or Gravity.START
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setHorizontallyScrolling(true)
                setLineSpacing(0f, 1.35f)
                minLines = 2
            }
        } else {
            RichEditText(this).apply {
                setText(RichText.fromHtml(content), TextView.BufferType.SPANNABLE)
                textSize = 17f
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
                setHintTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.muted))
                hint = getString(R.string.body_hint)
                setBackgroundColor(0)
                gravity = Gravity.TOP or Gravity.START
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                setLineSpacing(0f, 1.45f)
                minLines = 3
            }
        }
        edit.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        lateinit var blockView: BlockView
        if (type == "code") {
            val copyBtn = Button(this).apply {
                contentDescription = getString(R.string.copy_code)
                isAllCaps = false
                setBackgroundResource(R.drawable.fmt_btn_active)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_copy, 0, 0, 0)
                stateListAnimator = null
                minWidth = dp(36)
                minimumWidth = dp(36)
                setPadding(dp(8), 0, dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setOnClickListener {
                    val code = edit.text.toString()
                    if (code.isNotEmpty()) {
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("code", code))
                        Toast.makeText(
                            this@NoteEditorActivity, R.string.copied, Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            header.addView(copyBtn)
        }
        val deleteBtn = Button(this).apply {
            text = "✕"
            contentDescription = getString(R.string.delete_block)
            isAllCaps = false
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.muted))
            setBackgroundResource(R.drawable.fmt_btn_bg)
            stateListAnimator = null
            minWidth = dp(36)
            minimumWidth = dp(36)
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                marginStart = dp(6)
            }
            setOnClickListener { deleteBlock(blockView) }
        }
        header.addView(deleteBtn)

        root.addView(header)
        if (type == "image") {
            val imageView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(240)
                ).apply { topMargin = dp(8) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = getString(R.string.image_block)
                try {
                    val f = NotesStore.imageFile(this@NoteEditorActivity, content)
                    ImageLoader.load(f, 1080)?.let { setImageBitmap(it) }
                } catch (e: Exception) {
                }
                setOnClickListener {
                    val intent = Intent(
                        this@NoteEditorActivity, ImageViewerActivity::class.java
                    )
                    intent.putExtra(ImageViewerActivity.EXTRA_IMAGE_NAME, content)
                    startActivity(intent)
                }
            }
            root.addView(imageView)
        }
        root.addView(edit)
        blockView = BlockView(type, edit, root, header)

        edit.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                if (type == "text") {
                    bodyInput = edit as RichEditText
                    activeIsCode = false
                } else {
                    activeIsCode = true
                }
                if (!loading) updateToolbar()
            }
        }
        if (edit is RichEditText) {
            edit.onSelectionChanged = { _, _ ->
                if (!loading && bodyInput === edit) updateToolbar()
            }
            edit.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP && bodyInput === edit) {
                    toggleCheckboxAtTouch(event)
                }
                false
            }
        }
        attachBlockWatcher(blockView)

        if (index in 0 until blockViews.size) {
            blockViews.add(index, blockView)
            blocksContainer.addView(root, index)
        } else {
            blockViews.add(blockView)
            blocksContainer.addView(root)
        }
        updateBlockHeaders()
        return blockView
    }

    private fun attachBlockWatcher(blockView: BlockView) {
        blockView.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (blockView.type == "text") {
                    insertStart = start
                    insertCount = count
                    insertedText = if (count > 0 && s != null && start + count <= s.length) {
                        s.subSequence(start, start + count).toString()
                    } else ""
                }
            }
            override fun afterTextChanged(s: Editable?) {
                if (loading || suppress) return
                if (blockView.type == "text") {
                    bodyInput = blockView.edit as RichEditText
                    if (!applyingAutoList) {
                        applyPendingStyles()
                        continueListIfNeeded()
                    }
                }
                persist(); updateMeta(); updateLinkChips(); scheduleSnapshot()
                updateToolbar()
            }
        })
    }

    /** A lone text block needs no header; sections get headers. */
    private fun updateBlockHeaders() {
        val single = blockViews.size == 1 && blockViews[0].type == "text"
        for (bv in blockViews) {
            bv.header.visibility = if (single) View.GONE else View.VISIBLE
        }
    }

    private fun addBlock(type: String) {
        flushSnapshot()
        val activeIndex = blockViews.indexOfFirst { it.edit.hasFocus() }
        val insertAt = if (activeIndex >= 0) activeIndex + 1 else blockViews.size
        val bv = createBlockView(type, "", insertAt)
        bv.edit.requestFocus()
        if (type == "text") {
            bodyInput = bv.edit as RichEditText
            activeIsCode = false
        } else {
            activeIsCode = true
        }
        editorScroll.post { editorScroll.fullScroll(View.FOCUS_DOWN) }
        persist(); updateMeta(); pushSnapshot(); updateToolbar()
    }

    private fun deleteBlock(blockView: BlockView) {
        flushSnapshot()
        if (blockView.type == "image") {
            try {
                NotesStore.imageFile(this, blockView.edit.text.toString()).delete()
            } catch (e: Exception) {
            }
        }
        if (blockViews.size == 1 && blockView.type != "image") {
            blockView.edit.setText("")
        } else {
            blockViews.remove(blockView)
            blocksContainer.removeView(blockView.root)
            if (blockViews.none { it.type == "text" }) {
                createBlockView("text", "", -1)
            }
            val firstText = blockViews.first { it.type == "text" }
            bodyInput = firstText.edit as RichEditText
            activeIsCode = false
        }
        updateBlockHeaders()
        persist(); updateMeta(); updateLinkChips(); pushSnapshot(); updateToolbar()
    }

    /** Current blocks as stored in the note JSON. */
    private fun collectBlocks(): MutableList<NoteBlock> =
        blockViews.map { bv ->
            when (bv.type) {
                "code", "image" -> NoteBlock(bv.type, bv.edit.text.toString())
                else -> NoteBlock("text", RichText.toHtml(bv.edit.text))
            }
        }.toMutableList()

    private fun allPlainText(): String =
        blockViews.filter { it.type != "image" }
            .joinToString("\n\n") { it.edit.text.toString() }

    // ---------- Format bar ----------

    private fun buildFormatBar() {
        val bar = findViewById<LinearLayout>(R.id.formatBar)
        fun add(
            label: CharSequence, descRes: Int, kind: Fmt?, listKind: String?,
            action: () -> Unit
        ) {
            val density = resources.displayMetrics.density
            val button = Button(this).apply {
                text = label
                contentDescription = getString(descRes)
                isAllCaps = false
                textSize = 15f
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
                setBackgroundResource(R.drawable.fmt_btn_bg)
                stateListAnimator = null
                minWidth = (38 * density).toInt()
                minimumWidth = (38 * density).toInt()
                minHeight = (38 * density).toInt()
                minimumHeight = (38 * density).toInt()
                setPadding(
                    (10 * density).toInt(), 0, (10 * density).toInt(), 0
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (38 * density).toInt()
                ).apply { marginEnd = (5 * density).toInt() }
                setOnTouchListener { v, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN ->
                            v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    }
                    false
                }
                setOnClickListener { action() }
            }
            bar.addView(button)
            fmtButtons.add(FmtButton(button, kind, listKind))
        }

        fun styled(label: String, span: Any): CharSequence =
            SpannableString(label).apply {
                setSpan(span, 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }

        add(styled("B", StyleSpan(Typeface.BOLD)), R.string.format_bold, Fmt.BOLD, null) {
            toggleFormat(Fmt.BOLD)
        }
        add(styled("I", StyleSpan(Typeface.ITALIC)), R.string.format_italic, Fmt.ITALIC, null) {
            toggleFormat(Fmt.ITALIC)
        }
        add(styled("U", UnderlineSpan()), R.string.format_underline, Fmt.UNDERLINE, null) {
            toggleFormat(Fmt.UNDERLINE)
        }
        add(styled("S", StrikethroughSpan()), R.string.format_strike, Fmt.STRIKE, null) {
            toggleFormat(Fmt.STRIKE)
        }
        add(
            SpannableString("H").apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(1.25f), 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            },
            R.string.format_heading, Fmt.HEADING, null
        ) { toggleFormat(Fmt.HEADING) }
        add("•", R.string.format_bullet, null, "bullet") { toggleList("bullet") }
        add("1.", R.string.format_numbered, null, "numbered") { toggleList("numbered") }
        add("☐", R.string.format_checklist, null, "check") { toggleList("check") }
        add(
            styled("A", BackgroundColorSpan(RichText.HIGHLIGHT_COLOR)),
            R.string.format_highlight, Fmt.HIGHLIGHT, null
        ) { toggleFormat(Fmt.HIGHLIGHT) }
        add(
            styled("A", ForegroundColorSpan(RichText.TEXT_COLOR)),
            R.string.format_color, Fmt.COLOR, null
        ) { toggleFormat(Fmt.COLOR) }
        add("✕", R.string.format_clear, null, null) { clearFormatting() }
    }

    private fun updateToolbar() {
        findViewById<LinearLayout>(R.id.formatBar).alpha =
            if (activeIsCode) 0.35f else 1f
        val text = bodyInput.text
        val s = bodyInput.selectionStart.coerceIn(0, text.length)
        val e = bodyInput.selectionEnd.coerceIn(0, text.length)
        val line = lineTextAt(s)
        for (fb in fmtButtons) {
            val active = when {
                fb.kind != null -> fb.kind in pending || isActive(fb.kind, s, e)
                fb.listKind == "bullet" -> line.startsWith("• ")
                fb.listKind == "numbered" -> NUMBERED_REGEX.containsMatchIn(line)
                fb.listKind == "check" -> line.startsWith("☐ ") || line.startsWith("☑ ")
                else -> false
            }
            fb.button.setBackgroundResource(
                if (active) R.drawable.fmt_btn_active else R.drawable.fmt_btn_bg
            )
            fb.button.setTextColor(
                ContextCompat.getColor(
                    this, if (active) R.color.accent else R.color.text
                )
            )
        }
        btnUndo.alpha = if (undoIndex > 0) 1f else 0.35f
        btnRedo.alpha = if (undoIndex < undoStack.size - 1) 1f else 0.35f
    }

    // ---------- Formatting operations ----------

    private fun toggleFormat(kind: Fmt) {
        if (activeIsCode) return
        flushSnapshot()
        val text = bodyInput.text
        if (kind == Fmt.HEADING) {
            toggleHeading()
            afterFormat()
            return
        }
        var s = bodyInput.selectionStart.coerceIn(0, text.length)
        var e = bodyInput.selectionEnd.coerceIn(0, text.length)
        if (s == e) {
            val word = wordRange(s)
            if (word == null) {
                // Nothing to format yet: style the next typed text.
                if (kind in pending) pending.remove(kind) else pending.add(kind)
                updateToolbar()
                return
            }
            s = word.first; e = word.second
        }
        if (isActive(kind, s, e)) removeFormat(kind, s, e) else applyFormat(kind, s, e)
        afterFormat()
    }

    private fun toggleHeading() {
        val text = bodyInput.text
        val s = bodyInput.selectionStart.coerceIn(0, text.length)
        val e = bodyInput.selectionEnd.coerceIn(0, text.length)
        val start = lineStart(s)
        val end = lineEnd(maxOf(s, e - 1).coerceAtLeast(s))
        if (end <= start) {
            // Empty line: heading style for the next typed text.
            if (Fmt.HEADING in pending) {
                pending.remove(Fmt.HEADING); pending.remove(Fmt.BOLD)
            } else {
                pending.add(Fmt.HEADING); pending.add(Fmt.BOLD)
            }
            return
        }
        if (isActive(Fmt.HEADING, start, end)) {
            removeFormat(Fmt.HEADING, start, end)
            removeFormat(Fmt.BOLD, start, end)
        } else {
            applyFormat(Fmt.HEADING, start, end)
            applyFormat(Fmt.BOLD, start, end)
        }
    }

    private fun applyFormat(kind: Fmt, s: Int, e: Int) {
        removeFormat(kind, s, e)
        bodyInput.text.setSpan(
            RichText.newSpan(kind), s, e, Spannable.SPAN_EXCLUSIVE_INCLUSIVE
        )
    }

    /** Removes [kind] from [s, e), keeping any parts outside the range. */
    private fun removeFormat(kind: Fmt, s: Int, e: Int) {
        val text = bodyInput.text
        val spans = text.getSpans(s, e, RichText.spanClass(kind))
        for (span in spans) {
            if (!RichText.matches(span, kind)) continue
            val spanStart = text.getSpanStart(span)
            val spanEnd = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            if (spanStart < s) {
                RichText.clone(span)?.let { text.setSpan(it, spanStart, s, flags) }
            }
            if (spanEnd > e) {
                RichText.clone(span)?.let { text.setSpan(it, e, spanEnd, flags) }
            }
        }
    }

    private fun isActive(kind: Fmt, s: Int, e: Int): Boolean {
        val text = bodyInput.text
        if (text.isEmpty()) return false
        // For a bare cursor, look at the character before it (or after).
        val from = if (s == e) maxOf(0, s - 1) else s
        val to = if (s == e) minOf(text.length, maxOf(s, 1)) else e
        if (from >= to) return false
        return text.getSpans(from, to, RichText.spanClass(kind)).any { span ->
            RichText.matches(span, kind) &&
                text.getSpanStart(span) <= from && text.getSpanEnd(span) >= to
        }
    }

    private fun clearFormatting() {
        if (activeIsCode) return
        flushSnapshot()
        val text = bodyInput.text
        var s = bodyInput.selectionStart.coerceIn(0, text.length)
        var e = bodyInput.selectionEnd.coerceIn(0, text.length)
        if (s == e) { s = 0; e = text.length }
        for (kind in Fmt.values()) removeFormat(kind, s, e)
        pending.clear()
        // Also strip list/checklist prefixes on the touched lines.
        val lines = linesInRange(s, e).reversed()
        for ((lineStart, lineEnd) in lines) {
            val line = text.subSequence(lineStart, lineEnd).toString()
            val prefixLen = prefixLength(line)
            if (prefixLen > 0) text.delete(lineStart, lineStart + prefixLen)
        }
        bodyInput.setSelection(
            s.coerceIn(0, text.length), e.coerceIn(0, text.length)
        )
        afterFormat()
    }

    private fun afterFormat() {
        persist(); updateMeta(); updateLinkChips()
        pushSnapshot()
        updateToolbar()
    }

    private fun applyPendingStyles() {
        if (pending.isEmpty() || insertCount <= 0) return
        if (insertedText == "\n") return
        val text = bodyInput.text
        val s = insertStart.coerceIn(0, text.length)
        val e = (insertStart + insertCount).coerceIn(s, text.length)
        if (e <= s) return
        for (kind in pending) {
            text.setSpan(
                RichText.newSpan(kind), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    // ---------- Lists & checklist ----------

    private fun toggleList(listKind: String) {
        if (activeIsCode) return
        flushSnapshot()
        val text = bodyInput.text
        val s = bodyInput.selectionStart.coerceIn(0, text.length)
        val e = bodyInput.selectionEnd.coerceIn(0, text.length)
        val lines = linesInRange(s, e)
        var delta = 0
        when (listKind) {
            "bullet" -> {
                val allBullets = lines.all {
                    text.subSequence(it.first, it.second).startsWith("• ")
                }
                for ((ls, _) in lines.reversed()) {
                    if (allBullets) {
                        text.delete(ls, ls + 2); delta -= 2
                    } else {
                        text.insert(ls, "• "); delta += 2
                    }
                }
            }
            "numbered" -> {
                val allNumbered = lines.all {
                    NUMBERED_REGEX.containsMatchIn(
                        text.subSequence(it.first, it.second).toString()
                    )
                }
                if (allNumbered) {
                    for ((ls, le) in lines.reversed()) {
                        val line = text.subSequence(ls, le).toString()
                        val len = NUMBERED_REGEX.find(line)?.value?.length ?: 0
                        if (len > 0) { text.delete(ls, ls + len); delta -= len }
                    }
                } else {
                    var n = lines.size
                    for ((ls, _) in lines.reversed()) {
                        val prefix = "$n. "
                        text.insert(ls, prefix); delta += prefix.length
                        n--
                    }
                }
            }
            "check" -> {
                val allChecked = lines.all {
                    val line = text.subSequence(it.first, it.second).toString()
                    line.startsWith("☐ ") || line.startsWith("☑ ")
                }
                for ((ls, le) in lines.reversed()) {
                    val line = text.subSequence(ls, le).toString()
                    when {
                        line.startsWith("☐ ") ->
                            text.replace(ls, ls + 1, "☑")
                        line.startsWith("☑ ") ->
                            text.replace(ls, ls + 1, "☐")
                        !allChecked -> {
                            text.insert(ls, "☐ "); delta += 2
                        }
                    }
                }
            }
        }
        val newS = (s + if (s > 0) delta else 0).coerceIn(0, text.length)
        val newE = (e + delta).coerceIn(newS, text.length)
        bodyInput.setSelection(newS, newE)
        afterFormat()
    }

    /** Enter at the end of a list item starts the next item automatically. */
    private fun continueListIfNeeded() {
        if (insertedText != "\n" || insertStart < 0) return
        val text = bodyInput.text
        val newlinePos = insertStart
        if (newlinePos > text.length - 1) return
        val ls = lineStart(newlinePos)
        val prevLine = text.subSequence(ls, newlinePos).toString()
        val prefixLen = prefixLength(prevLine)
        if (prefixLen == 0) return
        applyingAutoList = true
        try {
            if (prevLine.length == prefixLen) {
                // Empty item + Enter: exit the list.
                text.delete(ls, newlinePos + 1)
                bodyInput.setSelection(ls.coerceIn(0, text.length))
            } else {
                val next = when {
                    prevLine.startsWith("• ") -> "• "
                    prevLine.startsWith("☐ ") || prevLine.startsWith("☑ ") -> "☐ "
                    else -> {
                        val n = NUMBERED_REGEX.find(prevLine)
                            ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        "${n + 1}. "
                    }
                }
                text.insert(newlinePos + 1, next)
                bodyInput.setSelection(
                    (newlinePos + 1 + next.length).coerceIn(0, text.length)
                )
            }
        } finally {
            applyingAutoList = false
        }
    }

    /** Tapping the ☐/☑ at a line start toggles it. */
    private fun toggleCheckboxAtTouch(event: MotionEvent) {
        val text = bodyInput.text
        if (text.isEmpty()) return
        val offset = bodyInput.getOffsetForPosition(event.x, event.y)
            .coerceIn(0, text.length)
        val ls = lineStart(offset)
        if (offset - ls > 1) return
        val line = lineTextAt(ls)
        if (line.startsWith("☐ ") || line.startsWith("☑ ")) {
            flushSnapshot()
            text.replace(ls, ls + 1, if (line.startsWith("☐")) "☑" else "☐")
            afterFormat()
        }
    }

    private fun prefixLength(line: String): Int = when {
        line.startsWith("• ") || line.startsWith("☐ ") || line.startsWith("☑ ") -> 2
        else -> NUMBERED_REGEX.find(line)?.value?.length ?: 0
    }

    // ---------- Text helpers ----------

    private fun lineStart(pos: Int): Int {
        val text = bodyInput.text
        var i = pos.coerceIn(0, text.length)
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    private fun lineEnd(pos: Int): Int {
        val text = bodyInput.text
        var i = pos.coerceIn(0, text.length)
        while (i < text.length && text[i] != '\n') i++
        return i
    }

    private fun lineTextAt(pos: Int): String {
        val text = bodyInput.text
        if (text.isEmpty()) return ""
        return text.subSequence(lineStart(pos), lineEnd(pos)).toString()
    }

    private fun linesInRange(s: Int, e: Int): List<Pair<Int, Int>> {
        val lines = mutableListOf<Pair<Int, Int>>()
        var ls = lineStart(s)
        val lastEnd = lineEnd(maxOf(s, e - 1).coerceAtLeast(s))
        while (true) {
            val le = lineEnd(ls)
            lines.add(ls to le)
            if (le >= lastEnd || le >= bodyInput.text.length) break
            ls = le + 1
        }
        return lines
    }

    private fun wordRange(pos: Int): Pair<Int, Int>? {
        val text = bodyInput.text
        if (text.isEmpty()) return null
        var s = pos.coerceIn(0, text.length)
        var e = s
        while (s > 0 && !text[s - 1].isWhitespace()) s--
        while (e < text.length && !text[e].isWhitespace()) e++
        return if (e > s) s to e else null
    }

    // ---------- Undo / redo ----------

    private fun currentSnapshot(): Snapshot {
        val array = JSONArray()
        for (b in collectBlocks()) {
            array.put(JSONObject().put("type", b.type).put("content", b.content))
        }
        val activeIndex = blockViews.indexOfFirst { it.edit.hasFocus() }
        val activeEdit = blockViews.getOrNull(activeIndex)?.edit
        return Snapshot(
            title = titleInput.text.toString(),
            blocksJson = array.toString(),
            activeIndex = activeIndex,
            selStart = activeEdit?.selectionStart ?: 0,
            selEnd = activeEdit?.selectionEnd ?: 0
        )
    }

    private fun scheduleSnapshot() {
        handler.removeCallbacks(snapshotRunnable)
        handler.postDelayed(snapshotRunnable, 700)
    }

    private fun flushSnapshot() {
        handler.removeCallbacks(snapshotRunnable)
        pushSnapshot()
    }

    private fun pushSnapshot() {
        val snap = currentSnapshot()
        val top = undoStack.getOrNull(undoIndex)
        if (top != null && top.title == snap.title && top.blocksJson == snap.blocksJson) {
            updateToolbar()
            return
        }
        while (undoStack.size > undoIndex + 1) {
            undoStack.removeAt(undoStack.size - 1)
        }
        undoStack.add(snap)
        undoIndex = undoStack.size - 1
        if (undoStack.size > 100) {
            undoStack.removeAt(0)
            undoIndex--
        }
        updateToolbar()
    }

    private fun undo() {
        flushSnapshot()
        if (undoIndex <= 0) return
        undoIndex--
        restoreSnapshot(undoStack[undoIndex])
    }

    private fun redo() {
        if (undoIndex >= undoStack.size - 1) return
        undoIndex++
        restoreSnapshot(undoStack[undoIndex])
    }

    private fun restoreSnapshot(snap: Snapshot) {
        suppress = true
        titleInput.setText(snap.title)
        val blocks = mutableListOf<NoteBlock>()
        try {
            val array = JSONArray(snap.blocksJson)
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                blocks.add(
                    NoteBlock(
                        o.optString("type").let {
                            if (it == "code" || it == "image") it else "text"
                        },
                        o.optString("content", "")
                    )
                )
            }
        } catch (e: Exception) {
            blocks.add(NoteBlock("text", ""))
        }
        rebuildBlocks(blocks)
        val target = blockViews.getOrNull(snap.activeIndex)
        if (target != null) {
            target.edit.requestFocus()
            if (target.type == "text") {
                bodyInput = target.edit as RichEditText
                activeIsCode = false
            } else {
                activeIsCode = true
            }
            val len = target.edit.text.length
            target.edit.setSelection(
                snap.selStart.coerceIn(0, len), snap.selEnd.coerceIn(0, len)
            )
        }
        suppress = false
        pending.clear()
        persist(); updateMeta(); updateLinkChips(); updateToolbar()
    }

    // ---------- Note persistence & actions ----------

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
        val blocks = collectBlocks()
        val body = allPlainText()
        val html = blocks.joinToString("<br><br>") { block ->
            when (block.type) {
                "code" -> "<pre>" + RichText.escapeHtml(block.content) + "</pre>"
                "image" -> "[image]"
                else -> block.content
            }
        }
        val hasImage = blocks.any { it.type == "image" }
        val hasMeta = note?.category?.isNotEmpty() == true ||
            (note?.reminderAt ?: 0L) > 0L
        if (note == null && title.isBlank() && body.isBlank() && !hasImage) return
        val current = ensureNote()
        if (current.title != title || current.body != body ||
            current.bodyHtml != html || current.blocks != blocks
        ) {
            current.title = title
            current.body = body
            current.bodyHtml = html
            current.blocks = blocks
            current.updatedAt = System.currentTimeMillis()
        }
        if (current.title.isBlank() && current.body.isBlank() && !hasImage && !hasMeta &&
            !current.isLocked
        ) {
            ReminderScheduler.cancel(this, current.id)
            if (existedAtLoad) {
                // An existing note emptied by accident goes to the trash,
                // where it can be restored for 30 days.
                current.deletedAt = System.currentTimeMillis()
            } else {
                notes.removeAll { it.id == current.id }
            }
            note = null
        }
        NotesStore.save(this, notes)
    }

    private fun updateMeta() {
        val allText = titleInput.text.toString() + "\n" + allPlainText()
        val words = allText.split(Regex("\\s+")).count { it.isNotEmpty() }
        val chars = titleInput.text.length + allPlainText().length
        charCount.text = getString(R.string.words_characters, words, chars)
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

    private fun togglePin() {
        ensureNote()
        note?.let {
            it.pinned = !it.pinned
            it.updatedAt = System.currentTimeMillis()
            NotesStore.save(this, notes)
            Toast.makeText(
                this,
                if (it.pinned) R.string.pinned else R.string.unpin,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** Overflow ⋮ menu: all note actions in one clean sheet. */
    private fun showOverflowMenu() {
        val pinned = note?.pinned == true
        val locked = note?.isLocked == true
        val title = titleInput.text.toString().trim()
            .ifBlank { getString(R.string.new_note) }
        val items = mutableListOf<Pair<String, () -> Unit>>(
            getString(R.string.reading_mode) to { openReadingMode() },
            getString(if (pinned) R.string.unpin else R.string.pin) to { togglePin() },
            getString(R.string.category) to { pickCategory() },
            getString(R.string.reminder) to { pickReminder() }
        )
        if (locked) {
            items.add(getString(R.string.note_lock_change) to { setNoteLock() })
            items.add(getString(R.string.note_lock_remove) to { removeNoteLock() })
        } else {
            items.add(getString(R.string.note_lock) to { setNoteLock() })
        }
        items.add(getString(R.string.export_pdf) to { pickPdfAction() })
        items.add(getString(R.string.share) to { shareNote() })
        items.add(getString(R.string.copy) to { copyNote() })
        items.add(getString(R.string.delete) to { confirmDelete() })
        ThemedDialog.options(this, title, items, destructiveIndex = items.lastIndex)
    }

    /** Full-screen clean reading view of this note. */
    private fun openReadingMode() {
        persist()
        val current = note
        if (current == null) {
            Toast.makeText(this, R.string.write_first, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, ReadingActivity::class.java)
        intent.putExtra(ReadingActivity.EXTRA_NOTE_ID, current.id)
        startActivity(intent)
    }

    /** Set / change this note's own PIN (result applied + saved here). */
    private fun setNoteLock() {
        persist()
        val current = note
        if (current == null) {
            Toast.makeText(this, R.string.write_first, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, NoteLockActivity::class.java).apply {
            putExtra(NoteLockActivity.EXTRA_MODE, NoteLockActivity.MODE_SET)
            putExtra(NoteLockActivity.EXTRA_NOTE_ID, current.id)
        }
        startActivityForResult(intent, REQUEST_NOTE_LOCK_SET)
    }

    /** Verify the note PIN, then remove its lock. */
    private fun removeNoteLock() {
        val current = note ?: return
        val intent = Intent(this, NoteLockActivity::class.java).apply {
            putExtra(NoteLockActivity.EXTRA_MODE, NoteLockActivity.MODE_REMOVE)
            putExtra(NoteLockActivity.EXTRA_NOTE_ID, current.id)
        }
        startActivityForResult(intent, REQUEST_NOTE_LOCK_REMOVE)
    }

    /** Blue + button menu: add a text / code / image section. */
    private fun showAddSectionMenu() {
        val items = listOf<Pair<String, () -> Unit>>(
            getString(R.string.add_text_block) to { addBlock("text") },
            getString(R.string.add_code_block) to { addBlock("code") },
            getString(R.string.add_image_block) to { pickImageSource() }
        )
        ThemedDialog.options(this, getString(R.string.add_section), items)
    }

    /** Tappable link chips under the title for every link in the body. */
    private fun updateLinkChips() {
        val links = NotesStore.extractLinks(allPlainText())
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
        val body = allPlainText().trim()
        return listOf(title, body).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun copyNote() {
        val text = noteText()
        if (text.isEmpty()) return
        Haptics.tap(window.decorView)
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
                // To the trash for 30 days — images are kept for restore.
                ReminderScheduler.cancel(this, current.id)
                current.deletedAt = System.currentTimeMillis()
                NotesStore.save(this, notes)
                NotesWidget.updateAll(this)
                note = null
                loading = true // stop onPause from re-saving the deleted note
                Haptics.confirm(window.decorView)
                Toast.makeText(this, R.string.note_deleted, Toast.LENGTH_SHORT).show()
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


    // ---------- Category / reminder / image / PDF ----------

    private fun updateMetaChips() {
        // Small chips under the title, shown only when actually set.
        val category = note?.category.orEmpty()
        if (category.isEmpty()) {
            categoryChip.visibility = View.GONE
        } else {
            categoryChip.visibility = View.VISIBLE
            categoryChip.text = "🏷 " + Categories.label(this, category)
        }
        val reminderAt = note?.reminderAt ?: 0L
        if (reminderAt > System.currentTimeMillis()) {
            val date = DateFormat.getDateTimeInstance(
                DateFormat.SHORT, DateFormat.SHORT
            ).format(Date(reminderAt))
            val countdown = ReminderScheduler.countdown(this, reminderAt)
            reminderChip.visibility = View.VISIBLE
            reminderChip.text = if (countdown.isEmpty()) {
                "⏰ $date"
            } else {
                "⏰ $countdown · $date"
            }
        } else {
            reminderChip.visibility = View.GONE
        }
    }

    private fun pickCategory() {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items.add(getString(R.string.category_none) to { setCategory("") })
        for (preset in Categories.PRESETS) {
            items.add(Categories.label(this, preset) to { setCategory(preset) })
        }
        items.add(getString(R.string.category_custom) to { customCategoryDialog() })
        ThemedDialog.options(this, getString(R.string.category), items)
    }

    private fun setCategory(category: String) {
        val current = ensureNote()
        current.category = category
        current.updatedAt = System.currentTimeMillis()
        persist()
        NotesStore.save(this, notes)
        updateMetaChips()
    }

    private fun customCategoryDialog() {
        val dialog = Dialog(this, R.style.Theme_Notes_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.dialog_glass)
            setPadding(dp(22), dp(22), dp(22), dp(22))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.category_custom)
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
            typeface = Typeface.DEFAULT_BOLD
        })
        val input = EditText(this).apply {
            hint = getString(R.string.category_custom_hint)
            setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
            setHintTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.muted))
            setBackgroundResource(R.drawable.search_bg)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        root.addView(input)
        root.addView(Button(this).apply {
            text = getString(R.string.ok)
            isAllCaps = false
            setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.accent_dark))
            setBackgroundResource(R.drawable.btn_gradient)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50)
            ).apply { topMargin = dp(16) }
            setOnClickListener {
                val name = input.text.toString().trim()
                dialog.dismiss()
                if (name.isNotEmpty()) setCategory(name)
            }
        })
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        )
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.88f).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
        input.requestFocus()
    }

    private fun pickReminder() {
        val existing = note?.reminderAt ?: 0L
        if (existing > System.currentTimeMillis()) {
            ThemedDialog.options(
                this,
                getString(R.string.reminder),
                listOf(
                    getString(R.string.reminder_set) to { reminderDateTimePicker() },
                    getString(R.string.reminder_clear) to { clearReminder() }
                ),
                destructiveIndex = 1
            )
        } else {
            reminderDateTimePicker()
        }
    }

    private fun reminderDateTimePicker() {
        val cal = Calendar.getInstance().apply {
            add(Calendar.HOUR_OF_DAY, 1)
        }
        DatePickerDialog(
            this, R.style.Theme_Notes_Dialog,
            { _, year, month, day ->
                TimePickerDialog(
                    this, R.style.Theme_Notes_Dialog,
                    { _, hour, minute ->
                        val whenCal = Calendar.getInstance().apply {
                            set(year, month, day, hour, minute, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        setReminder(whenCal.timeInMillis)
                    },
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                    true
                ).show()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun setReminder(atMillis: Long) {
        if (atMillis <= System.currentTimeMillis()) {
            Toast.makeText(this, R.string.reminder_cleared, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9001
            )
        }
        val current = ensureNote()
        current.reminderAt = atMillis
        current.updatedAt = System.currentTimeMillis()
        persist()
        NotesStore.save(this, notes)
        ReminderScheduler.schedule(this, current)
        updateMetaChips()
        val date = DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM, DateFormat.SHORT
        ).format(Date(atMillis))
        Toast.makeText(
            this, getString(R.string.reminder_saved, date), Toast.LENGTH_LONG
        ).show()
        if (Build.VERSION.SDK_INT >= 31) {
            val alarm = getSystemService(android.app.AlarmManager::class.java)
            if (alarm != null && !alarm.canScheduleExactAlarms()) {
                Toast.makeText(
                    this, R.string.reminder_exact_fallback, Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun clearReminder() {
        val current = note ?: return
        ReminderScheduler.cancel(this, current.id)
        current.reminderAt = 0L
        NotesStore.save(this, notes)
        updateMetaChips()
        Toast.makeText(this, R.string.reminder_cleared, Toast.LENGTH_SHORT).show()
    }

    private fun pickImageSource() {
        ThemedDialog.options(
            this,
            getString(R.string.add_image_block),
            listOf(
                getString(R.string.image_gallery) to { pickImageFromGallery() },
                getString(R.string.image_camera) to { takePhoto() }
            )
        )
    }

    private fun pickImageFromGallery() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_IMAGE_GALLERY)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.image_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun takePhoto() {
        try {
            val file = File(
                NotesStore.imagesDir(this),
                "img_" + UUID.randomUUID().toString() + ".jpg"
            )
            pendingCameraFile = file
            val uri = FileProvider.getUriForFile(
                this, "cc.loc.hussein.notes.fileprovider", file
            )
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_IMAGE_CAMERA)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.image_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun addImageBlock(fileName: String) {
        flushSnapshot()
        val activeIndex = blockViews.indexOfFirst { it.edit.hasFocus() }
        val insertAt = if (activeIndex >= 0) activeIndex + 1 else blockViews.size
        createBlockView("image", fileName, insertAt)
        editorScroll.post { editorScroll.fullScroll(View.FOCUS_DOWN) }
        persist(); updateMeta(); pushSnapshot(); updateToolbar()
    }

    private fun pickPdfAction() {
        ThemedDialog.options(
            this,
            getString(R.string.export_pdf),
            listOf(
                getString(R.string.pdf_save) to { savePdf() },
                getString(R.string.pdf_share) to { sharePdf() }
            )
        )
    }

    /** Current editor content as a Note for export (saved first). */
    private fun noteForExport(): Note {
        persist()
        return ensureNote()
    }

    private fun pdfFileName(): String {
        val title = titleInput.text.toString().trim()
            .ifBlank { getString(R.string.untitled) }
            .replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim()
            .ifBlank { "note" }
        return "$title.pdf"
    }

    private fun savePdf() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, pdfFileName())
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PDF_SAVE)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun sharePdf() {
        try {
            val bytes = PdfExporter.export(this, noteForExport())
            val file = File(cacheDir, pdfFileName())
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(
                this, "cc.loc.hussein.notes.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, titleInput.text.toString().trim())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.pdf_share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQUEST_IMAGE_CAMERA) {
                pendingCameraFile?.delete()
                pendingCameraFile = null
            }
            return
        }
        when (requestCode) {
            REQUEST_IMAGE_GALLERY -> {
                val uri = data?.data ?: return
                try {
                    val mime = contentResolver.getType(uri).orEmpty()
                    val ext = when {
                        mime.contains("png") -> "png"
                        mime.contains("webp") -> "webp"
                        mime.contains("gif") -> "gif"
                        else -> "jpg"
                    }
                    val name = "img_" + UUID.randomUUID().toString() + "." + ext
                    val dest = NotesStore.imageFile(this, name)
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("no input stream")
                    input.use { stream ->
                        dest.outputStream().use { stream.copyTo(it) }
                    }
                    if (dest.length() == 0L) throw IllegalStateException("empty image")
                    addImageBlock(name)
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.image_failed, Toast.LENGTH_SHORT).show()
                }
            }
            REQUEST_IMAGE_CAMERA -> {
                val file = pendingCameraFile
                pendingCameraFile = null
                if (file != null && file.exists() && file.length() > 0) {
                    addImageBlock(file.name)
                } else {
                    Toast.makeText(this, R.string.image_failed, Toast.LENGTH_SHORT).show()
                }
            }
            REQUEST_NOTE_LOCK_SET -> {
                val current = note ?: return
                val salt = data?.getStringExtra(NoteLockActivity.EXTRA_SALT).orEmpty()
                val hash = data?.getStringExtra(NoteLockActivity.EXTRA_HASH).orEmpty()
                if (salt.isNotEmpty() && hash.isNotEmpty()) {
                    current.lockSalt = salt
                    current.lockHash = hash
                    current.lockFingerprint = data?.getBooleanExtra(
                        NoteLockActivity.EXTRA_FINGERPRINT, false
                    ) == true
                    current.updatedAt = System.currentTimeMillis()
                    NotesStore.save(this, notes)
                    NotesWidget.updateAll(this)
                }
            }
            REQUEST_NOTE_LOCK_REMOVE -> {
                val current = note ?: return
                current.lockSalt = ""
                current.lockHash = ""
                current.lockFingerprint = false
                current.updatedAt = System.currentTimeMillis()
                NotesStore.save(this, notes)
                NotesWidget.updateAll(this)
                Toast.makeText(
                    this, R.string.note_lock_removed, Toast.LENGTH_SHORT
                ).show()
            }
            REQUEST_PDF_SAVE -> {
                val uri = data?.data ?: return
                try {
                    val bytes = PdfExporter.export(this, noteForExport())
                    var written = false
                    for (mode in listOf("w", "wt", "wa")) {
                        try {
                            val out = contentResolver.openOutputStream(uri, mode)
                                ?: continue
                            out.use {
                                it.write(bytes)
                                it.flush()
                            }
                            written = true
                            break
                        } catch (e: Exception) {
                        }
                    }
                    Toast.makeText(
                        this,
                        if (written) R.string.pdf_saved else R.string.pdf_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_START_MODE = "start_mode"
        const val START_CODE = "code"
        const val START_CHECKLIST = "checklist"
        private const val REQUEST_IMAGE_GALLERY = 5101
        private const val REQUEST_IMAGE_CAMERA = 5102
        private const val REQUEST_PDF_SAVE = 5103
        private const val REQUEST_NOTE_LOCK_SET = 5104
        private const val REQUEST_NOTE_LOCK_REMOVE = 5105
        private val NUMBERED_REGEX = Regex("^(\\d+)\\. ")
    }
}
