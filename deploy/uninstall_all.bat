@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 彻底清除（恢复到全新车状态）

rem ============================================================
rem  把车机恢复到「从没装过 ClusterMirror」的状态，用于干净地验证新版本。
rem
rem  会清掉：init.aee.rc 里的服务定义 / priv-app / 权限白名单 /
rem          数据区包 / 应用数据 / 外部数据 / /data/local/tmp 遗留
rem
rem  风险：会改 init.aee.rc（开机关键文件）。
rem        车机侧脚本带备份 + 5 项校验，校验不过就不写入。
rem        但仍建议先跑【1 = 只检查】看一眼。
rem
rem  前提：车机 adb 模式；su 密码已知（脚本内已填）。
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "PWD_TXT=adb36987"
set "SH=%~dp0uninstall_all.sh"
set "TMPF=%TEMP%\cm_uninst"
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "C:\Android\Sdk\platform-tools\adb.exe" set "ADB=C:\Android\Sdk\platform-tools\adb.exe"
if not defined ADB goto NO_ADB
if not exist "%SH%" goto NO_SH

echo ============================================================
echo   ClusterMirror 彻底清除（恢复到全新车状态）
echo ============================================================
echo.
echo   要清掉的东西：
echo     - /system/etc/init/hw/init.aee.rc 里的 clustermirror 服务定义
echo     - /system/priv-app/ClusterMirrorRS/
echo     - /system/etc/permissions/privapp-permissions-clustermirror-rs.xml
echo     - 数据区包 /data/app/com.driver.clustermirror.rs-*
echo     - /data/data、/data/user/0、外部 Android/data 下的应用数据
echo     - /data/local/tmp 下的遗留脚本与 apk
echo.
echo   请选择：
echo     1 = 只检查（什么都不改）        [建议先跑这个]
echo     2 = 执行清除
echo     3 = 执行清除，并自动真重启
echo.
set "CH="
set /p CH=输入 1/2/3 后回车（直接回车 = 1）：
if not defined CH set "CH=1"

set "ARG="
if "%CH%"=="1" set "ARG=check"
if "%CH%"=="2" set "ARG=force"
if "%CH%"=="3" set "ARG=force auto"
if not defined ARG set "ARG=check"

if "%ARG%"=="check" goto DO_IT

echo.
echo ------------------------------------------------------------
echo  即将【真正执行清除】，会修改 init.aee.rc 并需要重启才能完全生效。
echo  输入 YES 后回车继续，其它任何输入都会中止。
echo ------------------------------------------------------------
set "ANS="
set /p ANS=请输入 YES 确认：
if /i not "%ANS%"=="YES" goto ABORTED

:DO_IT
echo.
echo   检查设备 ...
%ADB% devices
%ADB% get-state >nul 2>nul
if errorlevel 1 goto NO_DEV

echo.
echo   [1/4] 取 root ...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" > "%TMPF%\id.txt" 2>nul
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto NO_ROOT

echo.
echo   [2/4] 推送清除脚本 ...
%ADB% push "%SH%" /data/local/tmp/uninstall_all.sh
if errorlevel 1 goto PUSH_FAIL

echo.
echo   [3/4] 执行（模式 %ARG%）...
echo ============================================================
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/uninstall_all.sh %ARG%" 2>&1
echo ============================================================
echo.

echo   [4/4] 清除后复核（下面几行应该都是空 / Not found）...
echo %PWD_TXT%| %ADB% shell "pm path %PKG%" 2>&1
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>&1
echo %PWD_TXT%| %ADB% shell "ls -d /system/priv-app/ClusterMirrorRS" 2>&1
echo %PWD_TXT%| %ADB% shell "ls /system/etc/permissions/privapp-permissions-clustermirror-rs.xml" 2>&1
echo %PWD_TXT%| %ADB% shell "ps -A | grep -i CaptureServer" 2>&1
echo.
echo ============================================================
if "%ARG%"=="check" (
  echo   以上是【检查】结果，什么都没改。
  echo   确认无误后重跑本脚本，选 3 = 执行清除并自动重启。
) else (
  echo   清除已执行。若还没重启，请执行： adb reboot
  echo   必须【真重启】才彻底生效（锁车待机不算）。
)
echo ============================================================
echo.
pause
goto :EOF

:ABORTED
echo.
echo  已中止，什么都没做。
pause
exit /b 0

:NO_ADB
echo [错误] 找不到 adb。装 platform-tools 或改本脚本里的 ADB 路径。
pause
exit /b 1

:NO_SH
echo [错误] 找不到 %SH%
echo        请确认 uninstall_all.bat 与 uninstall_all.sh 在同一个目录（deploy\）。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已连接设备。本脚本需要在 adb 模式下运行。
pause
exit /b 1

:NO_ROOT
echo.
echo   [注意] 没拿到 root。请手工来一遍：
echo     1) adb shell     提示 please input verify password 时输入 %PWD_TXT%
echo     2) 提示符变成 $ 后输入 su，再输一次 %PWD_TXT% 直到变成 #
echo     3) 然后执行： sh /data/local/tmp/uninstall_all.sh %ARG%
pause
exit /b 1

:PUSH_FAIL
echo [错误] 推送 uninstall_all.sh 失败。
pause
exit /b 1
