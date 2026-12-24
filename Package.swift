// swift-tools-version:6.0
import PackageDescription

// The Kotlin half of Swift Multiplatform is in Android/, a Gradle library. As a Swift package it comes along with the library, in the version that fits,
// and `swift-multiplatform android build` hands its folder to Gradle.
let package = Package(
    name: "swift-multiplatform-android",
    products: [.library(name: "SwiftMultiplatformAndroidShim", targets: ["SwiftMultiplatformAndroidShim"])],
    targets: [.target(name: "SwiftMultiplatformAndroidShim")]
)
