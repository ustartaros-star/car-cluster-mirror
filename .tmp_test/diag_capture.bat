@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 截屏链路取证（不改代码）

rem ============================================================
rem  目的：在不改动任何 App 代码的前提下，把"这台车机到底能用
rem        哪条路径取到屏幕画面"这件事一次性取证清楚。
rem
rem  它回答 4 个问题：
rem    Q1 截屏时的真实 uid 是 shell 还是 root？（口令管道是否可用）
rem    Q2 中控屏画面挂在哪个 display / layer stack 上？
rem    Q3 screencap 出来的图是真的有内容，还是黑屏？（PNG 体积判定）
rem    Q4 screenrecord（虚拟显示）能不能拿到画面？（h264 体积判定）
rem
rem  Q3 决定"路径三（App 进程内 SurfaceControl.screenshot）"是否值得做；
rem  Q4 决定"direct 引擎 / 虚拟显示"这条路是否彻底死掉。
rem
rem  用法：车机连好数据线后，双击本文件。全程自动，结果在
rem        deploy\diag_out\ 目录里，把整个目录打包发回即可。
rem ============================================================

set "OUTDIR=%~dp0diag_out"
set "PWD_TXT=adb36987"
set "NOGATE=0"
set "ADB=adb"

echo ============================================================
echo   ClusterMirror 截屏链路取证
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB

rem ---------- 选设备 ----------
set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
if %N% GTR 1 (
  echo 检测到多台设备：
  adb devices
  echo.
  set /p SERIAL=输入车机序列号后回车：
  set "ADB=adb -s !SERIAL!"
)

if exist "%OUTDIR%" rd /s /q "%OUTDIR%"
mkdir "%OUTDIR%" >nul 2>nul

echo 输出目录：%OUTDIR%
echo.

rem ---------- 0. 尝试免口令 ----------
echo [0/7] 尝试 adb root（成功则后续无需口令管道）...
call %ADB% root > "%OUTDIR%\00_adb_root.txt" 2>&1
call %ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul

call :SH "id" 01_uid_root.txt
findstr /c:"uid=0" "%OUTDIR%\01_uid_root.txt" >nul 2>nul
if not errorlevel 1 (
  set "NOGATE=1"
  echo   [OK] adb root 生效，uid=0，后续直接用 shell，无需口令。
) else (
  echo   [..] adb root 未生效，改用「口令管道」模式（echo 口令^|adb shell）。
  call :SH "id" 01_uid.txt
)

echo.
echo ============================================================
echo   [1/7] 环境信息
echo ============================================================
call :SH "getprop ro.product.model"            10_model.txt
call :SH "getprop ro.build.version.release"    11_android_ver.txt
call :SH "getprop ro.build.version.sdk"        12_sdk.txt
call :SH "getprop ro.build.display.id"         13_build_id.txt
call :SH "id"                                  14_uid_final.txt
echo   机型   : 
type "%OUTDIR%\10_model.txt"
echo   Android: 
type "%OUTDIR%\11_android_ver.txt"
echo   SDK    : 
type "%OUTDIR%\12_sdk.txt"
echo   uid    : 
type "%OUTDIR%\14_uid_final.txt"

echo.
echo ============================================================
echo   [2/7] 显示屏 / layer stack 清点
echo ============================================================
echo   (中控屏画面挂在哪个 display 上，决定要截哪一块)
call :SH "dumpsys SurfaceFlinger --display-id" 20_sf_displayid.txt
call :SH "dumpsys display"                     21_display.txt
call :SH "dumpsys SurfaceFlinger --list"       22_sf_layerlist.txt
echo   --- SurfaceFlinger display-id ---
type "%OUTDIR%\20_sf_displayid.txt" 2>nul
echo   --- display 里的虚拟显示摘要 ---
findstr /i "mVirtualDisplays VirtualDisplay mDisplayId FLAG" "%OUTDIR%\21_display.txt" > "%OUTDIR%\21b_display_filtered.txt" 2>nul
type "%OUTDIR%\21b_display_filtered.txt" 2>nul
echo   --- 图层数量 ---
for /f %%c in ('type "%OUTDIR%\22_sf_layerlist.txt" 2^>nul ^| find /c /v ""') do echo   共 %%c 个图层（完整列表见 22_sf_layerlist.txt）

