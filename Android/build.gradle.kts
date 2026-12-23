plugins { id("com.android.library") }

// The Kotlin half of the library. Everything else is Swift.
android {
    namespace = "dev.metalcompose"
    compileSdk = 37
    defaultConfig { minSdk = 29; consumerProguardFiles("consumer-rules.pro") }
}

dependencies {
    // ComponentActivity and its ActivityResultRegistry, for the platform bridge.
    api("androidx.activity:activity:1.13.1")
    // ViewCompositionStrategy's way to know that a RecyclerView or the like keeps a view.
    api("androidx.customview:customview-poolingcontainer:1.0.0")
}
