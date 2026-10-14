#!/system/bin/sh
# ============================================================
# ClusterMirror T2 测试版 · 车机端安装脚本（无守护进程）
#
# 目标：验证「安全虚拟显示」(VIRTUAL_DISPLAY_FLAG_SECURE) 能否承载 FLAG_SECURE 画面，
#       从而彻底去掉 root 守护进程。
#
# 用法（车机 adb root 的 "#" 下）：
#     sh /data/local/tmp/install_t2.sh           只安装
#     sh /data/local/tmp/install_t2.sh auto      安装完自动 reboot（推荐）
#
# 前置：电脑已 adb push 好 APK
#     adb push <APK> /data/local/tmp/ClusterMirrorRS.apk
#
# 与 install_new_car.sh 的差异：
#   * 权限白名单【多授予】CAPTURE_SECURE_VIDEO_OUTPUT（T2 的关键）
#   * 【移除】init 服务定义 —— 不再需要守护进程
#   * 增加「权限是否真的授予」的验证，这是 T2 成败的第一道判据
#   * 不再安装 init 用的 priv-app classpath（APK 放 priv-app 只为拿权限）
#
# 回滚：重新跑 install_new_car.sh 即可（它会重新前插 init 服务定义）
# ============================================================

PKG=com.driver.clustermirror.rs
APK=/data/local/tmp/ClusterMirrorRS.apk
DIR=/system/priv-app/ClusterMirrorRS
SYSAPK=$DIR/ClusterMirrorRS.apk
XML=/system/etc/permissions/privapp-permissions-clustermirror-rs.xml
HW=/system/etc/init/hw
SRC=$HW/init.aee.rc
TMP=/data/local/tmp
AUTO="$1"
PASS=0
FAIL=0

ok() { echo "   [OK]   $1"; PASS=$((PASS + 1)); }
ng() { echo "   [FAIL] $1"; FAIL=$((FAIL + 1)); }
note() { echo "   [注意] $1"; }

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

echo "============================================================"
echo " ClusterMirror T2 测试版安装（无守护进程 / 安全虚拟显示）"
echo "============================================================"

# ================= 【0】前置检查 =================
echo "[0/6] 前置检查"
if [ -f "$APK" ]; then
  SZ=$(ls -l $APK | awk '{print $5}')
  echo "   APK : $APK  大小=$SZ"
  if [ "$SZ" -gt 100000 ] 2>/dev/null; then ok "APK 大小正常"; else ng "APK 太小，push 可能不完整"; fi
else
  echo "   !! 找不到 $APK"
  echo "      请在电脑执行： adb push \"<APK完整路径>\" $APK"
  exit 1
fi
if [ -f "$SRC" ]; then ok "找到 $SRC"; else ng "找不到 $SRC"; exit 1; fi
echo "   槽位 slot_suffix=[$(getprop ro.boot.slot_suffix)]  uptime=$(cat /proc/uptime | awk '{print int($1)}')s"
echo "   当前守护进程 init.svc.clustermirror=[$(getprop init.svc.clustermirror)]"
echo ""

# ================= 【1】remount =================
echo "[1/6] remount 根分区可写"
RW=0
mount -o rw,remount /dev/root / 2>/dev/null && RW=1
[ $RW -eq 0 ] && mount -o rw,remount / 2>/dev/null && RW=1
[ $RW -eq 0 ] && mount -o rw,remount /system 2>/dev/null && RW=1
[ $RW -eq 0 ] && mount -o remount,rw / 2>/dev/null && RW=1
if [ $RW -eq 0 ]; then
  SLOT=$(getprop ro.boot.slot_suffix)
  for p in /dev/block/by-name/system$SLOT /dev/block/by-name/system \
           /dev/block/by-name/system_a /dev/block/by-name/system_b; do
    if [ -e "$p" ]; then
      RDEV=$(readlink -f "$p" 2>/dev/null)
      blockdev --setrw "$RDEV" 2>/dev/null
      mount -o rw,remount / 2>/dev/null && RW=1
      break
    fi
  done
fi
if touch /system/.cmwrite 2>/dev/null; then rm -f /system/.cmwrite; ok "/system 可写"; else
  ng "/system 不可写"; echo "   → 请手动 remount 后重跑"; exit 1
fi
echo ""

# ================= 【2】放置 priv-app APK =================
echo "[2/6] 放置 priv-app APK（只为拿特权权限）"
mkdir -p $DIR
if [ -f "$SYSAPK" ]; then
  cp -f "$SYSAPK" $TMP/ClusterMirrorRS.apk.sysbak
  echo "   旧 priv-app APK 已备份 → $TMP/ClusterMirrorRS.apk.sysbak"
fi
rm -f "$SYSAPK"
if cp -f "$APK" "$SYSAPK"; then ok "已复制 APK"; else ng "复制 APK 失败"; fi
chmod 644 "$SYSAPK"
chown root:root "$SYSAPK"
ls -l "$SYSAPK"
echo ""

