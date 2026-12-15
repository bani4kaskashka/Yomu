@echo off
rem Builds the installable APK. Output: app\build\outputs\apk\release\app-release.apk
for /d %%D in ("%USERPROFILE%\dev-tools\jdk\jdk-*") do set "JAVA_HOME=%%D"
set "ANDROID_HOME=%USERPROFILE%\dev-tools\android-sdk"
call "%~dp0gradlew.bat" -p "%~dp0." assembleRelease %*
