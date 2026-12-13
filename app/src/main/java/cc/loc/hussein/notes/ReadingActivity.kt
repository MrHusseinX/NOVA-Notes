package cc.loc.hussein.notes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date

/**
 * Reading mode: the note full-screen, large clean text, no editing UI.
 * Code blocks keep their own copy button, links are tappable, images
 * open in the viewer. Reached from the editor (already unlocked).
 */
class ReadingActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reading)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        findViewById<Button>(R.id.btnCloseReading).setOnClickListener { finish() }

        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        val note = NotesStore.load(this).firstOrNull { it.id == noteId }
        if (note == null) {
            finish()
            return
        }
        render(note)

        val root = findViewById<View>(R.id.readingRoot)
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(240).start()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun render(note: Note) {
        val container = findViewById<LinearLayout>(R.id.readingContainer)

        container.addView(TextView(this).apply {
            text = note.title.ifBlank { getString(R.string.untitled) }
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.text))
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.2f)
            setTextIsSelectable(true)
        })

        val date = DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM, DateFormat.SHORT
        ).format(Date(note.updatedAt))
        container.addView(TextView(this).apply {
            text = getString(R.string.edited, date)
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.muted))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(22) }
        })

        for (block in note.blocks) {
            when (block.type) {
                "code" -> container.addView(codeBlockView(block.content))
                "image" -> imageBlockView(block.content)?.let { container.addView(it) }
                else -> {
                    val spanned = RichText.fromHtml(block.content)
                    if (spanned.toString().isBlank()) continue
                    container.addView(textBlockView(spanned))
                }
            }
        }
    }

    private fun textBlockView(spanned: SpannableStringBuilder): TextView {
        // Make links tappable without losing rich-text spans.
        Linkify.addLinks(spanned, Linkify.WEB_URLS)
        return TextView(this).apply {
            text = spanned
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.text))
            setLinkTextColor(
                ContextCompat.getColor(this@ReadingActivity, R.color.accent)
            )
            textSize = 19f
            setLineSpacing(0f, 1.55f)
            movementMethod = LinkMovementMethod.getInstance()
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }
        }
    }

    private fun codeBlockView(code: String): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.code_bg)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.code_block)
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.accent))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        header.addView(Button(this).apply {
            text = "⧉  " + getString(R.string.copy)
            isAllCaps = false
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.text))
            setBackgroundResource(R.drawable.btn_ghost)
            stateListAnimator = null
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)
            )
            setOnClickListener {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("code", code))
                Haptics.tap(this)
                Toast.makeText(
                    this@ReadingActivity, R.string.copied, Toast.LENGTH_SHORT
                ).show()
            }
        })
        card.addView(header)

        card.addView(TextView(this).apply {
            text = code
            setTextColor(ContextCompat.getColor(this@ReadingActivity, R.color.text))
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.45f)
            setTextIsSelectable(true)
            // Code is always LTR, even inside an RTL note.
            textDirection = View.TEXT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        return card
    }

    private fun imageBlockView(name: String): View? {
        val file = NotesStore.imageFile(this, name)
        val bitmap = ImageLoader.load(file, 1400) ?: return null
        return ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.image_block)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }
            setOnClickListener {
                val intent = Intent(
                    this@ReadingActivity, ImageViewerActivity::class.java
                )
                intent.putExtra(ImageViewerActivity.EXTRA_IMAGE_NAME, name)
                startActivity(intent)
            }
        }
    }

    companion object {
        const val EXTRA_NOTE_ID = "note_id"
    }
}
