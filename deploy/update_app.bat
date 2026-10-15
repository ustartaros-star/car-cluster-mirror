@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 热更新 + 实车取证（单文件自包含）

rem ============================================================
rem  用途：把新编译的 APK 推到车机（priv-app + 数据区覆盖安装），
rem        重启守护进程（若存在），然后引导你在车机上实测，
rem        【测完之后】再统一把日志和首帧取回来。
rem
rem  本脚本单文件自包含，所有车机端操作都内联成单条 adb 命令，
rem  不再需要同目录下的 update_app.sh ---- 拷到任何目录都能跑。
rem
rem  v1.35 修正（上一轮的两个问题）：
rem    1) 取日志的时机原本在"你投屏之前"，所以只能拿到启动那两行。
rem       现在改成：先清日志 -^> 你测 -^> 测完再取。
rem    2) 原来只取守护进程日志文件，拿不到 App 侧日志。
rem       现在改成：logcat（实时，App 每行日志都写了 Log.i）+
rem                 守护进程日志 + App 落盘日志 + t2_result + 首帧 jpg。
rem
rem  用法：update_app.bat                    （默认用 v1.36-vprobe.apk）
rem        update_app.bat "D:\你的版本.apk"
rem ============================================================

set "DEPLOY=%~dp0"
set "PROJ=%~dp0.."
set "APKDIR=%PROJ%\ClusterMirror"
if not exist "%APKDIR%" set "APKDIR=%~dp0"
set "DEFAPK=%APKDIR%\ClusterMirror-v1.36-vprobe.apk"
set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "TAG=ClusterMirror/Log"
set "SYSAPK=/system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk"
set "SVC=clustermirror"
set "APP_LOG=/data/data/%PKG%/files/diagnostic-reports/clustermirror_diag_live.txt"
set "T2_LOG=/sdcard/Android/data/%PKG%/files/diagnostic-reports/t2_result.txt"
set "DAEMON_LOG=/data/local/tmp/clustermirror_cap.log"
set "OUT=%USERPROFILE%\Desktop\cm_update"
set "TMPF=%TEMP%\cm_upd"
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
echo   ClusterMirror 热更新 + 实车取证
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul
if not exist "%OUT%" mkdir "%OUT%" >nul 2>nul

set "APK="
if not "%~1"=="" set "APK=%~1"
if defined APK goto HAVE_APK
echo 可选 APK（按新到旧）：
dir /b /o-n "%APKDIR%\*.apk" 2>nul
echo.
echo 直接回车 = 使用默认： %DEFAPK%
set /p APK=请粘贴 APK 完整路径后回车：
if not defined APK set "APK=%DEFAPK%"
if not exist "%APK%" (
  echo   [注意] 默认 APK 不存在，自动改用 ClusterMirror 目录里最新的一个 ...
  for /f "delims=" %%A in ('dir /b /o-n "%APKDIR%\*.apk" 2^>nul') do (
    if not defined NEWEST set "NEWEST=%APKDIR%\%%A"
  )
  if defined NEWEST set "APK=!NEWEST!"
  if defined NEWEST echo   改用: !NEWEST!
)

:HAVE_APK
echo.
if not exist "%APK%" goto NO_APK
echo 使用 APK：%APK%
echo.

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

echo [1/7] 推送 APK ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
echo.

echo [2/7] 获取 root 并开放 /system 写权限 ...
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
echo   [OK] root 已就绪
echo.

echo [3/7] 查看守护进程当前状态（可能已被 T2 版移除，属正常）...
echo %PWD_TXT%| %ADB% shell "getprop init.svc.%SVC%" 2>nul > "%TMPF%\svc0.txt"
echo   当前 init.svc.%SVC%:
type "%TMPF%\svc0.txt"
echo   （空 = 没有守护进程服务定义，本版本投屏走 App 内引擎，不需要它）
echo.

echo [4/7] 备份并替换 priv-app APK ...
echo %PWD_TXT%| %ADB% shell "mkdir -p /system/priv-app/ClusterMirrorRS" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "cp -f %SYSAPK% /data/local/tmp/ClusterMirrorRS.apk.prev" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "cp -f /data/local/tmp/ClusterMirrorRS.apk %SYSAPK%" 2>&1
echo %PWD_TXT%| %ADB% shell "chmod 644 %SYSAPK%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "ls -l %SYSAPK%" 2>&1
echo   校验：priv-app 里的 APK 到底有没有被换掉（两端 md5 必须一致）...
echo %PWD_TXT%| %ADB% shell "md5sum /data/local/tmp/ClusterMirrorRS.apk %SYSAPK%" > "%TMPF%\md5.txt" 2>&1
type "%TMPF%\md5.txt"
set "H_SRC="
set "H_SYS="
for /f "usebackq tokens=1,2" %%A in ("%TMPF%\md5.txt") do (
  if /i "%%B"=="%SYSAPK%" (set "H_SYS=%%A") else (set "H_SRC=%%A")
)
echo.
if defined H_SYS (
  if /i "%H_SYS%"=="%H_SRC%" (
    echo   [OK] priv-app 里的 APK 已确认更新（md5 一致）
  ) else (
    echo   [X] priv-app 里的 APK 没有更新！热更新只落到了数据区。
    echo       待装 md5 = %H_SRC%
    echo       私app md5 = %H_SYS%
    echo       多半是 /system 没 remount 成 rw，cp 静默失败（旧文件还在，ls -l 照样有输出）。
    echo       修法：跑 deploy\check_dup_pkg.bat 确认，再按它给的命令手工修。
  )
) else (
  echo   [注意] 读不到 md5（这台车可能没有 md5sum），无法自动判定。
  echo          请跑 deploy\check_dup_pkg.bat 核对 priv-app 的真实版本。
)
echo.

