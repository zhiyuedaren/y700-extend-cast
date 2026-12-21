#!/bin/bash
# 轮询抓取 PopupWindow 的属主信息
A="D:/dev/tools/android-sdk/platform-tools/adb.exe"
S=192.168.124.9:5555
END=$((SECONDS + ${1:-60}))
while [ $SECONDS -lt $END ]; do
  OUT=$("$A" -s $S shell "dumpsys window windows | grep -A 6 'Window{.*PopupWindow' | head -30" 2>&1)
  if echo "$OUT" | grep -q "PopupWindow"; then
    echo "### $(date +%H:%M:%S) 捕获"
    echo "$OUT" | cut -c1-220
    echo "### focus: $("$A" -s $S shell "dumpsys window | grep -m2 mCurrentFocus" 2>&1 | tr '\n' ' ')"
  fi
  sleep 0.3
done
echo "done"
