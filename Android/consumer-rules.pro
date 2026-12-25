# Swift calls these by name.
-keep class dev.swiftmultiplatform.Bridge { *; }
-keep class dev.swiftmultiplatform.interop.JavaCalls { *; }
-keep class dev.swiftmultiplatform.ui.input.indirect.IndirectPointers { *; }
-keep class dev.swiftmultiplatform.ui.input.pointer.PointerIcons { *; }
# Optional: see ui/text/EmojiCompatStatus.android.kt.
-dontwarn androidx.emoji2.text.**
