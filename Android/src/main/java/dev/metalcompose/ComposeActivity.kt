package dev.metalcompose

import android.app.Activity
import android.os.Bundle

/** An activity that shows the app's Swift content. An app can use it as it is, or put a [ComposeView] in its own layout. */
open class ComposeActivity : Activity() {
    lateinit var composeView: ComposeView
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        composeView = ComposeView(this)
        composeView.id = R.id.compose_view     // Android only saves the state of views with an id
        setContentView(composeView)
    }
    /** Back before Android 13, and later in apps that don't set `enableOnBackInvokedCallback`: a popup, a dialog or `BackHandler` first. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!composeView.goBack()) @Suppress("DEPRECATION") super.onBackPressed() }
}
