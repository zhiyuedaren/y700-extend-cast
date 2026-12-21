#!/bin/bash
# 精确采样：display 列表 + 每个 display 的状态栏/导航栏可见性 + 焦点 + 窗口数
A="D:/dev/tools/android-sdk/platform-tools/adb.exe"
S=192.168.124.9:5555
N=${1:-40}
for i in $(seq 1 $N); do
  T=$(date +%H:%M:%S)
  echo "### $T sample=$i"
  "$A" -s $S shell "dumpsys window displays | grep -E 'Display: mDisplayId=|type=statusBars|type=navigationBars' | sed -e 's/ frame=.*visible=/ vis=/' -e 's/ flags=.*//' -e 's/InsetsSource id=[0-9a-f]* type=//' -e 's/^ *//'" 2>&1
  echo "-- focus/win --"
  "$A" -s $S shell "dumpsys window | grep -m2 'mCurrentFocus'; dumpsys window windows | grep -c '^  Window #'" 2>&1
done
