// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "WaveCard",
    platforms: [.macOS("14.2")],
    targets: [
        .executableTarget(
            name: "WaveCard",
            path: "Sources/WaveCard",
            swiftSettings: [.unsafeFlags(["-O"])]
        )
    ]
)
