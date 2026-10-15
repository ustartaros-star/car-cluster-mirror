#!/system/bin/sh
# ============================================================
# ClusterMirror「仪表盘投屏RS」彻底清除 v1
#   目标：把车机恢复到「从没装过这个 App」的状态，用于干净地验证新版本
#
# 用法（车机上，adb root 的 "#" 下）：
#     sh /data/local/tmp/uninstall_all.sh check        只检查，不动任何东西
#     sh /data/local/tmp/uninstall_all.sh              执行清除（会二次确认）
#     sh /data/local/tmp/uninstall_all.sh force        执行清除，不确认
#     sh /data/local/tmp/uninstall_all.sh force auto   清除后自动真重启
#
# 清掉的东西：
#   /system/etc/init/hw/init.aee.rc 里内插的 clustermirror 服务定义（★关键）
#   /system/priv-app/ClusterMirrorRS/
#   /system/etc/permissions/privapp-permissions-clustermirror-rs.xml
#   /system/etc/init/hw/clustermirror.rc 等遗留 rc
#   数据区包 /data/app/com.driver.clustermirror.rs-*（pm uninstall）
#   /data/data、/data/user/0、/data/user_de/0 下的应用数据
#   /sdcard/Android/data/... 外部数据（诊断报告、截图）
#   /data/local/tmp 下的遗留脚本与 apk
#
# 风险声明：
#   init.aee.rc 是【开机启动】的关键文件，改错会开不了机。
#   本脚本先备份、再剥头、再做 5 项校验，任何一项不过就【不写入】。
#   但仍强烈建议：先跑 check 看一眼，再执行清除。
# ============================================================

PKG=com.driver.clustermirror.rs
DIR=/system/priv-app/ClusterMirrorRS
SYSAPK=$DIR/ClusterMirrorRS.apk
XML=/system/etc/permissions/privapp-permissions-clustermirror-rs.xml
HW=/system/etc/init/hw
SRC=$HW/init.aee.rc
TMP=/data/local/tmp
BK=$TMP/cm_uninstall_backup
MODE="$1"
AUTO="$2"
PASS=0
FAIL=0

ok()   { echo "   [OK]   $1"; PASS=$((PASS + 1)); }
ng()   { echo "   [FAIL] $1"; FAIL=$((FAIL + 1)); }
note() { echo "   [注意] $1"; }

# ---- 与 install_new_car.sh 里的 strip_head 完全对称：剥掉文件头部的服务块 ----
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
echo " ClusterMirror 彻底清除"
echo " 模式: [${MODE:-normal}]   包名: $PKG"
echo "============================================================"
echo ""

# ================= 【0】现状清点 =================
echo "[0/8] 现状清点"
echo "   init.svc.clustermirror = [$(getprop init.svc.clustermirror)]"
if [ -f "$SYSAPK" ]; then
  echo "   priv-app APK           : 有  ($(ls -l $SYSAPK | awk '{print $5}') 字节)"
else
  echo "   priv-app APK           : 无"
fi
if [ -f "$XML" ]; then echo "   权限白名单 XML         : 有"; else echo "   权限白名单 XML         : 无"; fi
if [ -f "$SRC" ]; then
  if grep -q '^service clustermirror ' "$SRC"; then
    echo "   init 服务定义          : 有（在 $SRC）"
  else
    echo "   init 服务定义          : 无"
  fi
fi
echo "   ---- 包管理器里的记录 ----"
pm path "$PKG" 2>/dev/null | sed 's/^/   /'
ls -d /data/app/$PKG-* 2>/dev/null | sed 's/^/   /'
echo "   ---- 残留进程 ----"
ps -A 2>/dev/null | grep -i clustermirror | sed 's/^/   /'
echo ""

if [ "$MODE" = "check" ]; then
  echo "============================================================"
  echo " check 模式：上面就是现状，什么都没改。"
  echo " 确认无误后执行： sh /data/local/tmp/uninstall_all.sh"
  echo "============================================================"
  exit 0
fi

if [ "$MODE" != "force" ]; then
  echo "------------------------------------------------------------"
  echo " 即将执行【彻底清除】，会修改 init.aee.rc 并重启才能完全生效。"
  echo " 输入 YES 后回车继续，其它任何输入都会中止："
  echo "------------------------------------------------------------"
  read ANS
  if [ "$ANS" != "YES" ]; then
    echo " 已中止，什么都没做。"
    exit 0
  fi
fi

mkdir -p "$BK"
echo ""

# ================= 【1】remount =================
echo "[1/8] remount 根分区可写"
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
if touch /system/.cmwrite 2>/dev/null; then
  rm -f /system/.cmwrite
  ok "/system 可写"
