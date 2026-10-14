@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

REM ============================================================
REM  ClusterMirror RS  priv-app 部署脚本
REM  把 com.driver.clustermirror.rs 装到 /system/priv-app/ 以获取
REM  CAPTURE_VIDEO_OUTPUT 权限，启用"直连镜像"引擎（非截屏、低延迟）。
REM
REM  使用前提：车机处于 adb 模式（U 盘模式无 adb 不可用）。
REM  用法：把本 .bat 与 ClusterMirror.apk 放同一目录，双击运行。
REM ============================================================

REM ---- 可配置项 ----
set "APK=ClusterMirror.apk"
set "ROOT_PWD=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "TARGET_DIR=/system/priv-app/ClusterMirrorRS"

echo [1/6] 检查 adb 连接...
adb devices
adb shell echo ok >nul 2>&1
if errorlevel 1 (
    echo [!] 未检测到 adb 设备，请确认：
    echo     - 车机已切到 adb 模式
    echo     - USB 已连接、驱动正常
    echo     - adb devices 能看到设备
    pause
    exit /b 1
)

echo [2/6] 推送 APK 到车机临时目录...
adb push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 (
    echo [!] 推送失败
    pause
    exit /b 1
)

echo [3/6] 以 root remount /system 为可写...
adb shell "echo %ROOT_PWD% | su -c 'mount -o rw,remount /system'"
REM 上面的 su 交互因车机 su 为 TTY 型，可能失败；下面给出备用 remount 方式
adb shell "su 0 mount -o rw,remount /system" >nul 2>&1

echo [4/6] 创建 priv-app 目录并拷入 APK...
adb shell "echo %ROOT_PWD% | su -c 'mkdir -p %TARGET_DIR% && cp /data/local/tmp/ClusterMirrorRS.apk %TARGET_DIR%/ClusterMirrorRS.apk && chmod 644 %TARGET_DIR%/ClusterMirrorRS.apk'"

echo [5/6] 写权限白名单 privapp-permissions-clustermirror-rs.xml...
adb shell "echo %ROOT_PWD% | su -c 'cat > /system/etc/permissions/privapp-permissions-clustermirror-rs.xml << EOF
^<?xml version=\"1.0\" encoding=\"utf-8\"?^>
^<permissions^>
    ^<privapp-permissions package=\"%PKG%\"^>
        ^<permission name=\"android.permission.CAPTURE_VIDEO_OUTPUT\"/^>
    ^</privapp-permissions^>
^</permissions^>
EOF'"

echo [6/6] 重启车机使 priv-app 生效...
echo.
echo 请手动重启车机（或执行下面的命令自动重启）：
echo     adb reboot
echo.
echo 重启后：
echo   1. 切回 U 盘模式
echo   2. 打开"仪表盘投屏RS"
echo   3. 引擎选"直连镜像"（或"自动"）
echo   4. 点开始投屏，看诊断区是否显示"直连镜像权限：已授予(priv-app)"
echo.
echo 若诊断区显示"未授予"，说明权限白名单或签名未生效，把日志发我。
pause
