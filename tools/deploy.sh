#!/bin/bash
# 构建后的部署：安装 APK、同步模块文件、重启 root 守护进程
export MSYS_NO_PATHCONV=1
ADB="/d/dev/tools/android-sdk/platform-tools/adb.exe"
SERIAL=192.168.124.9:5555
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1
"$ADB" connect $SERIAL >/dev/null
cp probe/out/probe.apk module/y700ext/app/Y700Probe.apk
"$ADB" -s $SERIAL install -r --no-incremental probe/out/probe.apk 2>&1 | tail -1
"$ADB" -s $SERIAL push "tools/deploy_daemon.sh" /data/local/tmp/deploy_daemon.sh >/dev/null || exit 1
for f in service.sh module.prop app/Y700Probe.apk; do
  "$ADB" -s $SERIAL push "module/y700ext/$f" "/data/local/tmp/$(basename "$f")" >/dev/null || exit 1
done
"$ADB" -s $SERIAL shell "su 0 -c 'sh /data/local/tmp/deploy_daemon.sh'"