echo [5/7] 安装到数据区（注意：pm install 天生只写 /data/app，不碰 priv-app）...
echo %PWD_TXT%| %ADB% shell "pm install -r -d /data/local/tmp/ClusterMirrorRS.apk" 2>&1
echo.
echo   核对【生效版本】应为 1.36-vprobe（注意：dumpsys 报的是当前生效那份，通常是 /data/app）:
echo   （priv-app 里那份的新旧由上面第 4 步的 md5 判断，不看这里）
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\pkg.txt"
findstr /i /c:"codePath" /c:"versionName" /c:"versionCode" /c:"CAPTURE_VIDEO_OUTPUT" /c:"CAPTURE_SECURE_VIDEO_OUTPUT" "%TMPF%\pkg.txt"
echo.

echo [6/7] 重启守护进程（若存在）并清理旧日志 ...
echo %PWD_TXT%| %ADB% shell "setprop ctl.restart %SVC%" >nul 2>&1
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "getprop init.svc.%SVC%" 2>nul > "%TMPF%\svc1.txt"
echo   重启后 init.svc.%SVC%:
type "%TMPF%\svc1.txt"
echo %PWD_TXT%| %ADB% shell "logcat -c" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "rm -f %DAEMON_LOG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "rm -f %APP_LOG%" >nul 2>&1
echo %PWD_TXT%| %ADB% shell "appops set %PKG% PROJECT_MEDIA allow" >nul 2>&1
echo   [OK] 日志已清空，可开始实测
echo.

echo [7/7] 启动 App，请你实测 ...
echo %PWD_TXT%| %ADB% shell "am force-stop %PKG%" >nul 2>&1
ping 127.0.0.1 -n 2 >nul
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.
echo ============================================================
echo   请在车机上操作：
echo     1) 引擎选「直连镜像（非截屏·低延迟·需priv-app）」
echo     2) 点【开始投屏】
echo     3) 等 15 秒，看仪表盘：有没有画面？有没有文字？
echo     4) 换「媒体投影」再来一次（这一步可跳过）
echo     5) 测完回到这个窗口按任意键，我才开始取日志
echo.
echo   注意：adb 模式下「投影通道」开不了，所以看不到画面是正常的；
echo         这一步只为拿日志。真正的观感对比要切回 U 盘模式做。
echo ============================================================
echo.
pause

echo.
echo 采集日志与首帧 ...
echo %PWD_TXT%| %ADB% shell "logcat -d -s %TAG%:V" 2>nul > "%OUT%\logcat.txt"
echo %PWD_TXT%| %ADB% shell "cat %DAEMON_LOG%" 2>nul > "%OUT%\daemon.log"
echo %PWD_TXT%| %ADB% shell "cat %APP_LOG%" 2>nul > "%OUT%\applive.txt"
echo %PWD_TXT%| %ADB% shell "cat %T2_LOG%" 2>nul > "%OUT%\t2_result.txt"
%ADB% pull /data/local/tmp/frame_first.jpg "%OUT%\frame_first.jpg" >nul 2>&1
if exist "%OUT%\frame_first.jpg" (
  echo   [OK] 首帧已保存: %OUT%\frame_first.jpg  双击可打开查看
) else (
  echo   [注意] 未取到首帧。若你测的是「直连镜像」，本版本不会落这个文件，属正常。
)
echo.
echo ---- 关键行（含 [ENG] [CHK] [FPS] [T2] [ERR]）----
findstr /i /c:"[ENG]" /c:"[CHK]" /c:"[FPS]" /c:"[T2]" /c:"[ERR]" /c:"[SOCK]" "%OUT%\logcat.txt"
if errorlevel 1 echo   （logcat 里没有关键行 ---- 说明 App 没打印日志，检查 App 是否真的启动了）
echo ------------------------------------------------
echo.
echo ---- 守护进程日志（最近 30 行）----
echo %PWD_TXT%| %ADB% shell "tail -n 30 %DAEMON_LOG%" 2>nul
echo ------------------------------------------------
echo.

echo ============================================================
echo   结果文件都在： %OUT%
echo ------------------------------------------------------------
echo     logcat.txt      App 实时日志（最关键，含帧检测/帧率）
echo     applive.txt     App 落盘日志
echo     daemon.log      守护进程日志（若有）
echo     t2_result.txt   画面检测结论（外部目录，文件管理器也能看）
echo     frame_first.jpg 守护进程落的首帧（若有）
echo ============================================================
echo.
echo   下一步：
echo     - 把 logcat.txt（或上面的关键行输出）整段发回来
echo     - 若要对比"跟手性"，请切回 U 盘模式，看 [FPS] 那行的
echo       "送帧=xx fps 上屏=xx fps"
echo.
pause
goto :EOF

:MANUAL
echo.
echo   [注意] adb root 没成功，请用手工模式（先在此终端输密码）
echo     1) please input verify password:  输入 %PWD_TXT%
echo     2) 提示符变成 $ 后输入： su
echo     3) 再输一次 %PWD_TXT% 直到变成 #
echo     4) 然后执行：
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
echo [错误] 找不到 adb，请安装 platform-tools 并加入 PATH，然后重开本窗口。
pause
exit /b 1

:NO_APK
echo [错误] 找不到 APK：%APK%
echo        请把 APK 放回 ClusterMirror 目录，或本参数传完整路径。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已连接设备。本步骤必须在 adb 模式下进行。
pause
exit /b 1

:PUSH_FAIL
echo [错误] 文件推送失败。
pause
exit /b 1
