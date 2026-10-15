@echo off
chcp 936 >nul
setlocal
title ClusterMirror - su 可用性诊断（只读）

rem ============================================================
rem  目的：查清【为什么 App 执行 /system/xbin/su 被拒】。
rem        现象（车机日志原文）：
rem          [ERR] root 帧流错误: 帧流读取异常:
rem                Cannot run program "/system/xbin/su": error=13, Permission denied
rem          [ERR] root 截屏返回 null（可能 su 需密码或路径不对）
rem
rem  本脚本只读，不改任何东西。
rem  它会回答三件事：
rem    1) App 进程当前是什么 SELinux 域（untrusted_app 还是 priv_app）
rem    2) /system/xbin/su 的权限位和 SELinux 标签
rem    3) 内核有没有记下 avc denied（SELinux 拒绝记录）
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "PWD_TXT=adb36987"
set "OUT=%USERPROFILE%\Desktop\cm_su"
set "TMPF=%TEMP%\cm_su"
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul
if not exist "%OUT%" mkdir "%OUT%" >nul 2>nul

set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "C:\Android\Sdk\platform-tools\adb.exe" set "ADB=C:\Android\Sdk\platform-tools\adb.exe"
if not defined ADB goto NO_ADB

%ADB% get-state >nul 2>nul
if errorlevel 1 goto NO_DEV

echo ============================================================
echo   ClusterMirror su 可用性诊断（只读）
echo ============================================================
echo.

%ADB% devices
echo.

echo   取 root（读 /system 里的标签需要）...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" > "%TMPF%\id.txt" 2>nul
type "%TMPF%\id.txt"
echo.

echo ------------------------------------------------------------
echo   [1] App 进程的 SELinux 域  ^<== 最关键的一行
echo ------------------------------------------------------------
echo   看 scontext 里的 u:r:XXXX:s0 ---- XXXX 就是域：
echo     untrusted_app = 普通数据区应用
echo     priv_app      = 装在 /system/priv-app 的应用（含其数据区更新）
echo   如果这里是 untrusted_app，而 avc 里记了 denied，就说明
echo   【普通安装的应用无权执行 su】，最小安装方案不成立。
echo.
echo %PWD_TXT%| %ADB% shell "ps -A -Z | grep %PKG%" 2>&1
echo.

echo ------------------------------------------------------------
echo   [2] su 二进制的权限位与 SELinux 标签
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "ls -lZ /system/xbin/su /system/bin/su /sbin/su /su/bin/su 2>/dev/null" 2>&1
echo.

echo ------------------------------------------------------------
echo   [3] SELinux 是否在拦截（avc denied）
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "getenforce" 2>&1
echo.
echo   ---- logcat 里的 avc（最近 30 条）----
echo %PWD_TXT%| %ADB% shell "logcat -d 2>/dev/null | grep -i avc | tail -30" 2>&1 > "%TMPF%\avc1.txt"
type "%TMPF%\avc1.txt"
echo.
echo   ---- dmesg 里的 avc（最近 30 条）----
echo %PWD_TXT%| %ADB% shell "dmesg 2>/dev/null | grep -i avc | tail -30" 2>&1 > "%TMPF%\avc2.txt"
type "%TMPF%\avc2.txt"
echo.

echo ------------------------------------------------------------
echo   [4] 环境与安装状态
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "getprop ro.build.type; getprop ro.debuggable; getprop ro.build.fingerprint" 2>&1
echo.
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG% | grep -E 'versionName|versionCode|codePath|flags=|privateFlags=' " 2>&1
echo.
echo %PWD_TXT%| %ADB% shell "ls -d /system/priv-app/ClusterMirrorRS 2>/dev/null; getprop init.svc.clustermirror" 2>&1
echo.

copy /y "%TMPF%\id.txt"   "%OUT%" >nul 2>nul
copy /y "%TMPF%\avc1.txt" "%OUT%\avc_logcat.txt" >nul 2>nul
copy /y "%TMPF%\avc2.txt" "%OUT%\avc_dmesg.txt" >nul 2>nul

echo ============================================================
echo   怎么读
echo ============================================================
echo   A) [1] 里是 u:r:untrusted_app:s0 且 [3] 里有
echo        avc: denied ... execute ... tcontext=u:object_r:su_exec:s0
echo        -^> 实锤：普通安装的应用无权执行 su。
echo           修法：放 /system/priv-app（让域变成 priv_app）再试；
echo                 若 priv_app 仍被拒，就只能靠 init 启动的 root 守护进程。
echo.
echo   A2) [1] 里已经是 u:r:priv_app:s0 但仍被拒
echo        -^> priv-app 也没用，直接走 init 守护进程方案。
echo.
echo   B) [2] 里 su 没有 x 权限（例如 -rw-r--r--）
echo        -^> 不是 SELinux 的问题，是文件本身不可执行。
echo           修法： chmod 755 /system/xbin/su （需 remount）
echo.
echo   C) [3] 里一条 avc 都没有，[2] 里 su 也是 -rwxr-xr-x
echo        -^> 那 error=13 另有原因，把本目录整个发我。
echo.
echo   原始输出已复制到：%OUT%
echo ============================================================
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到设备。请把车机切到 adb 模式并连上电脑。
pause
exit /b 1
