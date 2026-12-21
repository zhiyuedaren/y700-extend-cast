@echo off
set ADB=D:\dev\tools\android-sdk\platform-tools\adb.exe
set S=192.168.124.9:5555
for /L %%i in (1,1,6) do (
  %ADB% connect %S% >nul 2>&1
  for /f "delims=" %%x in ('%ADB% -s %S% get-state 2^>nul') do if "%%x"=="device" goto connected
  ping -n 2 127.0.0.1 >nul
)
echo ADB_NOT_READY
exit /b 1
:connected
set BASE=D:\code\Y700\y700-extend-cast
%ADB% -s %S% exec-out "cat /sdcard/%1" > "%BASE%\%2"
%ADB% -s %S% exec-out "cat /sdcard/%3" > "%BASE%\%4"
%ADB% -s %S% exec-out "cat /sdcard/%5" > "%BASE%\%6"
%ADB% -s %S% exec-out "cat /sdcard/%7" > "%BASE%\%8"
exit /b 0