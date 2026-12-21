cp /data/local/tmp/service.sh /data/adb/modules/y700ext/service.sh
cp /data/local/tmp/module.prop /data/adb/modules/y700ext/module.prop
cp /data/local/tmp/Y700Probe.apk /data/adb/modules/y700ext/app/Y700Probe.apk
chmod 755 /data/adb/modules/y700ext/service.sh
for p in $(ps -A -o PID,NAME | awk '$2=="app_process"{print $1}'); do kill $p; done
sleep 0.4
: > /data/local/tmp/y700inj.log
CLASSPATH=/data/adb/modules/y700ext/app/Y700Probe.apk nohup /system/bin/app_process /system/bin com.y700.probe.Injector >>/data/local/tmp/y700inj.log 2>&1 &
sleep 0.8
ps -A -o PID,USER,NAME,ARGS | grep app_process | grep -v grep