echo.
echo ============================================================
echo   [3/7] App 权限授予情况（决定路径三可行性）
echo ============================================================
call :SH "dumpsys package com.driver.clustermirror.rs" 30_pkg_dump.txt
findstr /i "READ_FRAME_BUFFER CAPTURE_VIDEO_OUTPUT CAPTURE_SECURE_VIDEO_OUTPUT" "%OUTDIR%\30_pkg_dump.txt" > "%OUTDIR%\31_perm_lines.txt" 2>nul
echo   --- 捕获类权限相关行 ---
type "%OUTDIR%\31_perm_lines.txt" 2>nul
echo.
findstr /i "READ_FRAME_BUFFER" "%OUTDIR%\30_pkg_dump.txt" >nul 2>nul
if errorlevel 1 (
  echo   [结论] 未授予/未声明 READ_FRAME_BUFFER —— 路径三当前必然失败。
  echo          若要走路径三，需补 1 行 manifest + 1 行白名单 XML。
) else (
  echo   [结论] 已出现 READ_FRAME_BUFFER —— 路径三的前置权限已具备。
)
findstr /i "CAPTURE_VIDEO_OUTPUT" "%OUTDIR%\30_pkg_dump.txt" >nul 2>nul
if errorlevel 1 (
  echo   [结论] 未看到 CAPTURE_VIDEO_OUTPUT —— priv-app 安装可能没生效。
) else (
  echo   [结论] 已出现 CAPTURE_VIDEO_OUTPUT —— priv-app 安装生效。
)

echo.
echo ============================================================
echo   [4/7] screencap 取证（判「有没有内容」）
echo ============================================================
echo   (连续截两张，间隔 2 秒：体积大=有内容；两张 md5 相同=画面静止)
call :SH "screencap -p /sdcard/cm_diag1.png" 40_screencap1.txt
ping 127.0.0.1 -n 3 >nul
call :SH "screencap -p /sdcard/cm_diag2.png" 41_screencap2.txt
call :SH "ls -l /sdcard/cm_diag1.png /sdcard/cm_diag2.png" 42_screencap_ls.txt
type "%OUTDIR%\42_screencap_ls.txt" 2>nul
call %ADB% pull /sdcard/cm_diag1.png "%OUTDIR%\shot1.png" >nul 2>nul
call %ADB% pull /sdcard/cm_diag2.png "%OUTDIR%\shot2.png" >nul 2>nul
call :SH "md5sum /sdcard/cm_diag1.png /sdcard/cm_diag2.png" 43_screencap_md5.txt
type "%OUTDIR%\43_screencap_md5.txt" 2>nul

set "S1=0" & set "S2=0"
for %%F in ("%OUTDIR%\shot1.png") do set "S1=%%~zF"
for %%F in ("%OUTDIR%\shot2.png") do set "S2=%%~zF"
echo   shot1.png = !S1! 字节    shot2.png = !S2! 字节
echo   （1920x720 纯黑 PNG 通常只有几 KB；正常界面一般 50KB 以上）
if !S1! GEQ 20000 (
  echo   [结论] screencap 有实际内容 —— 取屏通道是通的，「路径三」值得做。
) else (
  echo   [结论] screencap 体积过小，疑似黑屏/空屏 —— 先解决这一层再谈优化。
)

echo.
echo ============================================================
echo   [5/7] screenrecord 取证（判「虚拟显示这条路通不通」）
echo ============================================================
echo   (录制 5 秒，若不支持/被遮蔽，文件会缺失或只有几百字节)
call :SH "screenrecord --help" 50_screenrecord_help.txt
call :SH "rm -f /sdcard/cm_diag.h264" 51_rm.txt
call :SH "screenrecord --output-format=h264 --time-limit 5 /sdcard/cm_diag.h264" 52_screenrecord.txt
echo   --- screenrecord 输出 ---
type "%OUTDIR%\52_screenrecord.txt" 2>nul
call :SH "ls -l /sdcard/cm_diag.h264" 53_h264_ls.txt
type "%OUTDIR%\53_h264_ls.txt" 2>nul
call %ADB% pull /sdcard/cm_diag.h264 "%OUTDIR%\diag.h264" >nul 2>nul

