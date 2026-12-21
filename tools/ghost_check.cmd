@echo off
set ADB=D:\dev\tools\android-sdk\platform-tools\adb.exe
set S=192.168.124.9:5555
set OUT=%~1
if "%OUT%"=="" set OUT=D:\code\Y700\y700-extend-cast\ghost.png
for /L %%i in (1,1,6) do (
  %ADB% connect %S% >nul 2>&1
  for /f "delims=" %%x in ('%ADB% -s %S% get-state 2^>nul') do if "%%x"=="device" (
    %ADB% -s %S% exec-out screencap -p > "%OUT%"
    exit /b 0
  )
  ping -n 2 127.0.0.1 >nul
)
echo ADB_NOT_READY
exit /b 1