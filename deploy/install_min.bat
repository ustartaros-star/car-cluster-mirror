@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 最小代价安装（新车）
rem  ！！！！ 重要提示（2026-10-15 实测推翻）！！！！
rem  本脚本【只装 APK】，装完 App 能开，但【投屏不会有画面】。
rem  原因：App 执行 /system/xbin/su 被拒（error=13 Permission denied），
rem        它自己起不来采集进程；而虚拟显示本车拿不到画面。
rem  要能投屏，必须放 priv-app + 写 init 服务定义 + 重启。
rem  -^> 请改用 deploy\install.bat（完整安装）。
rem  本脚本保留仅用于「只看界面、不看画面」的场合。

rem ============================================================
rem  新车最小代价安装：只做一件事 ---- 装 APK。
rem
rem  不需要：remount / priv-app / 权限白名单 / 改 init.aee.rc / 重启车机。
rem  前提  ：车机 su 可用（App 里已内置 root 密码），本车已满足。
rem
rem  依据  ：docs\新车最小代价安装方案.md
rem          （虚拟显示在本车拿不到画面；能出图的只有 root 系引擎，
rem            而 App 能在 su 下自己把助手拉起来，不需要 init 服务）
rem
rem  用法  ：双击即可
rem          install_min.bat "D:\路径\某个.apk"   指定 APK
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "APKDIR=%~dp0..\ClusterMirror"
if not exist "%APKDIR%" set "APKDIR=%~dp0"
set "PWD_TXT=adb36987"
set "TMPF=%TEMP%\cm_min"
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "C:\Android\Sdk\platform-tools\adb.exe" set "ADB=C:\Android\Sdk\platform-tools\adb.exe"
if not defined ADB goto NO_ADB

echo ============================================================
echo   ClusterMirror 最小代价安装（新车）
echo ============================================================
echo.
echo   本脚本只做：检查设备  -^>  装 APK  -^>  启动 App
echo   不做 remount / priv-app / 白名单 / init.aee.rc / 重启车机
echo.

%ADB% devices
echo.

set "APK="
if not "%~1"=="" set "APK=%~1"
if defined APK goto HAVE_APK
echo   在 %APKDIR% 里按名字倒序找最新 APK ...
for /f "delims=" %%A in ('dir /b /o-n "%APKDIR%\*.apk" 2^>nul') do if not defined APK set "APK=%APKDIR%\%%A"

:HAVE_APK
echo.
if not defined APK goto NO_APK
if not exist "%APK%" goto NO_APK

echo   [1/3] 使用 APK：%APK%
for %%F in ("%APK%") do echo         大小 = %%~zF 字节
echo.

echo   [2/3] 安装中（-r 覆盖安装，-d 允许版本降级）...
%ADB% install -r -d "%APK%" > "%TMPF%\inst.txt" 2>&1
type "%TMPF%\inst.txt"
findstr /i "Success" "%TMPF%\inst.txt" >nul
if not errorlevel 1 goto INSTALL_OK

echo.
echo   adb install 没成功，改用 push + pm install 兜底 ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk >nul 2>&1
echo %PWD_TXT%| %ADB% shell "pm install -r -d /data/local/tmp/ClusterMirrorRS.apk" 2>&1
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\pkg.txt"
findstr /i /c:"versionName" /c:"versionCode" /c:"codePath" "%TMPF%\pkg.txt"
echo.
echo   如果上面看到了 versionName=1.36-vprobe，就算装好了。
goto START_APP

:INSTALL_OK
echo.
echo   安装成功。
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\pkg.txt"
findstr /i /c:"versionName" /c:"versionCode" /c:"codePath" "%TMPF%\pkg.txt"

:START_APP
echo.
echo   [3/3] 启动 App ...
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.
echo ============================================================
echo   装完了。接下来在车机上做两件事：
echo ============================================================
echo   1) 切到【U 盘模式】（投屏通道只在 U 盘模式可用，本车硬约束）
echo   2) 引擎选【自动】或【Root 帧流】-^> 点【开始投屏】
echo      第一次会多等约 8 秒：它会先找 root 守护进程，找不到就自动改用 su 拉助手
echo.
echo   预期日志（留在 adb 模式下可以自己看）：
echo     root 守护进程不可用，尝试降级 root 帧流
echo     [ENG] 引擎=root_stream 中文名=root 帧流(app_process)
echo.
echo   以后开机不用做任何操作；车机桌面上会显示 App 图标，可直接点开。
echo   卸载即干净： adb uninstall %PKG%
echo ============================================================
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。
echo        请安装 platform-tools 并加进 PATH，或直接改本脚本里的 ADB 路径。
pause
exit /b 1

:NO_APK
echo [错误] 在 %APKDIR% 里没找到任何 APK。
echo        请确认 ClusterMirror-v1.36-vprobe.apk 在该目录下，
echo        或把 APK 的完整路径当参数传进来：
echo          install_min.bat "D:\某个\ClusterMirror-v1.36-vprobe.apk"
pause
exit /b 1
