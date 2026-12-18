@echo off
rem Builds the Windows app and zips it. Output: dist\Yomu-PC-windows.zip
for /d %%D in ("%USERPROFILE%\dev-tools\jdk\jdk-*") do set "JAVA_HOME=%%D"
call "%~dp0gradlew.bat" -p "%~dp0." createDistributable %* || exit /b 1
if not exist "%~dp0dist" mkdir "%~dp0dist"
if exist "%~dp0dist\Yomu-PC-windows.zip" del "%~dp0dist\Yomu-PC-windows.zip"
tar -a -c -f "%~dp0dist\Yomu-PC-windows.zip" -C "%~dp0build\compose\binaries\main\app" Yomu || exit /b 1
echo Done: %~dp0dist\Yomu-PC-windows.zip
