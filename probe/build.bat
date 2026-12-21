@echo off
setlocal
set JAVA_HOME=D:\dev\tools\jdk17
set SDK=D:\dev\tools\android-sdk
set BT=%SDK%\build-tools\35.0.0
set AJ=%SDK%\platforms\android-35\android.jar
set KS=%~dp0..\.tools\debug.keystore
set OUT=%~dp0out

cd /d %~dp0
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%\classes"
mkdir "%OUT%\dex"
mkdir "%OUT%\gen"

if not exist "%KS%" (
  "%JAVA_HOME%\bin\keytool.exe" -genkeypair -keystore "%KS%" -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Y700Probe,O=Y700,C=CN"
)

"%BT%\aapt2.exe" link -o "%OUT%\base.apk" -I "%AJ%" --manifest AndroidManifest.xml --java "%OUT%\gen" --min-sdk-version 29 --target-sdk-version 35
if errorlevel 1 goto :fail

"%JAVA_HOME%\bin\javac.exe" -encoding UTF-8 -source 1.8 -target 1.8 -classpath "%AJ%" -d "%OUT%\classes" src\com\y700\probe\*.java
if errorlevel 1 goto :fail

"%JAVA_HOME%\bin\jar.exe" cf "%OUT%\classes.jar" -C "%OUT%\classes" .
call "%BT%\d8.bat" --lib "%AJ%" --min-api 29 --output "%OUT%\dex" "%OUT%\classes.jar"
if errorlevel 1 goto :fail

"%JAVA_HOME%\bin\jar.exe" -uf "%OUT%\base.apk" -C "%OUT%\dex" classes.dex
if errorlevel 1 goto :fail

"%BT%\zipalign.exe" -f 4 "%OUT%\base.apk" "%OUT%\aligned.apk"
if errorlevel 1 goto :fail

call "%BT%\apksigner.bat" sign --ks "%KS%" --ks-pass pass:android --key-pass pass:android --out "%OUT%\probe.apk" "%OUT%\aligned.apk"
if errorlevel 1 goto :fail

echo BUILD_OK %OUT%\probe.apk
goto :eof
:fail
echo BUILD_FAIL
exit /b 1
