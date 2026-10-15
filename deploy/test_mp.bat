@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 引擎对比测试（直连镜像 vs 媒体投影）

rem ============================================================
rem  目的：一轮跑完两个引擎，各取一份实时日志，得出确定性结论。
rem
rem  为什么用 logcat 而不是 App 里的日志文件：
rem    App 的日志文件是"周期性刷盘"的（旧版 30 秒一次），
rem    点完开始投屏马上去取，文件往往是空的 ---- 这就是上一轮
rem    "执行完成后没有看到哪里有生成新的日志"的原因。
rem    App 每一行日志同时写了 Log.i("ClusterMirror/Log", ...)，
rem    所以用 adb logcat 能立刻拿到，不依赖刷盘周期。
rem    （v1.35 起 App 侧也改成 5 秒刷盘 + 关键行立即刷盘，双保险）
rem
rem  本脚本单文件自包含，不依赖任何 .sh
rem ============================================================

set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "TAG=ClusterMirror/Log"
set "APP_LOG=/data/data/%PKG%/files/diagnostic-reports/clustermirror_diag_live.txt"
set "T2_LOG=/sdcard/Android/data/%PKG%/files/diagnostic-reports/t2_result.txt"
set "DAEMON_LOG=/data/local/tmp/clustermirror_cap.log"
set "OUT=%USERPROFILE%\Desktop\cm_mp_test"
set "TMPF=%TEMP%\cm_mp"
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
echo   引擎对比测试：直连镜像 vs 媒体投影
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

echo [1/6] 获取 root ...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] root 已就绪
echo.

echo [2/6] 允许媒体投影 appop ...
echo %PWD_TXT%| %ADB% shell "appops set %PKG% PROJECT_MEDIA allow" 2>&1
echo %PWD_TXT%| %ADB% shell "appops get %PKG% PROJECT_MEDIA" 2>&1
echo.

echo [3/6] 确认权限状态（priv-app 是否给了签名级权限）...
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\pkg.txt"
findstr /i /c:"CAPTURE_VIDEO_OUTPUT" /c:"CAPTURE_SECURE_VIDEO_OUTPUT" /c:"versionName" /c:"codePath" "%TMPF%\pkg.txt"
echo.
echo %PWD_TXT%| %ADB% shell "pm path %PKG%" 2>&1
echo.

rem ------------------------------------------------------------------
rem  第 1 轮：直连镜像
rem ------------------------------------------------------------------
echo ============================================================
echo   第 1 轮：直连镜像（非截屏·低延迟·需 priv-app）
echo ============================================================
echo %PWD_TXT%| %ADB% shell "am force-stop %PKG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "logcat -c" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "rm -f %DAEMON_LOG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.
echo   请在车机上操作：
echo     a) 引擎选「直连镜像（非截屏·低延迟·需priv-app）」
echo     b) 点【开始投屏】
echo     c) 等 15 秒（要看仪表盘上有没有画面）
echo     d) 看一眼仪表盘：有没有画面？有没有文字？
echo.
pause
echo.
echo   取回第 1 轮日志 ...
echo %PWD_TXT%| %ADB% shell "logcat -d -s %TAG%:V" 2>nul > "%OUT%\logcat_1_direct.txt"
echo %PWD_TXT%| %ADB% shell "cat %DAEMON_LOG%" 2>nul > "%OUT%\daemon_1_direct.log"
echo %PWD_TXT%| %ADB% shell "cat %APP_LOG%" 2>nul > "%OUT%\applive_1_direct.txt"
echo %PWD_TXT%| %ADB% shell "cat %T2_LOG%" 2>nul > "%OUT%\t2result_1_direct.txt"
echo   [OK] %OUT%\logcat_1_direct.txt
if defined PY "%PY%" "%LOGCONV%" "%OUT%\logcat_1_direct.txt" >nul 2>&1
echo.
echo ---- 第 1 轮关键行 ----
findstr /i /c:"[ENG]" /c:"[CHK]" /c:"[FPS]" /c:"[T2]" /c:"[ERR]" /c:"[VDP]" "%OUT%\logcat_1_direct.txt"
echo ------------------------
echo.

