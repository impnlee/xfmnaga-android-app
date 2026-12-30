// swift-tools-version: 5.9

import PackageDescription

// Swift package view of the Xcode project, so xtool can build the app.
// Sources and assets stay in "XFM Naga" and are shared with the Xcode project.
let package = Package(
    name: "XFM-Naga",
    platforms: [.iOS(.v16)],
    products: [
        // xtool builds this single library product as the app.
        .library(name: "XFMNaga", targets: ["XFMNaga"]),
    ],
    targets: [
        .target(
            name: "XFMNaga",
            path: "XFM Naga",
            exclude: ["Info.plist", "Assets.xcassets"]
        ),
    ]
)
