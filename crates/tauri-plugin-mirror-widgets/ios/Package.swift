// swift-tools-version:5.5
import PackageDescription

let package = Package(
  name: "tauri-plugin-mirror-widgets",
  platforms: [
    .iOS(.v15)
  ],
  products: [
    .library(
      name: "tauri-plugin-mirror-widgets",
      type: .static,
      targets: ["tauri-plugin-mirror-widgets"]
    )
  ],
  dependencies: [
    .package(name: "Tauri", path: "../.tauri/tauri-api")
  ],
  targets: [
    .target(
      name: "tauri-plugin-mirror-widgets",
      dependencies: [
        .byName(name: "Tauri")
      ],
      path: "Sources"
    )
  ]
)