else
  ng "/system 不可写（没 root 或 remount 失败）→ 中止，未做任何修改"
  exit 1
fi
echo ""

# ================= 【2】停守护进程 =================
echo "[2/8] 停守护进程"
setprop ctl.stop clustermirror 2>/dev/null
sleep 1
pkill -f CaptureServer 2>/dev/null
sleep 1
STILL=$(ps -A 2>/dev/null | grep -c -i CaptureServer)
echo "   CaptureServer 残留进程数 = $STILL"
[ "$STILL" = "0" ] && ok "守护进程已停" || note "仍有残留，重启后会清掉"
echo ""

# ================= 【3】移除 init 服务定义（★最需要小心的一步）=================
echo "[3/8] 移除 init 服务定义"
if [ ! -f "$SRC" ]; then
  note "$SRC 不存在，跳过"
elif ! grep -q '^service clustermirror ' "$SRC"; then
  note "文件里没有 'service clustermirror' 定义 → 跳过，【不动这个文件】"
else
  cp -f "$SRC" "$BK/init.aee.rc.before_uninstall"
  echo "   已备份 → $BK/init.aee.rc.before_uninstall"

  BEF=$(wc -l < "$SRC")
  strip_head "$SRC" > "$TMP/aee.new"
  AFT=$(wc -l < "$TMP/aee.new")
  DROP=$((BEF - AFT))
  echo "   行数: $BEF -> $AFT（剥掉 $DROP 行）"

  # ---- 5 项校验，任何一项不过就不写入 ----
  V=1
  if grep -q 'service clustermirror' "$TMP/aee.new"; then ng "校验1: 新文件仍含 service clustermirror"; V=0; else ok "校验1: 新文件不含 service clustermirror"; fi
  if grep -qE 'start[[:space:]]+clustermirror' "$TMP/aee.new"; then ng "校验2: 新文件仍含 start clustermirror"; V=0; else ok "校验2: 新文件不含 start clustermirror"; fi
  if [ "$AFT" -lt 5 ]; then ng "校验3: 新文件只有 $AFT 行，疑似剥多了"; V=0; else ok "校验3: 新文件行数正常($AFT)"; fi
  if [ "$DROP" -lt 1 ]; then ng "校验4: 一行都没剥掉，异常"; V=0; else ok "校验4: 剥掉 $DROP 行（合理范围 1~30）"; fi
  if [ "$DROP" -gt 30 ]; then ng "校验5: 剥掉 $DROP 行，超过上限 30，疑似误删"; V=0; else ok "校验5: 剥离行数未超上限"; fi

  # 额外提示：服务定义是否确实在文件头部（strip_head 只剥头部）
  if head -14 "$SRC" | grep -q '^service clustermirror '; then
    ok "附加: 服务定义确实在文件头部，剥头逻辑适用"
  else
    ng "附加: 服务定义不在前 14 行 → 可能被追加到别处，本脚本不处理，请手工删"
    V=0
  fi

  if [ "$V" = "1" ]; then
    cp -f "$TMP/aee.new" "$SRC"
    chmod 644 "$SRC"
    chown root:root "$SRC"
    ok "init 服务定义已移除"
    echo "   ---- 改动后前 6 行 ----"
    head -6 "$SRC" | sed 's/^/     | /'
  else
    ng "有校验未通过 → 【未写入】，$SRC 保持原样。请把以上输出发我。"
  fi
fi
echo ""

# ================= 【4】删 priv-app / 白名单 / 遗留 rc =================
echo "[4/8] 删除 priv-app / 权限白名单 / 遗留 rc"
if [ -f "$SYSAPK" ]; then
  cp -f "$SYSAPK" "$BK/ClusterMirrorRS.apk.sysbak"
  echo "   已备份 priv-app APK → $BK/ClusterMirrorRS.apk.sysbak"
fi
[ -f "$XML" ] && cp -f "$XML" "$BK/privapp-permissions-clustermirror-rs.xml.bak" && echo "   已备份权限白名单 → $BK/"

rm -rf "$DIR"
[ -e "$DIR" ] && ng "$DIR 仍存在" || ok "已删除 $DIR"

rm -f "$XML"
[ -e "$XML" ] && ng "$XML 仍存在" || ok "已删除权限白名单"

rm -f "$HW/clustermirror.rc"
rm -f /system/etc/init/clustermirror.rc
rm -f /system/etc/permissions/privapp-permissions-clustermirror*.xml
ok "已清理遗留 rc / 白名单残留"
echo ""

