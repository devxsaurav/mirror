// swift-tools-version:5.5
import PackageDescription

let package = Package(
  name: "tauri-plugin-mirror-player",
  platforms: [
    .iOS(.v15)
  ],
  products: [
    .library(
      name: "tauri-plugin-mirror-player",
      type: .static,
      targets: ["tauri-plugin-mirror-player"]
    )
  ],
  dependencies: [
    .package(name: "Tauri", path: "../.tauri/tauri-api")
  ],
  targets: [
    .target(
      name: "tauri-plugin-mirror-player",
      dependencies: [
        .byName(name: "Tauri")
      ],
      path: "Sources"
    )
  ]
)
