@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 热更新 + 传输层验证（JPEG 版）

rem ============================================================
rem  用途：把新 APK 更新到车机（priv-app + 数据区）并重启守护进程，
rem        然后引导你完成【传输层】验证。全程不需要重启车机。
rem
rem  重要前提：投影通道在 adb 模式下开不了，所以 adb 模式下点开始投屏
rem            不会有画面。因此验证分两层：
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
set "DEFAPK=%APKDIR%\ClusterMirror-v1.33-jpeg.apk"
set "SH=%DEPLOY%update_app.sh"
set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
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
if not exist "%SH%" goto NO_SH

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

echo [1/5] 推送文件 ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
%ADB% push "%SH%" /data/local/tmp/update_app.sh
if errorlevel 1 goto PUSH_FAIL
echo.

echo [2/5] 获取 root ...
%ADB% root > "%TMPF%\root.txt" 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root
echo.

echo [3/5] 执行热更新（替换 priv-app APK + 数据区安装 + 重启守护进程）...
%ADB% remount >nul 2>&1
ping 127.0.0.1 -n 2 >nul
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/update_app.sh"
echo.

echo [4/5] 等待你操作：让 App 连上守护进程拉一段帧
echo ============================================================
echo   请在车机上做这两件事：
echo     1) 打开「仪表盘投屏RS」
echo     2) 点【开始投屏】，然后等 15 秒左右
echo.
echo   注意：adb 模式下投影通道开不了，所以【不会有画面】，
echo         这是正常的，不是故障。这一步只是让 App 连上守护进程、
echo         产生一段帧流，好让守护进程把统计写进日志。
echo ============================================================
echo.
pause

echo.
echo [5/5] 采集传输统计 ...
echo %PWD_TXT%| %ADB% shell "cat /data/local/tmp/capdaemon.log" 2>nul > "%TMPF%\daemon.log"
echo ---- 守护进程日志 ----
type "%TMPF%\daemon.log"
echo ----------------------
echo.
echo 拉取首帧用于检查画质 ...
%ADB% pull /data/local/tmp/frame_first.jpg "%TMPF%\frame_first.jpg" 2>nul
if exist "%TMPF%\frame_first.jpg" (
  echo   已保存： %TMPF%\frame_first.jpg   双击可打开看画质
) else (
  echo   未取到首帧（可能 App 还没连上守护进程，或守护进程是旧版）
)
echo.

echo ============================================================
echo   传输层验证结果见上。判断标准：
echo ============================================================
echo   [OK] 成功：日志里有这两行
echo          [CaptureServer] 开始推流：JPEG quality=80 scale=1.0
echo          [CaptureServer] 实测帧率=x.x fps (seq=.., jpeg=..B/frame, 跳过静止帧=..)
echo        其中 jpeg=..B/frame 就是每帧实际字节数。
echo        （旧版裸 RGBA 固定 5,529,600 字节/帧）
echo.
echo   [X] 失败：日志里出现 "回退 RGBA 裸帧"，或压根没有 "开始推流：JPEG"
echo        说明守护进程没更新成功，把上面的日志发我。
echo.
echo ============================================================
echo   接下来做【显示层】验证（这次真正的重点）
echo ============================================================
echo     1) 拔掉数据线，车机切【U 盘模式】
echo     2) 打开 App，点【开始投屏】
echo     3) 预期：画面正常，且拖动/滑动比旧版跟手
echo     4) 顺便确认：切回 adb 模式后
echo          adb shell getprop init.svc.clustermirror   仍是 running
echo        （即守护进程没被切模式杀掉，这关系到后续方案选型）
echo     5) 想看 U 盘模式那段的统计，切回 adb 后重跑一次本脚本即可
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
echo     4) 执行： sh /data/local/tmp/update_app.sh
echo.
pause
%ADB% shell
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。
pause
exit /b 1

:NO_APK
echo [错误] 找不到 APK：%APK%
pause
exit /b 1

:NO_SH
echo [错误] 找不到 update_app.sh（应与本脚本同目录）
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
