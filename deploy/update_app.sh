#!/system/bin/sh
# ============================================================
# ClusterMirror 热更新脚本（更新 APK + 重启守护进程，不重启车机）
#
# 用途：把新 APK 同时更新到
#   1) /system/priv-app/ClusterMirrorRS/  —— 守护进程用它的 classpath
#   2) 数据区（pm install）              —— 界面用
# 然后重启守护进程，让它加载新 APK。
#
# 为什么不用重启车机：守护进程是 init 服务，`ctl.restart` 就能重新拉起，
# 新 APK 会被重新加载。init 服务定义不需要改动。
#
# 用法（车机 root 的 "#" 下）：
#     sh /data/local/tmp/update_app.sh
#
# 前置：电脑已 push 新 APK
#     adb push <APK> /data/local/tmp/ClusterMirrorRS.apk
#
# 回滚：把备份拷回去再重启服务
#     cp /data/local/tmp/ClusterMirrorRS.apk.prev /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk
#     setprop ctl.restart clustermirror
# ============================================================

PKG=com.driver.clustermirror.rs
APK=/data/local/tmp/ClusterMirrorRS.apk
DIR=/system/priv-app/ClusterMirrorRS
SYSAPK=$DIR/ClusterMirrorRS.apk
TMP=/data/local/tmp
SVC=clustermirror

echo "============================================================"
echo " ClusterMirror 热更新（不改 init 定义、不重启车机）"
echo "============================================================"

# ---------- 0 前置检查 ----------
if [ ! -f "$APK" ]; then
  echo "!! 找不到 $APK，请先在电脑上 push"
  exit 1
fi
SZ=$(ls -l $APK | awk '{print $5}')
echo "新 APK: $APK  大小=$SZ"
if [ "$SZ" -lt 100000 ]; then echo "!! APK 太小，push 可能不完整"; exit 1; fi
echo "守护进程当前状态: [$(getprop init.svc.$SVC)]"
echo ""

# ---------- 1 remount ----------
RW=0
mount -o rw,remount /dev/root / 2>/dev/null && RW=1
[ $RW -eq 0 ] && mount -o rw,remount / 2>/dev/null && RW=1
[ $RW -eq 0 ] && mount -o rw,remount /system 2>/dev/null && RW=1
if [ $RW -eq 0 ]; then
  SLOT=$(getprop ro.boot.slot_suffix)
  for p in /dev/block/by-name/system$SLOT /dev/block/by-name/system; do
    [ -e "$p" ] && { blockdev --setrw "$(readlink -f $p)" 2>/dev/null; mount -o rw,remount / 2>/dev/null && RW=1; break; }
  done
fi
if touch /system/.cmw 2>/dev/null; then rm -f /system/.cmw; RW=1; fi
if [ $RW -ne 1 ]; then echo "!! /system 不可写，请先手动 remount"; exit 1; fi
echo "[1/4] /system 可写 OK"
echo ""

# ---------- 2 替换 priv-app APK ----------
mkdir -p $DIR
if [ -f "$SYSAPK" ]; then
  cp -f "$SYSAPK" $TMP/ClusterMirrorRS.apk.prev
  echo "   旧 priv-app APK 已备份 -> $TMP/ClusterMirrorRS.apk.prev"
fi
cp -f "$APK" "$SYSAPK" || { echo "!! 复制失败"; exit 1; }
chmod 644 "$SYSAPK"
chown root:root "$SYSAPK"
echo "[2/4] priv-app APK 已更新:"
ls -l "$SYSAPK"
echo ""

# ---------- 3 数据区安装（界面用） ----------
if pm install -r -d "$APK" >/dev/null 2>&1; then
  echo "[3/4] 数据区 App 安装成功"
else
  echo "[3/4] !! 数据区安装失败（界面可能仍是旧版，可稍后重试 pm install -r -d）"
fi
echo ""

# ---------- 4 重启守护进程 ----------
echo "[4/4] 重启守护进程，使其加载新 APK ..."
setprop ctl.restart $SVC 2>/dev/null
sleep 3
NEW=$(getprop init.svc.$SVC)
echo "   重启后状态=[$NEW]"
if [ "$NEW" != "running" ]; then
  echo "   ctl.restart 未生效，改用 stop/start ..."
  setprop ctl.stop $SVC 2>/dev/null
  sleep 2
  setprop ctl.start $SVC 2>/dev/null
  sleep 3
  NEW=$(getprop init.svc.$SVC)
  echo "   状态=[$NEW]"
fi
ps -A 2>/dev/null | grep -i CaptureServer | head -3
echo ""

echo "============================================================"
if [ "$(getprop init.svc.$SVC)" = "running" ]; then
  echo " 更新完成，守护进程已运行。"
else
  echo " !! 守护进程未能启动，把上面的输出发我。"
fi
echo "============================================================"
echo " 守护进程日志（含 JPEG 每帧字节数与静止帧跳过统计）："
echo "   cat /data/local/tmp/capdaemon.log"
echo ""
echo " 接下来在【adb 模式下】打开 App 点开始投屏，观察是否有画面；"
echo " 确认正常后再切【U 盘模式】复测一次。"
echo "============================================================"
