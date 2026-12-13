package cc.loc.hussein.notes

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan

/** Formatting kinds supported by the editor toolbar. */
enum class Fmt { BOLD, ITALIC, UNDERLINE, STRIKE, HEADING, HIGHLIGHT, COLOR }

/**
 * Rich-text persistence as HTML.
 *
 * [toHtml] serializes the editor spans (bold, italic, underline,
 * strikethrough, heading size, highlight, text color) to simple,
 * properly nested HTML. [fromHtml] parses that subset back into spans
 * exactly (whitespace and line breaks preserved, unlike the platform
 * HTML parser). Plain-text notes from older versions have no HTML and
 * are loaded as-is.
 */
object RichText {

    const val HIGHLIGHT_COLOR = 0xFF007A8A.toInt() // cyan background
    const val TEXT_COLOR = 0xFF00E5FF.toInt()      // cyan text
    const val HEADING_SCALE = 1.4f

    fun newSpan(kind: Fmt): Any = when (kind) {
        Fmt.BOLD -> StyleSpan(Typeface.BOLD)
        Fmt.ITALIC -> StyleSpan(Typeface.ITALIC)
        Fmt.UNDERLINE -> UnderlineSpan()
        Fmt.STRIKE -> StrikethroughSpan()
        Fmt.HEADING -> RelativeSizeSpan(HEADING_SCALE)
        Fmt.HIGHLIGHT -> BackgroundColorSpan(HIGHLIGHT_COLOR)
        Fmt.COLOR -> ForegroundColorSpan(TEXT_COLOR)
    }

    /** Span class used to look up / remove a formatting kind. */
    fun spanClass(kind: Fmt): Class<*> = when (kind) {
        Fmt.BOLD, Fmt.ITALIC -> StyleSpan::class.java
        Fmt.UNDERLINE -> UnderlineSpan::class.java
        Fmt.STRIKE -> StrikethroughSpan::class.java
        Fmt.HEADING -> RelativeSizeSpan::class.java
        Fmt.HIGHLIGHT -> BackgroundColorSpan::class.java
        Fmt.COLOR -> ForegroundColorSpan::class.java
    }

    /** True if [span] is an instance of formatting [kind]. */
    fun matches(span: Any, kind: Fmt): Boolean = when (kind) {
        Fmt.BOLD -> span is StyleSpan && span.style and Typeface.BOLD != 0
        Fmt.ITALIC -> span is StyleSpan && span.style and Typeface.ITALIC != 0
        Fmt.UNDERLINE -> span is UnderlineSpan
        Fmt.STRIKE -> span is StrikethroughSpan
        Fmt.HEADING -> span is RelativeSizeSpan && span.sizeChange >= 1.2f
        Fmt.HIGHLIGHT -> span is BackgroundColorSpan
        Fmt.COLOR -> span is ForegroundColorSpan
    }

    /** Clone a span so a trimmed remainder can be re-applied. */
    fun clone(span: Any): Any? = when (span) {
        is StyleSpan -> StyleSpan(span.style)
        is UnderlineSpan -> UnderlineSpan()
        is StrikethroughSpan -> StrikethroughSpan()
        is RelativeSizeSpan -> RelativeSizeSpan(span.sizeChange)
        is BackgroundColorSpan -> BackgroundColorSpan(span.backgroundColor)
        is ForegroundColorSpan -> ForegroundColorSpan(span.foregroundColor)
        else -> null
    }

    fun toHtml(text: Spanned): String {
        val len = text.length
        if (len == 0) return ""
        val spans = text.getSpans(0, len, Any::class.java)
            .filter { Fmt.values().any { kind -> matches(it, kind) } }
        val points = sortedSetOf(0, len)
        for (span in spans) {
            points.add(text.getSpanStart(span).coerceIn(0, len))
            points.add(text.getSpanEnd(span).coerceIn(0, len))
        }
        val bounds = points.toList()
        val out = StringBuilder()
        for (i in 0 until bounds.size - 1) {
            val a = bounds[i]
            val b = bounds[i + 1]
            if (a >= b) continue
            val active = Fmt.values().filter { kind ->
                spans.any {
                    matches(it, kind) &&
                        text.getSpanStart(it) <= a && text.getSpanEnd(it) >= b
                }
            }
            val segment = escape(text.subSequence(a, b).toString())
                .replace("\n", "<br>")
            var wrapped = segment
            // Wrap inside-out so tags nest properly.
            if (Fmt.COLOR in active) {
                wrapped = "<font color=\"#00E5FF\">$wrapped</font>"
            }
            if (Fmt.HIGHLIGHT in active) {
                wrapped = "<span style=\"background-color:#007A8A\">$wrapped</span>"
            }
            if (Fmt.HEADING in active) wrapped = "<big>$wrapped</big>"
            if (Fmt.STRIKE in active) wrapped = "<s>$wrapped</s>"
            if (Fmt.UNDERLINE in active) wrapped = "<u>$wrapped</u>"
            if (Fmt.ITALIC in active) wrapped = "<i>$wrapped</i>"
            if (Fmt.BOLD in active) wrapped = "<b>$wrapped</b>"
            out.append(wrapped)
        }
        return out.toString()
    }

    fun escapeHtml(s: String): String = escape(s)

    /** Plain text to the HTML subset understood by [fromHtml]. */
    fun plainToHtml(s: String): String = escape(s).replace("\n", "<br>")

    private fun escape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun unescape(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", "\u00A0")
        .replace("&amp;", "&")

    /** Parses the HTML subset produced by [toHtml] back into spans. */
    fun fromHtml(html: String): SpannableStringBuilder {
        val builder = SpannableStringBuilder()
        // Stack of open tags: kind to start offset in the builder.
        val stack = mutableListOf<Pair<Fmt, Int>>()
        var i = 0
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                builder.append(unescape(html.substring(i)))
                break
            }
            if (lt > i) builder.append(unescape(html.substring(i, lt)))
            val gt = html.indexOf('>', lt)
            if (gt < 0) {
                builder.append(unescape(html.substring(lt)))
                break
            }
            val tag = html.substring(lt + 1, gt).trim().lowercase()
            i = gt + 1
            when {
                tag == "br" || tag == "br/" -> builder.append("\n")
                tag.startsWith("/") -> {
                    val kind = kindForTag(tag.substring(1).trim())
                    if (kind != null) {
                        val idx = stack.indexOfLast { it.first == kind }
                        if (idx >= 0) {
                            val start = stack[idx].second
                            stack.removeAt(idx)
                            if (builder.length > start) {
                                builder.setSpan(
                                    newSpan(kind), start, builder.length,
                                    Spannable.SPAN_EXCLUSIVE_INCLUSIVE
                                )
                            }
                        }
                    }
                }
                else -> {
                    val kind = kindForTag(tag.substringBefore(' '))
                    if (kind != null) stack.add(kind to builder.length)
                }
            }
        }
        // Close anything left open (malformed input) at the end.
        for ((kind, start) in stack) {
            if (builder.length > start) {
                builder.setSpan(
                    newSpan(kind), start, builder.length,
                    Spannable.SPAN_EXCLUSIVE_INCLUSIVE
                )
            }
        }
        return builder
    }

    private fun kindForTag(tag: String): Fmt? = when (tag) {
        "b", "strong" -> Fmt.BOLD
        "i", "em" -> Fmt.ITALIC
        "u" -> Fmt.UNDERLINE
        "s", "strike", "del" -> Fmt.STRIKE
        "big", "h1", "h2", "h3" -> Fmt.HEADING
        "font" -> Fmt.COLOR
        "span" -> Fmt.HIGHLIGHT
        else -> null
    }
}
