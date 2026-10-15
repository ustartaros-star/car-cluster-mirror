@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 重复包 / priv-app 真实版本核对

rem ============================================================
rem  用途：一次回答三个问题（只读，除了 adb root 不改任何东西）
rem    1) 车机上本应用到底装了几份？
rem    2) 现在真正在跑的是哪一份（pm path / codePath）？
rem    3) /system/priv-app 里那份 APK 的【真实版本】是多少？
rem
rem  为什么要单独有这个脚本：
rem    update_app.bat 的版本核对用的是 dumpsys package，
rem    它报的是【当前生效的那份】（通常是 /data/app 的数据区更新），
rem    所以它永远显示新版本 ---- 天生发现不了 priv-app 里那份是旧的。
rem    本脚本把 priv-app 的 APK 拉回本机、用 aapt2 读真实 versionName，
rem    两边一对比就知道热更新到底有没有写进 priv-app。
rem
rem  单文件自包含，拷到任何目录都能跑。
rem ============================================================

set "PKG=com.driver.clustermirror.rs"
set "SYSAPK=/system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk"
set "SYSDIR=/system/priv-app/ClusterMirrorRS"
set "PWD_TXT=adb36987"
set "TMPF=%TEMP%\cm_dup"
set "OUT=%USERPROFILE%\Desktop\cm_dup"
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul
if not exist "%OUT%" mkdir "%OUT%" >nul 2>nul

rem ---- 找 adb ----
set "ADB="
where adb >nul 2>nul
if not errorlevel 1 set "ADB=adb"
if not defined ADB if exist "C:\Android\Sdk\platform-tools\adb.exe" set "ADB=C:\Android\Sdk\platform-tools\adb.exe"
if not defined ADB goto NO_ADB

%ADB% get-state >nul 2>nul
if errorlevel 1 goto NO_DEV

echo ============================================================
echo   重复包 / priv-app 真实版本核对
echo   包名: %PKG%
echo ============================================================
echo.

rem ------------------------------------------------------------
echo [1/5] 设备 ...
echo ------------------------------------------------------------
%ADB% devices
echo.
echo   取 root（读 /system 需要；会重启 adbd，属正常）...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" > "%TMPF%\id.txt" 2>nul
type "%TMPF%\id.txt"
echo.

rem ------------------------------------------------------------
echo [2/5] 装了哪几份（pm path 逐行就是一份）...
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "pm path %PKG%" > "%TMPF%\pmpath.txt" 2>nul
type "%TMPF%\pmpath.txt"
set /a CNT=0
for /f "usebackq delims=" %%L in ("%TMPF%\pmpath.txt") do set /a CNT+=1
echo   副本数量 = !CNT!
echo.
echo   带路径的包清单（对照用）：
echo %PWD_TXT%| %ADB% shell "pm list packages -f %PKG%" 2>nul > "%TMPF%\pmlist.txt"
type "%TMPF%\pmlist.txt"
echo.

rem ------------------------------------------------------------
echo [3/5] 当前【生效】的版本与 codePath（dumpsys）...
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\pkg.txt"
findstr /i /c:"versionName" /c:"versionCode" /c:"codePath" /c:"resourcePath" /c:"CAPTURE_VIDEO_OUTPUT" /c:"CAPTURE_SECURE_VIDEO_OUTPUT" "%TMPF%\pkg.txt"
echo.

rem ------------------------------------------------------------
echo [4/5] /system/priv-app 里的实况 ...
echo ------------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "ls -l %SYSDIR%" > "%TMPF%\sysls.txt" 2>&1
type "%TMPF%\sysls.txt"
echo   私有的 md5（priv-app 那份）:
echo %PWD_TXT%| %ADB% shell "md5sum %SYSAPK%" 2>&1
echo   待推送文件的 md5（/data/local/tmp 里那份，如果有）:
echo %PWD_TXT%| %ADB% shell "md5sum /data/local/tmp/ClusterMirrorRS.apk" 2>&1
echo.

