@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 热更新 + 传输层验证（单文件版）

rem ============================================================
rem  用途：更新车机上的 APK（priv-app + 数据区）并重启守护进程，
rem        然后引导完成【传输层】验证。全程不需要重启车机。
rem
rem  本脚本【单文件自包含】：所有车机端操作都是内联的单条 adb 命令，
rem  不再需要同目录下的 update_app.sh —— 复制到哪都能跑。
rem
rem  重要前提：投影通道在 adb 模式下开不了，所以 adb 模式下点开始投屏
rem            不会有画面。验证因此分两层：
rem              传输层（格式/字节数/帧率）-> adb 模式即可
rem              显示层（画面是否正常）    -> 必须 U 盘模式
rem
rem  用法：update_app.bat                        （默认 v1.33-jpeg）
rem        update_app.bat "D:\别的版本.apk"
rem ============================================================

set "DEPLOY=%~dp0"
set "PROJ=%~dp0.."
set "APKDIR=%PROJ%\ClusterMirror"
if not exist "%APKDIR%" set "APKDIR=%~dp0"
set "DEFAPK=%APKDIR%\ClusterMirror-v1.34-jpeg.apk"
set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "SYSAPK=/system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk"
set "SVC=clustermirror"
set "TMPF=%TEMP%\cm_upd"

echo ============================================================
echo   ClusterMirror 热更新 + 传输层验证（JPEG 版）
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set "APK="
if not "%~1"=="" set "APK=%~1"
if defined APK goto HAVE_APK
echo 可选 APK（按文件名倒序）：
dir /b /o-n "%APKDIR%\*.apk" 2>nul
echo.
echo 直接回车 = 使用默认： %DEFAPK%
set /p APK=或粘贴其它 APK 完整路径后回车：
if not defined APK set "APK=%DEFAPK%"

:HAVE_APK
echo.
if not exist "%APK%" goto NO_APK

set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
set "ADB=adb"
if %N% GTR 1 (
  echo 检测到多台设备，请选一台：
  adb devices
  echo.
  set /p SERIAL=输入序列号后回车：
  set "ADB=adb -s %SERIAL%"
)

echo [1/6] 推送 APK ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
echo.

echo [2/6] 获取 root 并放开 /system 写权限 ...
%ADB% root > "%TMPF%\root.txt" 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
%ADB% remount >nul 2>&1
echo %PWD_TXT%| %ADB% shell "mount -o rw,remount /dev/root /" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "mount -o rw,remount /" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "mount -o rw,remount /system" >nul 2>&1
echo   [OK] root 就绪
echo.

echo [3/6] 查看守护进程当前状态 ...
echo %PWD_TXT%| %ADB% shell "getprop init.svc.%SVC%" 2>nul > "%TMPF%\svc0.txt"
echo   当前:
type "%TMPF%\svc0.txt"
echo.

echo [4/6] 备份并替换 priv-app APK ...
echo %PWD_TXT%| %ADB% shell "mkdir -p /system/priv-app/ClusterMirrorRS" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "cp -f %SYSAPK% /data/local/tmp/ClusterMirrorRS.apk.prev" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "cp -f /data/local/tmp/ClusterMirrorRS.apk %SYSAPK%" 2>&1
echo %PWD_TXT%| %ADB% shell "chmod 644 %SYSAPK%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "ls -l %SYSAPK%" 2>&1
echo.

echo [5/6] 安装到数据区（让界面也是新版）...
echo %PWD_TXT%| %ADB% shell "pm install -r -d /data/local/tmp/ClusterMirrorRS.apk" 2>&1
echo.

echo [6/6] 重启守护进程（让它加载新 APK）...
echo %PWD_TXT%| %ADB% shell "setprop ctl.restart %SVC%" >nul 2>&1
ping 127.0.0.1 -n 4 >nul
echo %PWD_TXT%| %ADB% shell "getprop init.svc.%SVC%" 2>nul > "%TMPF%\svc1.txt"
echo   重启后状态:
type "%TMPF%\svc1.txt"
echo %PWD_TXT%| %ADB% shell "ps -A | grep CaptureServer" 2>nul
echo.

echo ============================================================
echo   现在请在车机上：打开 App -^> 点【开始投屏】，等 15 秒
echo ------------------------------------------------------------
echo   注意：adb 模式下投影通道开不了，所以【不会有画面】，
echo         这是正常的，不是故障。这一步只是让 App 连上守护进程、
echo         产生一段帧流，好让守护进程把统计写进日志。
echo ============================================================
echo.
pause

echo.
echo 采集传输统计 ...
echo %PWD_TXT%| %ADB% shell "cat /data/local/tmp/clustermirror_cap.log" 2>nul > "%TMPF%\daemon.log"
echo ---- 守护进程日志 ----
type "%TMPF%\daemon.log"
echo ----------------------
echo.
echo 拉取首帧用于检查画质 ...
%ADB% pull /data/local/tmp/frame_first.jpg "%TMPF%\frame_first.jpg" 2>nul
if exist "%TMPF%\frame_first.jpg" (
  echo   已保存: %TMPF%\frame_first.jpg   双击可打开看画质
) else (
  echo   未取到首帧（App 可能还没连上守护进程，或守护进程仍是旧版）
)
echo.

echo ============================================================
echo   传输层判断标准
echo ============================================================
echo   [OK] 日志里有这两行:
echo          [CaptureServer] 开始推流：JPEG quality=80 scale=1.0
echo          [CaptureServer] 实测帧率=x.x fps (seq=.., jpeg=..B/frame, 跳过静止帧=..)
echo        其中 jpeg=..B/frame 就是每帧实际字节数（旧版裸 RGBA 固定 5,529,600B）
echo.
echo   [X] 日志出现 "回退 RGBA 裸帧"，或没有 "开始推流：JPEG"
echo       说明守护进程没更新成功，把上面的日志发我。
echo.
echo ============================================================
echo   接下来做【显示层】验证（这次真正的重点）
echo ============================================================
echo     1) 拔掉数据线，车机切【U 盘模式】
echo     2) 打开 App，点【开始投屏】
echo     3) 预期：画面正常，且拖动/滑动比旧版跟手
echo     4) 切回 adb 模式后确认守护进程没被杀:
echo          adb shell getprop init.svc.clustermirror   应为 running
echo     5) 想看 U 盘模式那段的统计，重跑一次本脚本即可
echo ============================================================
echo.
pause
goto :EOF

:MANUAL
echo.
echo   [注意] adb root 不可用，回退手动模式。进入终端后依次：
echo     1) please input verify password:  输入 %PWD_TXT%
echo     2) 提示符变 $ 后输入： su
echo     3) 再输入一次 %PWD_TXT% 直到变成 #
echo     4) 然后逐条执行：
echo          mkdir -p /system/priv-app/ClusterMirrorRS
echo          cp -f /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk /data/local/tmp/ClusterMirrorRS.apk.prev
echo          cp -f /data/local/tmp/ClusterMirrorRS.apk /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk
echo          chmod 644 /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk
echo          pm install -r -d /data/local/tmp/ClusterMirrorRS.apk
echo          setprop ctl.restart clustermirror
echo.
pause
%ADB% shell
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_APK
echo [错误] 找不到 APK：%APK%
echo        请把 APK 与本源脚本放同一目录，或用参数指定完整路径。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到车机设备。请确认处于【adb 模式】、数据线已连接。
pause
exit /b 1

:PUSH_FAIL
echo [错误] 文件推送失败。
pause
exit /b 1
