plugins { id("com.android.library") }

// The Kotlin half of the library. Everything else is Swift.
android {
    namespace = "dev.metalcompose"
    compileSdk = 37
    defaultConfig { minSdk = 29; consumerProguardFiles("consumer-rules.pro") }
}
