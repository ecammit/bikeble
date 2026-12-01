// swift-tools-version: 5.9
import PackageDescription

// The Kotlin core is built into BikeBleCore.xcframework by `scripts/build-xcframework.sh`.
let package = Package(
    name: "BikeBle",
    platforms: [.iOS(.v15)],
    products: [
        .library(name: "BikeBle", targets: ["BikeBle"]),
    ],
    targets: [
        .binaryTarget(name: "BikeBleCore", path: "BikeBleCore.xcframework"),
        .target(name: "BikeBle", dependencies: ["BikeBleCore"]),
        .testTarget(name: "BikeBleTests", dependencies: ["BikeBle"]),
    ]
)
