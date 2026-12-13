// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "ClaudeShare",
    platforms: [.macOS(.v13)],
    targets: [
        .executableTarget(name: "ClaudeShare", path: "Sources/ClaudeShare")
    ]
)
