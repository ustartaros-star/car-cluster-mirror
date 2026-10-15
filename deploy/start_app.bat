@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 启动 App（免手输密码）

rem ============================================================
rem  用途：车机处于 adb 模式时，双击本文件即可启动「仪表盘投屏RS」。
rem
rem  为什么不能直接敲 adb shell am start：
rem    本车机 shell 有一道 verify password 校验，
rem    `adb shell ^<命令^>` 这种带命令的形式下没法交互输密码，会卡住。
rem    必须把口令用管道喂进去（与第三方工具箱同款写法）：
rem        echo adb36987|adb shell "am start -n com.driver.clustermirror.rs/.MainActivity"
rem    本脚本做的就是这件事，并且先 adb root。
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "ACT=.MainActivity"
set "PWD_TXT=adb36987"

echo ============================================================
echo   启动 ClusterMirror「仪表盘投屏RS」
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB

set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
set "ADB=adb"
if %N% GTR 1 (
  echo 检测到多台设备，请选一台：
  adb devices
  echo.
  set /p SERIAL=输入要安装的序列号后回车：
  set "ADB=adb -s %SERIAL%"
)

echo [1/3] adb root ...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul

echo [2/3] 启动 App ...
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/%ACT%" 2>&1
echo.

echo [3/3] 确认是否已启动（出现包名即成功）：
echo %PWD_TXT%| %ADB% shell "ps -A | grep %PKG%" 2>&1
echo.
echo ============================================================
echo   若已启动：到车机上点【开始投屏】即可。
echo   若没反应：到车机「设置 - 应用」列表里手动找「仪表盘投屏RS」打开
echo             （priv-app 在本车桌面不显示图标，属已知问题）。
echo ============================================================
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到车机设备。
echo        请确认：车机处于【adb 模式】、数据线已连接、驱动正常。
pause
exit /b 1
