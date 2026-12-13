package cc.loc.hussein.notes

import android.content.Context

/**
 * Note categories. Presets are stored as stable keys so the label follows
 * the app language; anything else stored on a note is custom text.
 */
object Categories {

    val PRESETS = listOf("tutorial", "links", "personal", "work", "other")

    fun isPreset(category: String): Boolean = category in PRESETS

    fun label(context: Context, category: String): String = when (category) {
        "tutorial" -> context.getString(R.string.category_tutorial)
        "links" -> context.getString(R.string.category_links)
        "personal" -> context.getString(R.string.category_personal)
        "work" -> context.getString(R.string.category_work)
        "other" -> context.getString(R.string.category_other)
        else -> category
    }
}