rem ------------------------------------------------------------------
rem  第 2 轮：媒体投影
rem ------------------------------------------------------------------
echo ============================================================
echo   第 2 轮：媒体投影（MediaProjection 截屏·普通安装可用）
echo ============================================================
echo %PWD_TXT%| %ADB% shell "am force-stop %PKG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "logcat -c" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.
echo   请在车机上操作：
echo     a) 引擎选「媒体投影（截屏·普通安装可用）」
echo     b) 点【开始投屏】
echo     c) 系统弹授权框时点【立即开始】
echo     d) 等 15 秒（要看仪表盘上有没有画面）
echo.
pause
echo.
echo   取回第 2 轮日志 ...
echo %PWD_TXT%| %ADB% shell "logcat -d -s %TAG%:V" 2>nul > "%OUT%\logcat_2_projection.txt"
echo %PWD_TXT%| %ADB% shell "cat %APP_LOG%" 2>nul > "%OUT%\applive_2_projection.txt"
echo %PWD_TXT%| %ADB% shell "cat %T2_LOG%" 2>nul > "%OUT%\t2result_2_projection.txt"
echo   [OK] %OUT%\logcat_2_projection.txt
if defined PY "%PY%" "%LOGCONV%" "%OUT%\logcat_2_projection.txt" >nul 2>&1
echo.
echo ---- 第 2 轮关键行 ----
findstr /i /c:"[ENG]" /c:"[CHK]" /c:"[FPS]" /c:"[T2]" /c:"[ERR]" /c:"[VDP]" "%OUT%\logcat_2_projection.txt"
echo ------------------------
echo.

rem ------------------------------------------------------------------
rem  第 3 轮：虚拟显示取证（App 里点一个按钮，5 种 flag 各存一帧 PNG）
rem  这是解决"为什么是黑的"的关键一步：把收到的帧原样存成图片，
rem  再用像素统计区分【缓冲区从未合成】与【合成后被抹黑】。
rem ------------------------------------------------------------------
echo ============================================================
echo   第 3 轮：虚拟显示取证（App 内一键）
echo ============================================================
echo %PWD_TXT%| %ADB% shell "am force-stop %PKG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "logcat -c" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.
echo   请在车机上操作：
echo     a) 找到蓝色按钮【虚拟显示取证（5 种 flag 各存一帧 PNG）】
echo     b) 点它，然后不要动，等约 30 秒（要跑 5 个变体）
echo     c) 车机屏幕上会直接显示取证结果
echo.
pause
echo.
echo   取回第 3 轮日志与 PNG ...
echo %PWD_TXT%| %ADB% shell "logcat -d -s %TAG%:V" 2>nul > "%OUT%\logcat_3_vprobe.txt"
if exist "%TMPF%\vprobe" rd /s /q "%TMPF%\vprobe" >nul 2>&1
%ADB% pull /sdcard/Android/data/%PKG%/files/diagnostic-reports "%TMPF%\vprobe" >nul 2>&1
if exist "%TMPF%\vprobe" (
  if not exist "%OUT%\vprobe" mkdir "%OUT%\vprobe" >nul 2>&1
  xcopy /y /q /e /i "%TMPF%\vprobe" "%OUT%\vprobe" >nul 2>&1
  echo   [OK] 已拉回 PNG 与报告 -^> %OUT%\vprobe
) else (
  echo   [注意] 没拉到 PNG/报告 ---- 检查是否点了取证按钮、是否等够了 30 秒
)
echo.
echo ---- 第 3 轮关键行 ----
findstr /i /c:"[VDP]" /c:"[CHK]" /c:"[T2]" /c:"[ERR]" "%OUT%\logcat_3_vprobe.txt"
echo ------------------------
echo.
if exist "%OUT%\vprobe\vprobe_report.txt" (
  echo ---- 取证报告 ----
  type "%OUT%\vprobe\vprobe_report.txt"
  echo ------------------
)
echo.

rem ------------------------------------------------------------------
rem  结论
rem ------------------------------------------------------------------
echo ============================================================
echo   怎么读结果（v1.36）
echo ============================================================
echo   A) [CHK] ... 判定=画面源=有内容
echo      =^> 该引擎画面源正常，画面能上仪表盘。
echo.
echo   B) [CHK] ... 判定=画面源=纯黑·整块缓冲全0（从未合成，零填充）
echo      =^> 虚拟显示根本没往里合成。看第 3 轮哪个 flag 组合变了。
echo.
echo   C) [CHK] ... 判定=画面源=纯黑·alpha不透明（合成过但内容被抹黑）
echo      =^> 是 secure 策略在抹内容。需要 CAPTURE_SECURE_VIDEO_OUTPUT（平台签名）。
echo.
echo   D) [T2] ... 启动后 8 秒内一次帧回调都没有
echo      =^> 该 flag 组合无输出，不可用。
echo.
echo   E) [VDP] 变体里出现 SecurityException
echo      =^> 该 flag 组合被权限拒绝（SECURE 那两个大概率是这种）。
echo.
echo   报告与 PNG 都在：%OUT%
echo   vprobe_report.txt 是文字总结；vprobe_*.png / virt_*.png 可以直接双击看。
echo ============================================================
echo.
pause
