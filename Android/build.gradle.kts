plugins { id("com.android.library") }

// The Kotlin half of the library. Everything else is Swift.
android {
    namespace = "dev.swiftmultiplatform"
    compileSdk = 37
    defaultConfig { minSdk = 28; consumerProguardFiles("consumer-rules.pro") }
}

// Android 9 has RenderNode but hides it: these are its names to compile against, as Compose's ui-android-stubs. They are in no app.
val compileStubs = tasks.register<JavaCompile>("compileStubs") {
    source("stubs"); classpath = files(androidComponents.sdkComponents.bootClasspath)
    destinationDirectory = layout.buildDirectory.dir("stubs/classes")
    sourceCompatibility = "11"; targetCompatibility = "11"
}
val stubsJar = tasks.register<Jar>("stubsJar") {
    from(compileStubs); archiveFileName = "stubs.jar"; destinationDirectory = layout.buildDirectory.dir("stubs")
}

dependencies {
    compileOnly(files(stubsJar))
    // ComponentActivity and its ActivityResultRegistry, for the platform bridge.
    api("androidx.activity:activity:1.13.1")
    // ViewCompositionStrategy's way to know that a RecyclerView or the like keeps a view.
    api("androidx.customview:customview-poolingcontainer:1.0.0")
    // Folds and hinges: there is no public API for them in the framework.
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.window:window-java:1.5.1")
    // Its Consumer is on the listener; window pulls core in anyway, only not for compiling.
    implementation("androidx.core:core:1.8.0")
    // EmojiCompat for newer emoji than the phone has: used when the app brings emoji2 itself (ui.text.EmojiCompatStatus).
    compileOnly("androidx.emoji2:emoji2:1.4.0")
}
