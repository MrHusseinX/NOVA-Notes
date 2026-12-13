package cc.loc.hussein.notes

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/**
 * Renders a note (title, text / code / image blocks) to a simple,
 * clean PDF with android.graphics.pdf.PdfDocument. Basic RTL support:
 * paragraphs containing Arabic/Persian text are right-aligned.
 */
object PdfExporter {

    private const val PAGE_W = 595   // A4 at 72dpi
    private const val PAGE_H = 842
    private const val MARGIN = 48f

    fun export(context: Context, note: Note): ByteArray {
        val doc = PdfDocument()
        val contentW = (PAGE_W - MARGIN * 2).toInt()
        var pageNumber = 1
        var page = doc.startPage(
            PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNumber).create()
        )
        var canvas = page.canvas
        canvas.drawColor(Color.WHITE)
        var y = MARGIN

        fun newPage() {
            doc.finishPage(page)
            pageNumber++
            page = doc.startPage(
                PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNumber).create()
            )
            canvas = page.canvas
            canvas.drawColor(Color.WHITE)
            y = MARGIN
        }

        fun ensureSpace(height: Float) {
            if (y + height > PAGE_H - MARGIN) newPage()
        }

        fun drawText(
            text: String,
            size: Float,
            color: Int,
            bold: Boolean = false,
            monospace: Boolean = false,
            spaceAfter: Float = 10f,
            background: Int? = null
        ) {
            if (text.isBlank()) return
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
                typeface = when {
                    monospace -> Typeface.MONOSPACE
                    bold -> Typeface.DEFAULT_BOLD
                    else -> Typeface.DEFAULT
                }
            }
            val rtl = isRtl(text)
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, contentW)
                .setAlignment(
                    if (rtl) Layout.Alignment.ALIGN_OPPOSITE
                    else Layout.Alignment.ALIGN_NORMAL
                )
                .setLineSpacing(0f, 1.3f)
                .build()
            // Split very long blocks across pages line by line.
            var line = 0
            while (line < layout.lineCount) {
                val lineTop = layout.getLineTop(line).toFloat()
                var endLine = line
                while (endLine < layout.lineCount) {
                    val h = layout.getLineBottom(endLine) - lineTop
                    if (y + h > PAGE_H - MARGIN && endLine > line) break
                    endLine++
                }
                if (endLine == line) endLine = line + 1
                val blockH = (layout.getLineBottom(endLine - 1) - lineTop).toFloat()
                if (background != null) {
                    val bgPaint = Paint().apply { this.color = background }
                    canvas.drawRoundRect(
                        RectF(MARGIN - 8, y - 6, PAGE_W - MARGIN + 8, y + blockH + 6),
                        8f, 8f, bgPaint
                    )
                }
                canvas.save()
                canvas.translate(MARGIN, y - lineTop)
                canvas.clipRect(
                    0f, lineTop, contentW.toFloat(),
                    layout.getLineBottom(endLine - 1).toFloat()
                )
                layout.draw(canvas)
                canvas.restore()
                y += blockH + spaceAfter
                line = endLine
                if (line < layout.lineCount) newPage()
            }
        }

        // Title + meta
        drawText(
            note.title.ifBlank { context.getString(R.string.untitled) },
            24f, Color.rgb(11, 11, 13), bold = true, spaceAfter = 6f
        )
        val meta = buildString {
            if (note.category.isNotEmpty()) {
                append(Categories.label(context, note.category))
                append("  ·  ")
            }
            append(
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(note.updatedAt))
            )
        }
        drawText(meta, 11f, Color.rgb(120, 120, 130), spaceAfter = 18f)

        for (block in note.blocks) {
            when (block.type) {
                "code" -> drawText(
                    block.content, 11.5f, Color.rgb(0, 90, 110),
                    monospace = true, spaceAfter = 16f,
                    background = Color.rgb(238, 246, 248)
                )
                "image" -> {
                    val file = NotesStore.imageFile(context, block.content)
                    val bitmap = try {
                        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)
                        else null
                    } catch (e: Exception) {
                        null
                    }
                    if (bitmap != null) {
                        val scale = contentW.toFloat() / bitmap.width
                        val drawH = (bitmap.height * scale)
                            .coerceAtMost(PAGE_H - MARGIN * 2)
                        ensureSpace(drawH + 16f)
                        canvas.drawBitmap(
                            bitmap, null,
                            RectF(MARGIN, y, MARGIN + contentW, y + drawH),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        )
                        y += drawH + 16f
                    }
                }
                else -> drawText(
                    RichText.fromHtml(block.content).toString(), 13.5f,
                    Color.rgb(28, 28, 31), spaceAfter = 14f
                )
            }
        }

        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    private fun isRtl(text: String): Boolean {
        var rtl = 0
        var ltr = 0
        for (c in text) {
            when (c.code) {
                in 0x0590..0x08FF, in 0xFB1D..0xFDFF, in 0xFE70..0xFEFF -> rtl++
                in 0x0041..0x005A, in 0x0061..0x007A -> ltr++
            }
        }
        return rtl > ltr
    }
}
