@echo off
rem ---------------------------------------------------------------------------------------------
rem  Builds PDFx as a normal Windows program (Java is included, nothing else has to be installed).
rem  Run this ON WINDOWS with a JDK 25 or newer installed (from any folder).
rem
rem    installers\windows\package-windows.bat           -> target\package\PDFx\PDFx.exe   (a folder: zip it, copy it, run PDFx.exe)
rem    installers\windows\package-windows.bat installer -> target\package\PDFx-0.1.0.exe  (a setup program with Start menu and
rem                                     desktop shortcuts; needs the free WiX Toolset: https://wixtoolset.org)
rem ---------------------------------------------------------------------------------------------
setlocal
rem the project folder is two levels above this script (installers\windows\)
cd /d "%~dp0..\.."

where jpackage >nul 2>nul
if errorlevel 1 (
  echo jpackage was not found. Install a JDK 25 or newer ^(e.g. https://adoptium.net^) and add its bin folder to PATH.
  exit /b 1
)

echo Building...
call mvnw.cmd -q install -DskipTests
if errorlevel 1 exit /b 1

if exist target\package rmdir /s /q target\package
mkdir target\package\input
copy /y pdfx-app\target\pdfx-app-0.1.0-SNAPSHOT.jar target\package\input\ >nul
xcopy /e /i /q /y pdfx-app\target\lib target\package\input\lib >nul

set COMMON=--name PDFx --app-version 0.1.0 --vendor PDFx --description "PDF viewer and editor" ^
 --input target\package\input --main-jar pdfx-app-0.1.0-SNAPSHOT.jar --main-class io.github.pdfx.app.Launcher ^
 --icon packaging\pdfx.ico --dest target\package ^
 --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-XX:MaxRAMPercentage=50"

if /i "%1"=="installer" (
  echo Creating the installer...
  jpackage --type exe %COMMON% --win-menu --win-shortcut --win-dir-chooser --win-per-user-install ^
    --win-upgrade-uuid 6d1c5b3e-4f0e-4c3a-9a7e-2f7b8d9e1a42 --file-associations packaging\pdf-association.properties
  if errorlevel 1 exit /b 1
  echo.
  echo Done: target\package\PDFx-0.1.0.exe  ^(copy it to the other laptop and run it^)
) else (
  echo Creating the program folder...
  jpackage --type app-image %COMMON%
  if errorlevel 1 exit /b 1
  echo.
  echo Done: target\package\PDFx\PDFx.exe  ^(copy the whole PDFx folder, e.g. as a zip^)
)
endlocal
