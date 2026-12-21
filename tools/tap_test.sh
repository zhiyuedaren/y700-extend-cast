#!/system/bin/sh
F=/data/user/0/com.y700.probe/files/inj.fifo
T=$(cat /proc/uptime | awk '{print int($1*1000)}')
echo "mt 0 0 $T $T 1 1078 719 0" > $F
sleep 0.05
T2=$(cat /proc/uptime | awk '{print int($1*1000)}')
echo "mt 1 0 $T $T2 1 1078 719 0" > $F
