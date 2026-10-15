@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 一键取证（任何时候都能跑）

rem ============================================================
rem  用途：不做任何修改、只把车机上所有能证明"到底发生了什么"的东西
rem        一次性取回到桌面 cm_collect\ 目录。
rem
rem  什么时候跑：
rem    - U 盘模式下测完投屏、切回 adb 模式之后（推荐，最有价值）
rem    - 任何时候觉得"不对"，想留一份现场
rem
rem  为什么不删日志：本脚本只读取，不清理，不重启，不改任何设置。
rem
rem  单文件自包含，不需要任何 .sh
rem ============================================================

set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "TAG=ClusterMirror/Log"
set "APP_LOG=/data/data/%PKG%/files/diagnostic-reports/clustermirror_diag_live.txt"
set "APP_DIR=/data/data/%PKG%/files/diagnostic-reports"
set "EXT_DIR=/sdcard/Android/data/%PKG%/files/diagnostic-reports"
set "DAEMON_LOG=/data/local/tmp/clustermirror_cap.log"
set "OUT=%USERPROFILE%\Desktop\cm_collect"
set "TMPF=%TEMP%\cm_collect"
rem ---- Python 探测（仅用于把 UTF-8 日志转成 GBK，让控制台中文不乱码）----
set "PY="
where python >nul 2>nul && set "PY=python"
if not defined PY where py >nul 2>nul && set "PY=py"
if not defined PY if exist "%USERPROFILE%\AppData\Local\Programs\Python\Python313\python.exe" set "PY=%USERPROFILE%\AppData\Local\Programs\Python\Python313\python.exe"
if not defined PY if exist "%USERPROFILE%\AppData\Local\Programs\Python\Python312\python.exe" set "PY=%USERPROFILE%\AppData\Local\Programs\Python\Python312\python.exe"
if not defined PY if exist "%USERPROFILE%\.workbuddy\binaries\python\versions\3.13.12\python.exe" set "PY=%USERPROFILE%\.workbuddy\binaries\python\versions\3.13.12\python.exe"
set "LOGCONV=%~dp0logconv.py"
rem ------------------------------------------------------------------

echo ============================================================
echo   ClusterMirror 一键取证
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%OUT%" mkdir "%OUT%" >nul 2>nul
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
set "ADB=adb"
if %N% GTR 1 (
  echo 检测到多台设备，请选一台：
  adb devices
  echo.
  set /p SERIAL=请输入序列号后回车：
  set "ADB=adb -s !SERIAL!"
)

echo [1/5] 获取 root（只读取证也需要，否则进不去 /data/data）...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 echo   [注意] 没有拿到 uid=0，/data/data 下的日志可能取不到（其它仍会取）
echo.

echo [2/5] App 实时日志（logcat）...
echo %PWD_TXT%| %ADB% shell "logcat -d -s %TAG%:V" 2>nul > "%OUT%\logcat.txt"
for %%F in ("%OUT%\logcat.txt") do echo   logcat.txt = %%~zF 字节
if defined PY "%PY%" "%LOGCONV%" "%OUT%\logcat.txt" >nul 2>&1
for %%F in ("%OUT%\logcat.txt") do echo   logcat.txt = %%~zF 字节
echo.

echo [3/5] App 落盘日志 + 结论文件 ...
echo %PWD_TXT%| %ADB% shell "cat %APP_LOG%" 2>nul > "%OUT%\applive.txt"
echo %PWD_TXT%| %ADB% shell "ls -l %APP_DIR%" 2>nul > "%OUT%\app_log_dir_listing.txt"
echo %PWD_TXT%| %ADB% shell "cat %EXT_DIR%/t2_result.txt" 2>nul > "%OUT%\t2_result.txt"
echo %PWD_TXT%| %ADB% shell "ls -l %EXT_DIR%" 2>nul > "%OUT%\ext_log_dir_listing.txt"
%ADB% pull %EXT_DIR% "%TMPF%\extdir" >nul 2>&1
if exist "%TMPF%\extdir" (
  if not exist "%OUT%\vprobe" mkdir "%OUT%\vprobe" >nul 2>&1
  xcopy /y /q /e /i "%TMPF%\extdir" "%OUT%\vprobe" >nul 2>&1
)
echo %PWD_TXT%| %ADB% shell "cat %EXT_DIR%/vprobe_report.txt" 2>nul > "%OUT%\vprobe_report.txt"
echo   [OK] applive.txt / t2_result.txt / 目录清单
echo.

echo [4/5] 守护进程日志 + 首帧 ...
echo %PWD_TXT%| %ADB% shell "cat %DAEMON_LOG%" 2>nul > "%OUT%\daemon.log"
for %%F in ("%OUT%\daemon.log") do echo   daemon.log = %%~zF 字节
%ADB% pull /data/local/tmp/frame_first.jpg "%OUT%\frame_first.jpg" >nul 2>&1
if exist "%OUT%\frame_first.jpg" (echo   [OK] frame_first.jpg) else (echo   [-] 没有 frame_first.jpg)
echo.

echo [5/5] 环境快照 ...
echo %PWD_TXT%| %ADB% shell "getprop" 2>nul > "%OUT%\getprop.txt"
echo %PWD_TXT%| %ADB% shell "dumpsys display" 2>nul > "%OUT%\dumpsys_display.txt"
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%OUT%\dumpsys_package.txt"
echo %PWD_TXT%| %ADB% shell "appops get %PKG%" 2>nul > "%OUT%\appops.txt"
echo %PWD_TXT%| %ADB% shell "dumpsys window displays" 2>nul > "%OUT%\window_secure.txt"
echo %PWD_TXT%| %ADB% shell "ps -A" 2>nul > "%OUT%\ps_all.txt"
echo   [OK] getprop / dumpsys / appops / ps
echo.

echo ============================================================
echo   取证完成，全部在： %OUT%
echo ------------------------------------------------------------
echo   logcat.txt              App 实时日志（最关键）
echo   applive.txt             App 落盘日志
echo   vprobe_report.txt        虚拟显示取证报告（5 变体判定）
echo   vprobe\*.png            虚拟显示原始帧（强制不透明）
echo   t2_result.txt           画面检测结论
echo   daemon.log              守护进程日志
echo   frame_first.jpg         守护进程首帧
echo   dumpsys_package.txt     权限/版本核对
echo   getprop.txt             系统属性（含 init.svc.*）
echo ============================================================
echo.
echo ---- App 日志里的关键行 ----
findstr /i /c:"[ENG]" /c:"[CHK]" /c:"[FPS]" /c:"[T2]" /c:"[ERR]" /c:"[VDP]" /c:"[SOCK]" "%OUT%\logcat.txt"
echo ---------------------------
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已连接设备。本脚本需要在 adb 模式下运行，
echo        请先把车机从 U 盘模式切回 adb 模式。
pause
exit /b 1
