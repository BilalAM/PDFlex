#!/bin/bash
# Builds PDFx as a normal Mac app (Java is included, nothing else has to be installed).
# Run on a Mac with JDK 25 or newer, from anywhere:   installers/mac/package-mac.sh
# Result: target/package/PDFx-0.1.0.dmg  -> open it and drag PDFx to Applications.
# The app is built for the processor of this Mac (Apple Silicon or Intel).
set -euo pipefail
# the project folder is two levels above this script (installers/mac/)
cd "$(dirname "$0")/../.."
command -v jpackage >/dev/null || { echo "jpackage not found: install a JDK 25+ (https://adoptium.net)"; exit 1; }

echo "Building..."
./mvnw -q install -DskipTests

rm -rf target/package
mkdir -p target/package/input
cp pdfx-app/target/pdfx-app-0.1.0-SNAPSHOT.jar target/package/input/
cp -R pdfx-app/target/lib target/package/input/

echo "Creating the disk image..."
jpackage --type dmg --name PDFx --app-version 0.1.0 --vendor PDFx \
  --description "PDF viewer and editor" \
  --input target/package/input --main-jar pdfx-app-0.1.0-SNAPSHOT.jar \
  --main-class io.github.pdfx.app.Launcher \
  --icon packaging/pdfx.icns --dest target/package \
  --mac-package-identifier io.github.pdfx --mac-package-name PDFx \
  --file-associations packaging/pdf-association.properties \
  --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-XX:MaxRAMPercentage=50"

echo
echo "Done: target/package/PDFx-0.1.0.dmg"
