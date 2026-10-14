#!/system/bin/sh
# ============================================================
# ClusterMirror 守护进程状态诊断
# 在 adb root 的 "#" 提示符下执行：sh /data/local/tmp/diag_daemon.sh
# 把完整输出贴回来即可定位"守护进程为什么没起来"。
# ============================================================

echo "==== 1) init 服务状态 ===="
echo "init.svc.clustermirror = [$(getprop init.svc.clustermirror)]"
echo "sys.boot_completed     = [$(getprop sys.boot_completed)]"
echo "     (svc 为空 -> init 根本没加载到该服务；=stopped -> 加载了但没运行；=running -> 在跑)"
echo ""

echo "==== 2) 系统已运行时长（判断是否真重启过）===="
cat /proc/uptime
echo "    (第一列是秒。若上千上万秒，说明自上次开机已连续运行很久 = 熄火只是待机，非真重启)"
echo ""

echo "==== 3) 守护进程进程 / 监听端口 ===="
ps -A 2>/dev/null | grep -E 'app_process|CaptureServer'
echo "--- 24680 端口监听（十六进制 6068）---"
( netstat -ltn 2>/dev/null || cat /proc/net/tcp ) | grep -iE ':6068|24680' | head
echo ""

echo "==== 4) init 关于 clustermirror 的内核日志 ===="
dmesg 2>/dev/null | grep -i clustermirror | tail -20
echo ""

echo "==== 5) 当前 init.aee.rc 的内联头（重点看 classpath 路径！）===="
head -12 /system/etc/init/hw/init.aee.rc
echo ""

echo "==== 6) 实际用的 APK 是否在位 ===="
echo "--- /system 路径 ---"
ls -l /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk 2>&1
echo "--- /data/local/tmp 路径（曾被删的）---"
ls -l /data/local/tmp/*.apk 2>&1
echo ""
echo "==== 诊断结束，请把以上全部输出贴回 ===="
