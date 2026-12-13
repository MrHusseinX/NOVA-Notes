package cc.loc.hussein.notes

import android.content.Context
import android.util.AttributeSet
import android.widget.EditText

/** EditText that reports selection changes so the format bar can refresh. */
class RichEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : EditText(context, attrs) {

    var onSelectionChanged: ((Int, Int) -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelectionChanged?.invoke(selStart, selEnd)
    }
}
