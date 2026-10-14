#!/system/bin/sh
# ============================================================
# ClusterMirror 守护进程自启修复（v3）
# 在 adb root 的 "#" 提示符下执行：sh /data/local/tmp/fix_daemon_autostart.sh
#
#   A. 打印诊断
#   B. 重写 init.aee.rc 头部：去掉 oneshot + 加 on boot 触发（正确缩进）
#   C. 数字校验通过才落盘
# 可安全重复执行（幂等：整块剥离旧头后重新前插）。
# 改完必须【真重启】，init 才会重新解析 .rc。
# ============================================================

HW=/system/etc/init/hw
TMP=/data/local/tmp
SRC=$HW/init.aee.rc

# ---------- 整块剥离我们插入的头（幂等）----------
# 只作用于文件开头：把"我们头部"的行逐行吃掉，遇到第一条真实内容即停。
# 兼容：无头 / 旧头(含 oneshot) / 新头 / 有缩进或无缩进。
strip_head() {
  awk '
    BEGIN { head = 1 }
    head {
      if ($0 ~ /^service clustermirror[ ]/) next
      if ($0 ~ /^[[:space:]]*user[[:space:]]+root[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*group[[:space:]]+root[[:space:]]+graphics[[:space:]]+input[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*disabled[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*oneshot[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*on[[:space:]]+boot[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*on[[:space:]]+property:sys\.boot_completed=1[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*start[[:space:]]+clustermirror[[:space:]]*$/) next
      if ($0 ~ /^[[:space:]]*$/) next
      head = 0
    }
    { print }
  ' "$1"
}

echo "################ A. 修复前诊断 ################"
echo "init.svc.clustermirror  = [$(getprop init.svc.clustermirror)]"
echo "sys.boot_completed      = [$(getprop sys.boot_completed)]"
echo "uptime(秒)              = $(cat /proc/uptime)"
echo "btime(开机时刻,epoch)   = $(grep btime /proc/stat)"
echo "now(epoch)              = $(date +%s)"
echo "init.aee.rc             = $(ls -l $SRC)"
echo "-- 头部缩进计数（数字，不受复制丢空格影响）--"
H12=$(head -12 $SRC)
echo "  未缩进 'user root'              : $(echo "$H12" | grep -c '^user root')"
echo "  已缩进 '    user root'          : $(echo "$H12" | grep -c '^    user root')"
echo "  未缩进 'start clustermirror'    : $(echo "$H12" | grep -c '^start clustermirror')"
echo "  已缩进 '    start clustermirror': $(echo "$H12" | grep -c '^    start clustermirror')"
echo "-- dmesg 中 init 解析相关日志 --"
dmesg 2>/dev/null | grep -iE 'init\.aee|Invalid section|invalid keyword' | tail -20
echo "###############################################"
echo ""

# ---- 0) remount ----
mount -o rw,remount /dev/root / 2>/dev/null || mount -o rw,remount / 2>/dev/null
if touch /system/.cmwrite 2>/dev/null; then
  rm -f /system/.cmwrite
else
  echo "!! /system 不可写，请手动 remount 后重试"
  exit 1
fi

# ---- 1) 备份 ----
cp -f $SRC $TMP/init.aee.rc.before
echo "== 已备份当前 init.aee.rc -> $TMP/init.aee.rc.before =="

# ---- 2) 整块剥离旧头 ----
strip_head $SRC > $TMP/aee.body
BL=$(wc -l < $TMP/aee.body)
echo "== 剥离旧头后的 body 行数: $BL"
echo "-- body 前 5 行（应为 aee 原 rc 开头）--"
head -5 $TMP/aee.body
if [ "$BL" -lt 10 ]; then
  echo "!! body 过短，剥头可能出错，中止未写入。请把以上输出发我。"
  exit 1
fi

# ---- 3) 新头 ----
cat > $TMP/head.txt << 'EOF'
service clustermirror /system/bin/app_process -Djava.class.path=/system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk /system/bin com.driver.clustermirror.rs.CaptureServer socket 24680 1920 720 30
    user root
    group root graphics input
    disabled

on boot
    start clustermirror

on property:sys.boot_completed=1
    start clustermirror

EOF

cat $TMP/head.txt $TMP/aee.body > $TMP/init.aee.rc.new
chmod 644 $TMP/init.aee.rc.new

# ---- 4) 校验（全局查 service/start，头部查缩进与 oneshot）----
SVC=$(grep -c '^service clustermirror ' $TMP/init.aee.rc.new)
ST=$(grep -cE '^[[:space:]]*start[[:space:]]+clustermirror[[:space:]]*$' $TMP/init.aee.rc.new)
NH=$(head -12 $TMP/init.aee.rc.new)
ID1=$(echo "$NH" | grep -c '^    user root')
OSH=$(echo "$NH" | grep -c 'oneshot')
echo "-- 新文件前 12 行 --"
head -12 $TMP/init.aee.rc.new
echo "== 校验: service=$SVC(须1) start-clustermirror=$ST(须2) 缩进user=$ID1(须1) oneshot=$OSH(须0) =="
if [ "$SVC" != "1" ] || [ "$ST" != "2" ] || [ "$ID1" != "1" ] || [ "$OSH" != "0" ]; then
  echo "!! 校验失败，未写入系统。请把以上输出发我再处理。"
  exit 1
fi

# ---- 5) 落盘 ----
cp -f $TMP/init.aee.rc.new $SRC
chmod 644 $SRC
chown root:root $SRC
echo "== 已写入 $SRC =="
echo "== 完成。现在执行: reboot  （必须真重启，不能只锁车待机）=="
