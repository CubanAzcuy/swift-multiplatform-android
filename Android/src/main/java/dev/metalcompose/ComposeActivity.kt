package dev.metalcompose

import android.app.Activity
import android.os.Bundle

/** An activity that shows the app's Swift content. An app can use it as it is, or put a [ComposeView] in its own layout. */
open class ComposeActivity : Activity() {
    lateinit var composeView: ComposeView
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        composeView = ComposeView(this)
        setContentView(composeView)
    }
}