# ================= 【3】权限白名单（T2 关键）=================
echo "[3/6] 权限白名单（CAPTURE_VIDEO_OUTPUT + CAPTURE_SECURE_VIDEO_OUTPUT）"
[ -f "$XML" ] && cp -f "$XML" $TMP/privapp-permissions-clustermirror-rs.xml.bak
cat > $XML << 'EOF'
<?xml version="1.0" encoding="utf-8"?>
<permissions>
    <privapp-permissions package="com.driver.clustermirror.rs">
        <permission name="android.permission.CAPTURE_VIDEO_OUTPUT"/>
        <permission name="android.permission.CAPTURE_SECURE_VIDEO_OUTPUT"/>
    </privapp-permissions>
</permissions>
EOF
chmod 644 $XML
chown root:root $XML
if grep -q "CAPTURE_SECURE_VIDEO_OUTPUT" "$XML"; then ok "白名单含 CAPTURE_SECURE_VIDEO_OUTPUT"; else ng "白名单缺少 SECURE 权限"; fi
cat $XML | sed 's/^/     | /'
echo ""

# ================= 【4】移除守护进程 init 服务定义 =================
echo "[4/6] 移除 init 服务定义（T2 不再需要守护进程）"
cp -f "$SRC" $TMP/init.aee.rc.before_t2
strip_head "$SRC" > $TMP/aee.body.t2
BEL=$(wc -l < $TMP/aee.body.t2)
echo "   剥离旧头后剩余行数: $BEL"
SVC_OLD=$(grep -c '^service clustermirror ' "$SRC")
ST_OLD=$(grep -cE '^[[:space:]]*start[[:space:]]+clustermirror[[:space:]]*$' "$SRC")
echo "   原文件: service 定义=$SVC_OLD 个, start clustermirror=$ST_OLD 处"
if [ "$BEL" -lt 5 ]; then ng "内容异常，未改 .rc，中止"; exit 1; fi
SVC_NEW=$(grep -c '^service clustermirror ' $TMP/aee.body.t2)
ST_NEW=$(grep -cE '^[[:space:]]*start[[:space:]]+clustermirror[[:space:]]*$' $TMP/aee.body.t2)
echo "   剥离后校验: service=$SVC_NEW(须0) start-clustermirror=$ST_NEW(须0)"
if [ "$SVC_NEW" != "0" ] || [ "$ST_NEW" != "0" ]; then
  ng "剥离未干净，未改 .rc，中止。请把以上输出发我"
  exit 1
fi
cp -f $TMP/aee.body.t2 "$SRC"
chmod 644 "$SRC"
chown root:root "$SRC"
ok "init 服务定义已移除（守护进程开机不再启动）"
# 顺带清掉旧式集中式 rc（若存在，且不在被加载路径上也无害）
[ -f /system/etc/init/clustermirror.rc ] && note "遗留 /system/etc/init/clustermirror.rc（该目录不被加载，无害）"
echo ""

# ================= 【5】先不装数据区（保持单一来源，便于判定权限）=================
echo "[5/6] 暂不装数据区 App"
echo "   说明：本轮只保留 priv-app 这一份，目的是让\"特权权限是否授予\"的判定干净。"
echo "   待重启后确认权限 OK，再由电脑端脚本按需 pm install 拿桌面图标（并复核权限是否还在）。"
[ -f /system/etc/init/hw/clustermirror.rc ] && note "遗留 /system/etc/init/hw/clustermirror.rc（旧式，无害）"
echo ""

# ================= 【6】自检 =================
echo "[6/6] 自检"
[ -f "$SYSAPK" ] && ok "priv-app APK 在位" || ng "priv-app APK 缺失"
A1=$(ls -l $APK 2>/dev/null | awk '{print $5}')
A2=$(ls -l "$SYSAPK" 2>/dev/null | awk '{print $5}')
if [ -n "$A1" ] && [ "$A1" = "$A2" ]; then ok "priv-app APK 与源文件大小一致 ($A1)"; else ng "大小不一致 ($A1 vs $A2)"; fi
grep -q "CAPTURE_SECURE_VIDEO_OUTPUT" "$XML" && ok "白名单含 SECURE 权限" || ng "白名单缺少 SECURE 权限"
SVC2=$(grep -c '^service clustermirror ' "$SRC")
[ "$SVC2" = "0" ] && ok "init: 守护进程定义已清除" || ng "init: 仍残留 service 定义=$SVC2"

echo ""
echo "   当前权限授予状态（重启前通常还是 denied，属正常）："
dumpsys package "$PKG" 2>/dev/null | grep -iE "CAPTURE_VIDEO_OUTPUT|CAPTURE_SECURE" | sed 's/^/     | /'

echo ""
echo "============================================================"
echo " 安装自检：通过 $PASS 项，失败 $FAIL 项"
if [ "$FAIL" -gt 0 ]; then
  echo " !! 有未通过项，建议把以上完整输出发我。"
else
  echo " 全部通过。"
fi
echo "============================================================"
echo ""
echo " ⚠️ 特权权限必须【重启】后才由 PackageManager 授予。"
echo "    所以下一步一定要真重启（不是锁车待机）。"

if [ "$AUTO" = "auto" ]; then
  echo " 3 秒后自动重启..."
  sleep 3
  reboot
else
  echo " 现在请执行:  reboot"
fi
