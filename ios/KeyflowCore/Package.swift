// swift-tools-version:5.9
// Platform-independent Keyflow logic shared by the iOS app and keyboard extension.
// Builds and tests on Linux too (`swift test`), so it is verified without a Mac.
import PackageDescription

let package = Package(
    name: "KeyflowCore",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "KeyflowCore", targets: ["KeyflowCore"])],
    targets: [
        .target(name: "KeyflowCore"),
        .testTarget(name: "KeyflowCoreTests", dependencies: ["KeyflowCore"]),
    ]
)
