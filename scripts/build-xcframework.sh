#!/bin/bash
# Builds BikeBleCore.xcframework from the Kotlin core and copies it next to the Swift package.
# Requires full Xcode (set DEVELOPER_DIR if `xcode-select -p` points at the Command Line Tools).
set -euo pipefail
cd "$(dirname "$0")/.."
export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
./gradlew :bikeble:assembleBikeBleCoreReleaseXCFramework
rm -rf swift/BikeBleCore.xcframework
cp -R bikeble/build/XCFrameworks/release/BikeBleCore.xcframework swift/
echo "Wrote swift/BikeBleCore.xcframework"
