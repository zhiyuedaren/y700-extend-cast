cp /data/local/tmp/service.sh /data/adb/modules/y700ext/service.sh
cp /data/local/tmp/module.prop /data/adb/modules/y700ext/module.prop
cp /data/local/tmp/Y700Probe.apk /data/adb/modules/y700ext/app/Y700Probe.apk
chmod 755 /data/adb/modules/y700ext/service.sh
LOCK=/data/local/tmp/y700inj_start.lock
i=0
while ! mkdir "$LOCK" 2>/dev/null; do
  i=$((i+1))
  if [ "$i" -gt 30 ]; then
    rm -rf "$LOCK"
    mkdir "$LOCK" 2>/dev/null || true
    break
  fi
  sleep 0.2
done
trap 'rmdir "$LOCK" 2>/dev/null' EXIT

for p in $(pidof app_process 2>/dev/null); do kill $p 2>/dev/null; done
sleep 0.8
for p in $(pidof app_process 2>/dev/null); do kill -9 $p 2>/dev/null; done
sleep 0.3
: > /data/local/tmp/y700inj.log
CLASSPATH=/data/adb/modules/y700ext/app/Y700Probe.apk setsid nohup /system/bin/app_process /system/bin com.y700.probe.Injector >>/data/local/tmp/y700inj.log 2>&1 &
sleep 1.5
ps -A -o PID,USER,NAME,ARGS | grep app_process | grep -v grep
