// swift-tools-version: 5.9

import PackageDescription

// Swift package view of the Xcode project, so xtool can build the app.
// The sources stay in "XFM Naga" and are shared with "XFM Naga.xcodeproj".
let package = Package(
    name: "XFM-Naga",
    platforms: [
        .iOS(.v16),
    ],
    products: [
        // xtool builds the single library product as the iOS app.
        .library(
            name: "XFMNaga",
            targets: ["XFMNaga"]
        ),
    ],
    targets: [
        .target(
            name: "XFMNaga",
            path: "XFM Naga",
            exclude: [
                "Info.plist",
                "Assets.xcassets",
            ]
        ),
    ]
)
