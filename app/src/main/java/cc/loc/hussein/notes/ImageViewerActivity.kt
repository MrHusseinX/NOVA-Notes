package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat

/** Full-screen view of one note image; pinch to zoom, tap ✕ to close. */
class ImageViewerActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density

        val root = FrameLayout(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@ImageViewerActivity, R.color.bg))
        }
        val image = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.image_block)
        }
        val name = intent.getStringExtra(EXTRA_IMAGE_NAME).orEmpty()
        try {
            val file = NotesStore.imageFile(this, name)
            if (file.exists()) {
                image.setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
            }
        } catch (e: Exception) {
        }

        var scale = 1f
        val detector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scale = (scale * detector.scaleFactor).coerceIn(1f, 5f)
                    image.scaleX = scale
                    image.scaleY = scale
                    return true
                }
            }
        )
        image.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
        image.setOnClickListener { if (scale <= 1f) finish() }

        val close = Button(this).apply {
            text = "✕"
            contentDescription = getString(R.string.close)
            isAllCaps = false
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@ImageViewerActivity, R.color.text))
            setBackgroundResource(R.drawable.btn_ghost)
            stateListAnimator = null
            layoutParams = FrameLayout.LayoutParams(
                (52 * density).toInt(), (52 * density).toInt(),
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = (20 * density).toInt()
                marginEnd = (20 * density).toInt()
            }
            setOnClickListener { finish() }
        }

        root.addView(image)
        root.addView(close)
        setContentView(root)
    }

    companion object {
        const val EXTRA_IMAGE_NAME = "image_name"
    }
}
