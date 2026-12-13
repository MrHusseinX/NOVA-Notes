package cc.loc.hussein.notes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator

/** Brief branded splash, then hands over to MainActivity (lock flow lives there). */
class SplashActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private val handler = Handler(Looper.getMainLooper())
    private val goMain = Runnable {
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val logo = findViewById<View>(R.id.splashLogo)
        val name = findViewById<View>(R.id.splashName)
        val tagline = findViewById<View>(R.id.splashTagline)
        val interp = DecelerateInterpolator()

        logo.alpha = 0f
        logo.scaleX = 0.82f
        logo.scaleY = 0.82f
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(550).setInterpolator(interp).start()
        name.alpha = 0f
        name.translationY = 24f
        name.animate().alpha(1f).translationY(0f)
            .setStartDelay(160).setDuration(450).setInterpolator(interp).start()
        tagline.alpha = 0f
        tagline.animate().alpha(1f)
            .setStartDelay(320).setDuration(450).setInterpolator(interp).start()

        handler.postDelayed(goMain, 1050)
    }

    override fun onDestroy() {
        handler.removeCallbacks(goMain)
        super.onDestroy()
    }
}
