package dev.metalcompose

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsetsController

/** An activity that shows the app's Swift content. An app can use it as it is, or put a [ComposeView] in its own layout. */
open class ComposeActivity : Activity() {
    lateinit var composeView: ComposeView
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        composeView = ComposeView(this)
        composeView.id = R.id.compose_view     // Android only saves the state of views with an id
        setContentView(composeView)
        matchSystemBars()
    }
    /** Back before Android 13, and later in apps that don't set `enableOnBackInvokedCallback`: a popup, a dialog or `BackHandler` first. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!composeView.goBack()) @Suppress("DEPRECATION") super.onBackPressed() }
    /** Dark icons in the status and navigation bars on a light screen, and the other way round. */
    private fun matchSystemBars() {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.windowInsetsController?.setSystemBarsAppearance(if (night) 0 else light, light)
        } else @Suppress("DEPRECATION") {
            val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { if (night) it and light.inv() else it or light }
        }
    }
}