# ================= 【5】卸载数据区包 =================
echo "[5/8] 卸载数据区包"
pm uninstall "$PKG" 2>&1 | sed 's/^/   /'
pm uninstall --user 0 "$PKG" 2>&1 | sed 's/^/   /'
rm -rf /data/app/$PKG-*
rm -rf /data/app/*/$PKG-*
LEFT=$(pm path "$PKG" 2>/dev/null)
if [ -n "$LEFT" ]; then
  note "pm path 仍返回：$LEFT"
  note "（重启前包管理器有缓存是正常的；重启后应彻底消失）"
else
  ok "包已从包管理器消失"
fi
echo ""

# ================= 【6】清应用数据 =================
echo "[6/8] 清应用数据与外部文件"
rm -rf "/data/data/$PKG"
rm -rf "/data/user/0/$PKG"
rm -rf "/data/user_de/0/$PKG"
rm -rf "/data/misc/profiles/cur/0/$PKG"
rm -rf "/data/misc/profiles/ref/$PKG"
rm -rf "/storage/emulated/0/Android/data/$PKG"
rm -rf "/sdcard/Android/data/$PKG"
rm -rf "/storage/emulated/0/Android/media/$PKG"
ok "已清 /data/data、/data/user/0、/data/user_de/0、外部 Android/data、进度档案"

rm -f /data/dalvik-cache/*/*clustermirror* 2>/dev/null
rm -f /data/dalvik-cache/*clustermirror* 2>/dev/null
echo ""

# ================= 【7】清 /data/local/tmp 遗留 =================
echo "[7/8] 清 /data/local/tmp 遗留"
echo "   ---- 清理前 ----"
ls -l "$TMP" 2>/dev/null | grep -i -e clustermirror -e aee -e privapp -e diag_daemon | sed 's/^/   /'
rm -f $TMP/ClusterMirrorRS.apk
rm -f $TMP/ClusterMirrorRS.apk.prev
rm -f $TMP/ClusterMirrorRS.apk.sysbak
rm -f $TMP/init.aee.rc.before
rm -f $TMP/init.aee.rc.new
rm -f $TMP/aee.body
rm -f $TMP/head.txt
rm -f $TMP/privapp-permissions-clustermirror-rs.xml
rm -f $TMP/privapp-permissions-clustermirror-rs.xml.bak
rm -f $TMP/diag_daemon.sh
rm -f $TMP/fix_daemon_autostart.sh
rm -f $TMP/install_new_car.sh
rm -f $TMP/uninstall_all.sh
ok "已清 apk / init 中间文件 / 旧安装脚本"
echo "   备份保留在：$BK（确认没问题后自己删： rm -rf $BK）"
echo ""

# ================= 【8】自检 =================
echo "[8/8] 清除结果自检"
[ -e "$DIR" ] && ng "priv-app 目录仍在" || ok "priv-app 目录已删"
[ -e "$XML" ] && ng "权限白名单仍在" || ok "权限白名单已删"
if [ -f "$SRC" ]; then
  grep -q 'service clustermirror' "$SRC" && ng "init.aee.rc 里仍有 clustermirror 定义" || ok "init.aee.rc 已无 clustermirror 定义"
else
  note "$SRC 不存在（异常，请确认）"
fi
[ -e "/data/data/$PKG" ] && ng "应用数据仍在" || ok "应用数据已清"
[ -e "/storage/emulated/0/Android/data/$PKG" ] && ng "外部数据仍在" || ok "外部数据已清"
echo ""

echo "============================================================"
echo " 自检：通过 $PASS 项，失败 $FAIL 项"
if [ "$FAIL" -gt 0 ]; then
  echo " 有未通过项，建议把以上完整输出发我。"
else
  echo " 全部通过。"
fi
echo "------------------------------------------------------------"
echo " 必须【真重启】才能完全生效（init.aee.rc 改动 + 包扫描缓存）"
echo " 注意：锁车待机不算重启，要真的关机再开 / 或用 reboot"
echo "============================================================"
echo ""

if [ "$AUTO" = "auto" ]; then
  echo " 3 秒后自动重启 ..."
  sleep 3
  reboot
else
  echo " 现在请执行：  reboot"
  echo ""
  echo " 重启后这样确认已经彻底干净（adb root 下）："
  echo "   pm path $PKG                                   # 期望：什么都不输出"
  echo "   getprop init.svc.clustermirror                 # 期望：空"
  echo "   ls /system/priv-app/ClusterMirrorRS            # 期望：No such file or directory"
  echo "   ls /system/etc/permissions/privapp-permissions-clustermirror-rs.xml   # 期望：Not found"
  echo "   ps -A | grep -i CaptureServer                  # 期望：空"
  echo ""
  echo " 全部为空 = 车机已回到「从没装过」的状态，可以开始干净验证新版本。"
fi
