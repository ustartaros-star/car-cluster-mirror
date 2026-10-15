@echo off
chcp 936 >nul
setlocal
title ClusterMirror 一键彻底清除

rem ============================================================
rem  一键把车机恢复到「从没装过 ClusterMirror」的状态。
rem
rem  直接双击      = 清除 + 自动重启        （只有一次 YES 确认）
rem  加 check 参数 = 只检查，什么都不改      （uninstall_all.bat check）
rem
rem  前提：车机 adb 模式；su 密码已知（脚本里已填）。
rem  风险：会改 init.aee.rc，车机侧脚本带备份 + 5 项校验，
rem        校验不过就不写入。想先看一眼就用 check 参数。
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "PWD_TXT=adb36987"
set "SH=%~dp0uninstall_all.sh"
set "TMPF=%TEMP%\cm_uninst"
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set "ARG=force auto"
if /i "%~1"=="check" set "ARG=check"

set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "C:\Android\Sdk\platform-tools\adb.exe" set "ADB=C:\Android\Sdk\platform-tools\adb.exe"
if not defined ADB goto NO_ADB
if not exist "%SH%" goto NO_SH

echo ============================================================
echo   ClusterMirror 一键彻底清除
echo ============================================================
echo.
echo   会清掉这些：
echo     - init.aee.rc 里的 clustermirror 服务定义（最关键，不删会开机自启）
echo     - /system/priv-app/ClusterMirrorRS/
echo     - /system/etc/permissions/privapp-permissions-clustermirror-rs.xml
echo     - 数据区安装的 App 与它的全部数据
echo     - /sdcard 上的诊断报告等外部文件
echo     - /data/local/tmp 下的遗留 apk 与脚本
echo.
echo   备份会放在车机 /data/local/tmp/cm_uninstall_backup/
echo.

if "%ARG%"=="check" goto DO_IT

echo   ------------------------------------------------------------
echo   接下来会真正执行，改完 init.aee.rc 后会【自动重启车机】。
echo   输入 YES 回车继续；直接回车 = 中止。
echo   ------------------------------------------------------------
set "ANS="
set /p ANS=请输入 YES：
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
echo   [3/4] 执行清除（模式 %ARG%）...
echo ============================================================
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/uninstall_all.sh %ARG%" 2>&1
echo ============================================================
echo.

echo   [4/4] 复核（下面几行应该都是空 / No such file）...
echo %PWD_TXT%| %ADB% shell "pm path %PKG%" 2>&1
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>&1
echo %PWD_TXT%| %ADB% shell "ls -d /system/priv-app/ClusterMirrorRS" 2>&1
echo %PWD_TXT%| %ADB% shell "ls /system/etc/permissions/privapp-permissions-clustermirror-rs.xml" 2>&1
echo %PWD_TXT%| %ADB% shell "ps -A | grep -i CaptureServer" 2>&1
echo.
echo ============================================================
if "%ARG%"=="check" (
  echo   以上是【检查】结果，什么都没改。
  echo   确认无误后直接双击本脚本（不带参数）执行清除。
) else (
  echo   清除完成。如果车机没有自动重启，请手工执行： adb reboot
  echo   必须【真重启】才彻底生效（锁车待机不算）。
  echo   重启后就可以按安装指南装新版本了。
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
echo [错误] 没有检测到设备。请把车机切到 adb 模式并连上电脑。
pause
exit /b 1

:NO_ROOT
echo.
echo   [注意] 没拿到 root。手工来一遍：
echo     adb shell        (提示 please input verify password 时输入 %PWD_TXT%)
echo     $ su             (再输一次 %PWD_TXT%，直到提示符变成 #)
echo     # sh /data/local/tmp/uninstall_all.sh %ARG%
pause
exit /b 1

:PUSH_FAIL
echo [错误] 推送 uninstall_all.sh 失败。
pause
exit /b 1
