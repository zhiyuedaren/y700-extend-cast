#!/bin/bash
# 采样内屏显示模式/刷新率 + 虚拟屏数量 + 屏幕内容哈希（检测闪屏）
A="D:/dev/tools/android-sdk/platform-tools/adb.exe"
S=192.168.124.9:5555
N=${1:-30}
for i in $(seq 1 $N); do
  T=$(date +%H:%M:%S)
  MODE=$("$A" -s $S shell "dumpsys display | grep -m1 'DisplayDeviceInfo{\"内置屏幕\"' | sed -e 's/.*modeId \([0-9]*\), renderFrameRate \([0-9.]*\).*/mode=\1 hz=\2/'" 2>&1 | tr -d '\r')
  DISPS=$("$A" -s $S shell "dumpsys display | grep -oE 'mDisplayId=[0-9]+' | sort -u | tr '\n' ' '" 2>&1 | tr -d '\r')
  H=$("$A" -s $S shell "screencap -p | md5sum | cut -c1-12" 2>&1 | tr -d '\r')
  echo "$T i=$i $MODE | displays:$DISPS | shot=$H"
done
