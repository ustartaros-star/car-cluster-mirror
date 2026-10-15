@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 热更新（JPEG 版，不重启车机）

rem ============================================================
rem  用途：把新 APK 更新到车机（priv-app + 数据区），并重启守护进程。
rem        不需要重启车机。
rem
rem  流程：检查设备 -> 推送 -> adb root -> 执行 update_app.sh
rem        -> 打印守护进程日志（含 JPEG 每帧字节数）-> 提示验证步骤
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
echo   ClusterMirror 热更新（JPEG 版）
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

echo [1/4] 推送文件 ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
%ADB% push "%SH%" /data/local/tmp/update_app.sh
if errorlevel 1 goto PUSH_FAIL
echo.

echo [2/4] 获取 root ...
%ADB% root > "%TMPF%\root.txt" 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root
echo.

echo [3/4] 执行热更新 ...
%ADB% remount >nul 2>&1
ping 127.0.0.1 -n 2 >nul
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/update_app.sh"
echo.

echo [4/4] 守护进程日志（JPEG 统计）...
echo %PWD_TXT%| %ADB% shell "cat /data/local/tmp/capdaemon.log" 2>nul > "%TMPF%\daemon.log"
type "%TMPF%\daemon.log"
echo.

echo ============================================================
echo   接下来这样验证（三步）
echo ============================================================
echo   A) 现在车机还在 adb 模式，先在【adb 模式下】打开 App 点「开始投屏」
echo      预期：仪表盘出画面，且比旧版更跟手
echo.
echo   B) 拔掉数据线，车机切【U 盘模式】，再点一次「开始投屏」
echo      预期：仍然出画面（守护进程是常驻的，切模式不影响）
echo      ---- 这一步是这次验证的重点 ----
echo.
echo   C) 把车机切回 adb 模式，再双击一次本脚本
echo      看日志里的这两行（关键指标）：
echo        [CaptureServer] 开始推流：JPEG quality=80 scale=1.0
echo        [CaptureServer] 实测帧率=x.x fps (seq=.., jpeg=..B/frame, 跳过静止帧=..)
echo      jpeg=..B/frame 就是每帧实际字节数（旧版裸 RGBA 是 5.53MB/帧）
echo.
echo   日志已存到： %TMPF%\daemon.log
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
