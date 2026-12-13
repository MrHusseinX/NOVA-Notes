package cc.loc.hussein.notes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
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
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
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
    private lateinit var btnPin: Button
    private lateinit var btnUndo: Button
    private lateinit var btnRedo: Button

    private var notes: MutableList<Note> = mutableListOf()
    private var note: Note? = null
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
        btnPin = findViewById(R.id.btnPin)
        btnUndo = findViewById(R.id.btnUndo)
        btnRedo = findViewById(R.id.btnRedo)

        notes = NotesStore.load(this)
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        note = notes.firstOrNull { it.id == noteId }

        val current = note
        if (current != null) {
            titleInput.setText(current.title)
            rebuildBlocks(current.blocks)
        } else {
            rebuildBlocks(listOf(NoteBlock("text", "")))
            bodyInput.requestFocus()
        }
        loading = false
        buildFormatBar()
        updateMeta()
        updatePinButton()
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
        findViewById<Button>(R.id.btnAddText).setOnClickListener { addBlock("text") }
        findViewById<Button>(R.id.btnAddCode).setOnClickListener { addBlock("code") }
        btnUndo.setOnClickListener { undo() }
        btnRedo.setOnClickListener { redo() }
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
        handler.removeCallbacks(snapshotRunnable)
        if (!loading) persist()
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
            setBackgroundResource(
                if (type == "code") R.drawable.code_bg else R.drawable.card_bg
            )
            setPadding(dp(16), dp(10), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = getString(
                if (type == "code") R.string.code_block else R.string.text_block
            )
            setTextColor(
                ContextCompat.getColor(
                    this@NoteEditorActivity,
                    if (type == "code") R.color.accent else R.color.muted
                )
            )
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        header.addView(label)

        val edit: EditText = if (type == "code") {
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
                text = getString(R.string.copy)
                contentDescription = getString(R.string.copy_code)
                isAllCaps = false
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.accent))
                setBackgroundResource(R.drawable.fmt_btn_active)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_copy, 0, 0, 0)
                compoundDrawablePadding = dp(6)
                stateListAnimator = null
                setPadding(dp(14), 0, dp(14), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)
                )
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
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(6)
            }
            setOnClickListener { deleteBlock(blockView) }
        }
        header.addView(deleteBtn)

        root.addView(header)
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
        if (blockViews.size == 1) {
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
            if (bv.type == "code") {
                NoteBlock("code", bv.edit.text.toString())
            } else {
                NoteBlock("text", RichText.toHtml(bv.edit.text))
            }
        }.toMutableList()

    private fun allPlainText(): String =
        blockViews.joinToString("\n\n") { it.edit.text.toString() }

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
                textSize = 16f
                setTextColor(ContextCompat.getColor(this@NoteEditorActivity, R.color.text))
                setBackgroundResource(R.drawable.fmt_btn_bg)
                stateListAnimator = null
                minWidth = (48 * density).toInt()
                minimumWidth = (48 * density).toInt()
                setPadding(
                    (14 * density).toInt(), 0, (14 * density).toInt(), 0
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (44 * density).toInt()
                ).apply { marginEnd = (6 * density).toInt() }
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
                        if (o.optString("type") == "code") "code" else "text",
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
            if (block.type == "code") {
                "<pre>" + RichText.escapeHtml(block.content) + "</pre>"
            } else block.content
        }
        if (note == null && title.isBlank() && body.isBlank()) return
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
        if (current.title.isBlank() && current.body.isBlank()) {
            notes.removeAll { it.id == current.id }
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

    private fun updatePinButton() {
        val pinned = note?.pinned == true
        btnPin.alpha = if (pinned) 1f else 0.45f
        btnPin.contentDescription = getString(if (pinned) R.string.unpin else R.string.pin)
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
        private val NUMBERED_REGEX = Regex("^(\\d+)\\. ")
    }
}
