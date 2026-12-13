package cc.loc.hussein.notes

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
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
}