rem ------------------------------------------------------------
echo [5/5] 把 priv-app 的 APK 拉回本机，读它的真实版本 ...
echo ------------------------------------------------------------
del /q "%TMPF%\privapp.apk" >nul 2>nul
%ADB% pull %SYSAPK% "%TMPF%\privapp.apk" >nul 2>&1
if not exist "%TMPF%\privapp.apk" (
  echo   [注意] 拉取失败 ---- 可能没 root，或该路径不存在。
  echo.
  goto SUMMARY
)
for %%F in ("%TMPF%\privapp.apk") do echo   已拉回: %%~zF 字节  -^> %TMPF%\privapp.apk
set "AAPT2="
if exist "C:\Android\Sdk\build-tools\36.0.0\aapt2.exe" set "AAPT2=C:\Android\Sdk\build-tools\36.0.0\aapt2.exe"
if defined AAPT2 (
  echo   priv-app 里那份 APK 的真实版本:
  "!AAPT2!" dump badging "%TMPF%\privapp.apk" 2>nul | findstr /i "package:"
) else (
  echo   [注意] 本机没找到 aapt2 ---- 只有 md5，没法读版本号。
  echo          可手工执行: aapt2 dump badging "%TMPF%\privapp.apk"
)
echo.

:SUMMARY
echo ============================================================
echo   怎么读结果
echo ============================================================
echo   A) 第 [2/5] 步 pm path 只有一行，且路径在 /system/priv-app 下
echo        -^> 干净。只有一份，装的就是 priv-app 那份。
echo.
echo   B) 第 [2/5] 步里出现 /data/app/...
echo        -^> 真正在跑的是【数据区那份】；priv-app 里那份只是"身份占位"。
echo           这不一定是坏事：系统应用的数据区更新会继承 privileged 身份，
echo           所以 CAPTURE_VIDEO_OUTPUT 照样 granted=true。
echo           但风险是：一旦数据区更新被清掉（uninstall / 恢复出厂 / OTA），
echo           就会回落到 priv-app 里那个【旧版本】。
echo.
echo   C) 第 [5/5] 步读出的 priv-app 版本 低于 第 [3/5] 步的 versionName
echo        -^> 实锤：热更新从来没有真正写进 priv-app，priv-app 一直是旧版。
echo           修法（建议 adb 模式做，做完要重启一次车机）：
echo             adb root
echo             adb remount
echo             adb push ^<你的最新 APK^> /data/local/tmp/ClusterMirrorRS.apk
echo             adb shell "cp -f /data/local/tmp/ClusterMirrorRS.apk %SYSAPK%"
echo             adb shell "chmod 644 %SYSAPK%"
echo             adb shell "md5sum /data/local/tmp/ClusterMirrorRS.apk %SYSAPK%"
echo             adb shell "pm uninstall %PKG%"
echo             adb shell "pm install -r -d %SYSAPK%"
echo             adb reboot
echo           最后那条 md5sum 两个值必须一样，才算真的写进去了。
echo.
echo ============================================================
echo   全部原始输出已复制到: %OUT%
echo ============================================================
copy /y "%TMPF%\pmpath.txt" "%OUT%" >nul 2>nul
copy /y "%TMPF%\pmlist.txt" "%OUT%" >nul 2>nul
copy /y "%TMPF%\pkg.txt"    "%OUT%" >nul 2>nul
copy /y "%TMPF%\sysls.txt"  "%OUT%" >nul 2>nul
if exist "%TMPF%\privapp.apk" copy /y "%TMPF%\privapp.apk" "%OUT%" >nul 2>nul
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请确认已安装 platform-tools，或把它加进 PATH。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已连接设备。本脚本需要在 adb 模式下运行，
echo        请先把车机从 U 盘模式切回 adb 模式。
pause
exit /b 1
