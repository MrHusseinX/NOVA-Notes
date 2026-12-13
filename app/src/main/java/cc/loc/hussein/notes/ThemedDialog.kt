package cc.loc.hussein.notes

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Dark glass dialogs matching the app theme. Used instead of AlertDialog
 * everywhere so no grey default dialog ever appears.
 */
object ThemedDialog {

    fun confirm(
        activity: Activity,
        title: String,
        message: String,
        positiveText: String,
        negativeText: String,
        destructive: Boolean = false,
        cancelable: Boolean = true,
        onPositive: () -> Unit,
        onNegative: (() -> Unit)? = null
    ) {
        val dialog = Dialog(activity, R.style.Theme_Notes_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_base)
        dialog.setCancelable(cancelable)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.88f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        dialog.findViewById<TextView>(R.id.dialogTitle).text = title
        dialog.findViewById<TextView>(R.id.dialogMessage).text = message

        val positive = dialog.findViewById<Button>(R.id.dialogPositive)
        positive.text = positiveText
        if (destructive) {
            positive.setBackgroundResource(R.drawable.btn_gradient_red)
            positive.setTextColor(ContextCompat.getColor(activity, R.color.text))
        }
        positive.setOnClickListener {
            dialog.dismiss()
            onPositive()
        }

        val negative = dialog.findViewById<Button>(R.id.dialogNegative)
        negative.text = negativeText
        negative.setOnClickListener {
            dialog.dismiss()
            onNegative?.invoke()
        }

        dialog.show()
    }

    /**
     * Small themed action menu (e.g. long-press on a note card).
     * [items] are label to action; the item at [destructiveIndex] (if any)
     * is shown in the danger color.
     */
    fun options(
        activity: Activity,
        title: String,
        items: List<Pair<String, () -> Unit>>,
        destructiveIndex: Int = -1
    ) {
        val dialog = Dialog(activity, R.style.Theme_Notes_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_menu)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.88f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        dialog.findViewById<TextView>(R.id.menuTitle).text = title
        val container = dialog.findViewById<LinearLayout>(R.id.menuItems)
        val density = activity.resources.displayMetrics.density
        items.forEachIndexed { index, (label, action) ->
            val row = Button(activity).apply {
                text = label
                isAllCaps = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(
                    ContextCompat.getColor(
                        activity,
                        if (index == destructiveIndex) R.color.danger else R.color.text
                    )
                )
                setBackgroundResource(R.drawable.btn_ghost)
                stateListAnimator = null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (54 * density).toInt()
                ).apply {
                    if (index > 0) topMargin = (10 * density).toInt()
                }
                setPadding((20 * density).toInt(), 0, (20 * density).toInt(), 0)
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            container.addView(row)
        }

        dialog.show()
    }
}
