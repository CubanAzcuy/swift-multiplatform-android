# Swift Multiplatform Android

[![License: Apache 2.0](https://img.shields.io/badge/license-Apache_2.0-blue)](LICENSE)
![State: experimental](https://img.shields.io/badge/state-experimental-orange)

The Kotlin that an Android app made with [Swift Multiplatform](https://github.com/CubanAzcuy/swift-multiplatform) needs: the activity, the view Swift draws in, and
the calls to Android that have to come from Java.

> [!WARNING]
> **Vibe coded and highly experimental.** Almost all of this code was written by AI, directed by one person. It is not ready for real products:
> expect bugs, missing parts and changes that break your code without notice.

**You don't add this yourself.** It comes with the library through Swift Package Manager, in the version that fits, and
[`swift-multiplatform android build`](https://github.com/CubanAzcuy/swift-multiplatform-tools) hands it to Gradle.

- `ComposeActivity` shows the app full screen. `ComposeView(context)` puts it inside other Android views.
- Resources are kept only if used, and it brings `androidx.activity`, `customview-poolingcontainer` and `window`.
- Everything else is Swift. The Kotlin of HTTP, storage, platform services and the player is in their own repos, so an app has only what it uses.

## A package with Kotlin of its own

Put a Gradle library in the folder `Android/` of a Swift package. An app that depends on the package gets it without a line in its Gradle files.

## License

[Apache License 2.0](LICENSE).

Large parts are the Android Open Source Project's, under the Apache License 2.0. [NOTICE](NOTICE) says what comes from where; the license texts are in [LICENSES](LICENSES).

Want to help? See [Contributing](CONTRIBUTING.md).
