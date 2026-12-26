# Swift calls these by name.
-keep class dev.swiftmultiplatform.Bridge { *; }
-keep class dev.swiftmultiplatform.interop.JavaCalls { *; }
-keep class dev.swiftmultiplatform.ui.input.indirect.IndirectPointers { *; }
-keep class dev.swiftmultiplatform.ui.input.pointer.PointerIcons { *; }
# Android 9's own layer classes, which no SDK has (ui/platform/RenderNodeApi23.android.kt).
-dontwarn android.view.RenderNode
-dontwarn android.view.DisplayListCanvas
# Takes the place of ViewGroup's own by its name, which no SDK has.
-keepclassmembers class dev.swiftmultiplatform.ui.platform.ViewLayerContainer { protected void dispatchGetDisplayList(); }
# Optional: see ui/text/EmojiCompatStatus.android.kt.
-dontwarn androidx.emoji2.text.**
