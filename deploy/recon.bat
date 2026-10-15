@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 环境侦察（adb 模式，单文件版）

rem ============================================================
rem  用途：在 adb 模式下一次性采集所有"决定后续方案"的环境信息。
rem        全部是只读命令，不改车机任何东西。
rem
rem  本脚本【单文件自包含】，不依赖任何 .sh
rem
rem  采集结果存到桌面 cm_recon\ 目录，可直接打包发我。
rem  用法：车机处于 adb 模式、数据线连好后，双击本文件。
rem ============================================================

set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "OUT=%USERPROFILE%\Desktop\cm_recon"
set "TMPF=%TEMP%\cm_recon_tmp"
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
echo   ClusterMirror 环境侦察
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
  set /p SERIAL=输入序列号后回车：
  set "ADB=adb -s %SERIAL%"
)

echo [1/2] 获取 root ...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%OUT%\01_uid.txt"
type "%OUT%\01_uid.txt"
findstr /c:"uid=0" "%OUT%\01_uid.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root
echo.

echo [2/2] 采集环境信息 ...
echo %PWD_TXT%| %ADB% shell "getprop ro.control_privapp_permissions" 2>nul > "%TMPF%\a.txt"
echo %PWD_TXT%| %ADB% shell "ls -l /system/bin/screenrecord" 2>nul > "%TMPF%\b.txt"
echo %PWD_TXT%| %ADB% shell "ps -A | grep adbd" 2>nul > "%TMPF%\c.txt"
echo %PWD_TXT%| %ADB% shell "getprop | grep -i adb" 2>nul > "%TMPF%\d.txt"
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>nul > "%TMPF%\e.txt"
echo %PWD_TXT%| %ADB% shell "dumpsys display | grep -iE 'FLAG_SECURE|secure' " 2>nul > "%TMPF%\f.txt"
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG% | grep -i CAPTURE" 2>nul > "%TMPF%\g.txt"
echo %PWD_TXT%| %ADB% shell "getprop ro.build.version.release; getprop ro.build.fingerprint; getprop ro.product.model" 2>nul > "%TMPF%\h.txt"
echo %PWD_TXT%| %ADB% shell "cat /data/local/tmp/capdaemon.log" 2>nul > "%TMPF%\i.txt"

copy /y "%TMPF%\a.txt" "%OUT%\02_白名单是否强制.txt" >nul
copy /y "%TMPF%\b.txt" "%OUT%\03_screenrecord是否存在.txt" >nul
copy /y "%TMPF%\c.txt" "%OUT%\04_adbd进程.txt" >nul
copy /y "%TMPF%\d.txt" "%OUT%\05_adb相关prop.txt" >nul
copy /y "%TMPF%\e.txt" "%OUT%\06_守护进程状态.txt" >nul
copy /y "%TMPF%\f.txt" "%OUT%\07_显示secure标记.txt" >nul
copy /y "%TMPF%\g.txt" "%OUT%\08_本应用权限授予.txt" >nul
copy /y "%TMPF%\h.txt" "%OUT%\09_系统版本.txt" >nul
copy /y "%TMPF%\i.txt" "%OUT%\10_守护进程日志.txt" >nul
echo   完成
echo.

echo ============================================================
echo   侦察结果速览
echo ============================================================
echo.
echo -- 01 当前身份（应为 uid=0(root)）--
type "%OUT%\01_uid.txt"
echo.
echo -- 02 白名单是否强制（enforce = 必须用白名单 XML）--
type "%OUT%\02_白名单是否强制.txt"
echo.
echo -- 03 有没有 screenrecord（判定实验的前提）--
type "%OUT%\03_screenrecord是否存在.txt"
echo.
echo -- 04 adbd 进程 --
type "%OUT%\04_adbd进程.txt"
echo.
echo -- 06 守护进程状态（应为 running）--
type "%OUT%\06_守护进程状态.txt"
echo.
echo -- 08 本应用捕获权限授予情况 --
type "%OUT%\08_本应用权限授予.txt"
echo.
echo ============================================================
echo   全部结果已存到： %OUT%
echo   请把这个目录打包发我。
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
echo     4) 然后手动执行这些命令（结果自己记下来发我）：
echo          getprop ro.control_privapp_permissions
echo          ls -l /system/bin/screenrecord
echo          ps -A ^| grep adbd
echo          getprop init.svc.clustermirror
echo          dumpsys package %PKG% ^| grep -i CAPTURE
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

:NO_DEV
echo [错误] 没有检测到车机设备。请确认处于【adb 模式】、数据线已连接。
pause
exit /b 1