set "H=0"
for %%F in ("%OUTDIR%\diag.h264") do set "H=%%~zF"
echo   diag.h264 = !H! 字节（5 秒）
findstr /i "No such file" "%OUTDIR%\53_h264_ls.txt" >nul 2>nul
if not errorlevel 1 (
  echo   [结论] 录制根本没产出文件 —— 多半是该 ROM 里没有 screenrecord 或它被禁用。
  echo          可查 52_screenrecord.txt 与 50_screenrecord_help.txt 确认。
) else if !H! GEQ 30000 (
  echo   [结论] 虚拟显示能取到画面 —— direct 引擎当年失败另有原因，值得按 T2 复测。
) else (
  echo   [结论] 录出来了但体积过小 —— 虚拟显示拿到的很可能是黑帧。
  echo          direct / MediaProjection 这条路基本可以放弃，走路径三。
)

echo.
echo ============================================================
echo   [6/7] 其它取屏通道探测
echo ============================================================
call :SH "ls -l /dev/graphics/fb0"                      60_fb0.txt
call :SH "dumpsys media_projection"                     61_media_projection.txt
call :SH "ls -l /system/bin/screencap /system/bin/screenrecord" 62_bins.txt
echo   --- /dev/graphics/fb0 ---
type "%OUTDIR%\60_fb0.txt" 2>nul
echo   --- 相关二进制 ---
type "%OUTDIR%\62_bins.txt" 2>nul
echo   --- media_projection 摘要 ---
findstr /i "Active Projection Token" "%OUTDIR%\61_media_projection.txt" > "%OUTDIR%\61b_mp_filtered.txt" 2>nul
type "%OUTDIR%\61b_mp_filtered.txt" 2>nul

echo.
echo ============================================================
echo   [7/7] 汇总
echo ============================================================
echo ClusterMirror 截屏链路取证汇总> "%OUTDIR%\SUMMARY.txt"
echo 生成时间：%DATE% %TIME%>> "%OUTDIR%\SUMMARY.txt"
echo.>> "%OUTDIR%\SUMMARY.txt"
echo [机型]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\10_model.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [Android 版本]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\11_android_ver.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [SDK]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\12_sdk.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [uid]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\14_uid_final.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [screencap 体积] shot1=!S1!  shot2=!S2! 字节>> "%OUTDIR%\SUMMARY.txt"
echo [screenrecord 体积] diag.h264=!H! 字节>> "%OUTDIR%\SUMMARY.txt"
echo [捕获类权限相关行]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\31_perm_lines.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo.>> "%OUTDIR%\SUMMARY.txt"
echo 说明：把本目录整体打包发回即可。>> "%OUTDIR%\SUMMARY.txt"

echo   SUMMARY.txt 已生成：%OUTDIR%\SUMMARY.txt
echo.
echo ============================================================
echo   取证完成。请把整个目录打包发回：
echo     %OUTDIR%
echo ============================================================
echo.
pause
goto :EOF


rem ============================================================
rem  子过程
rem ============================================================

rem :SH "<远程命令>" <输出文件名>
rem 注意：一律用 call 调用 adb。否则若用户 PATH 里存在 adb.bat / adb.cmd
rem       这类包装器，批处理会"链式转移"导致本脚本被提前终止。
:SH
if "%NOGATE%"=="1" (
  call %ADB% shell %~1 > "%OUTDIR%\%~2" 2>&1
) else (
  echo %PWD_TXT%| call %ADB% shell %~1 > "%OUTDIR%\%~2" 2>&1
)
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并把它加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已授权的车机设备（adb devices 里没有 device 状态的行）。
echo        请确认：车机处于 adb 模式、数据线已连接、驱动正常。
pause
exit /b 1
