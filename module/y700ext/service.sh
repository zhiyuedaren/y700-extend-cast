#!/system/bin/sh
export PATH=/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin:$PATH

# 等待系统启动完成（最多 180 秒）
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 180 ]; do
  sleep 1
  i=$((i+1))
done

# 插电时保持常亮，防止息屏导致 HDMI 输出中断
/system/bin/settings put global stay_on_while_plugged_in 15 2>/dev/null

# 开机兜底：清除任何残留的 wm size / density 覆盖（兼容镜像异常退出）
/system/bin/wm size reset >/dev/null 2>&1
/system/bin/wm density reset >/dev/null 2>&1

# ZUI 的“读取应用列表”权限（应用面板/桌面需要），root 直接放行
/system/bin/appops set com.y700.probe GET_INSTALLED_APP allow >/dev/null 2>&1
# 合成泵覆盖层（虚拟屏上 1x1 透明重绘层，防 SF 按需合成漏拍）需要悬浮窗权限
/system/bin/appops set com.y700.probe SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1

APK=/data/adb/modules/y700ext/app/Y700Probe.apk
# 原子 mkdir 互斥锁：防止 service.sh 循环与 deploy 脚本并发重复拉起多个守护
LOCK=/data/local/tmp/y700inj_start.lock
start_daemon() {
  [ -f "$APK" ] || return 0
  (
    mkdir "$LOCK" 2>/dev/null || exit 0
    trap 'rmdir "$LOCK" 2>/dev/null' EXIT
    sleep 0.3
    if [ -z "$(pidof app_process 2>/dev/null)" ]; then
      CLASSPATH=$APK /system/bin/nohup /system/bin/app_process /system/bin com.y700.probe.Injector >>/data/local/tmp/y700inj.log 2>&1 &
      sleep 1
    fi
  )
}
start_daemon

# 守护循环：保持 root 守护进程常驻；HDMI(DP-1) 插入只亮屏识别，不自动拉起 App（用户手动点进控制台）
(
  sleep 2
  last=""
  while true; do
    start_daemon
    appops get com.y700.probe GET_INSTALLED_APP 2>/dev/null | grep -q 'allow' || appops set com.y700.probe GET_INSTALLED_APP allow >/dev/null 2>&1
    appops get com.y700.probe SYSTEM_ALERT_WINDOW 2>/dev/null | grep -q 'allow' || appops set com.y700.probe SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
    cur=$(cat /sys/class/drm/card0-DP-1/status 2>/dev/null)
    if [ "$cur" = "connected" ] && [ "$last" != "connected" ]; then
      /system/bin/input keyevent 224 >/dev/null 2>&1
    fi
    last="$cur"
    sleep 1
  done
) &
