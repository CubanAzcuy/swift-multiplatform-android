plugins { id("com.android.library") }

// The Kotlin half of the library. Everything else is Swift.
android {
    namespace = "dev.metalcompose"
    compileSdk = 37
    defaultConfig { minSdk = 29; consumerProguardFiles("consumer-rules.pro") }
}

dependencies {
    // ViewCompositionStrategy's way to know that a RecyclerView or the like keeps a view.
    api("androidx.customview:customview-poolingcontainer:1.0.0")
}
