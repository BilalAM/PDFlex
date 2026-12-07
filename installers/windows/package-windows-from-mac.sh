#!/bin/bash
# Builds the Windows version of PDFx ON A MAC (or Linux): a folder with PDFx.exe and its own Java,
# zipped as PDFx-Windows.zip in the project folder. On the Windows laptop: unzip, double-click PDFx.exe.
# Downloads (once, cached in /tmp/pdfx-win): Temurin Java 27 for Windows and JavaFX for Windows.
set -euo pipefail
cd "$(dirname "$0")/../.."
ROOT=$(pwd)
W=/tmp/pdfx-win
FX=27.0.1
JREURL="https://github.com/adoptium/temurin27-binaries/releases/download/jdk-27.0.1.1%2B4/OpenJDK27U-jre_x64_windows_hotspot_27.0.1.1_4.zip"
JDKURL="https://github.com/adoptium/temurin27-binaries/releases/download/jdk-27.0.1.1%2B4/OpenJDK27U-jdk_x64_windows_hotspot_27.0.1.1_4.zip"
mkdir -p "$W"
echo "Building..."
./mvnw -q install -DskipTests
cd "$W"
[ -f jre.zip ] || curl -L -f -o jre.zip "$JREURL"
[ -f jdk.zip ] || curl -L -f -o jdk.zip "$JDKURL"
for a in base controls graphics; do
  [ -f javafx-$a-$FX-win.jar ] || curl -f -o javafx-$a-$FX-win.jar \
    "https://repo.maven.apache.org/maven2/org/openjfx/javafx-$a/$FX/javafx-$a-$FX-win.jar"
done
# the Windows program launcher that jpackage uses, taken from the Windows JDK
if [ ! -f ext/jdk.jpackage/jdk/jpackage/internal/resources/jpackageapplauncherw.exe ]; then
  unzip -q -o jdk.zip "*/lib/modules"
  jimage extract --include "regex:.*jpackageapplauncherw\.exe" --dir ext */lib/modules
fi
rm -rf out jreext && mkdir -p out/PDFx/app/lib
unzip -q jre.zip -d jreext && mv jreext/* out/PDFx/runtime
cp ext/jdk.jpackage/jdk/jpackage/internal/resources/jpackageapplauncherw.exe out/PDFx/PDFx.exe
cp "$ROOT"/pdfx-app/target/pdfx-app-*.jar out/PDFx/app/pdfx-app.jar
cp "$ROOT"/pdfx-app/target/lib/*.jar out/PDFx/app/lib/
rm -f out/PDFx/app/lib/javafx-*-mac*.jar out/PDFx/app/lib/javafx-*-linux*.jar
cp javafx-*-$FX-win.jar out/PDFx/app/lib/
cd out/PDFx/app
{ printf '%s\n' "[Application]" 'app.classpath=$APPDIR\pdfx-app.jar' "app.mainclass=io.github.pdfx.app.Launcher"
  for j in lib/*.jar; do printf 'app.classpath=$APPDIR\\lib\\%s\n' "$(basename "$j")"; done
  printf '%s\n' "" "[JavaOptions]" "java-options=--enable-native-access=ALL-UNNAMED" "java-options=-XX:MaxRAMPercentage=50"
} | sed 's/$/\r/' > PDFx.cfg
cp "$ROOT/installers/windows/Read me.txt" "$W/out/PDFx/" 2>/dev/null || true
cd "$W/out" && rm -f PDFx-Windows.zip && zip -q -r -9 PDFx-Windows.zip PDFx
cp PDFx-Windows.zip "$ROOT/"
echo "Done: $ROOT/PDFx-Windows.zip  (unzip on Windows, double-click PDFx\\PDFx.exe)"
