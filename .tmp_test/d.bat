@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
title ClusterMirror - 

rem ============================================================
rem   App "
rem        "
rem
rem   4 
rem    Q1  uid  shell  root
rem    Q2  display / layer stack 
rem    Q3 screencap PNG 
rem    Q4 screenrecordh264 
rem
rem  Q3 "App  SurfaceControl.screenshot"
rem  Q4 "direct  / "
rem
rem  
rem        deploy\diag_out\ 
rem ============================================================

set "OUTDIR=%~dp0diag_out"
set "PWD_TXT=adb36987"
set "NOGATE=0"
set "ADB=adb"

echo ============================================================
echo   ClusterMirror 
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB

rem ----------  ----------
set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
if %N% GTR 1 (
  echo 
  adb devices
  echo.
  set /p SERIAL=
  set "ADB=adb -s !SERIAL!"
)

if exist "%OUTDIR%" rd /s /q "%OUTDIR%"
mkdir "%OUTDIR%" >nul 2>nul

echo %OUTDIR%
echo.

rem ---------- 0.  ----------
echo [0/7]  adb root...
call %ADB% root > "%OUTDIR%\00_adb_root.txt" 2>&1
call %ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul

call :SH "id" 01_uid_root.txt
findstr /c:"uid=0" "%OUTDIR%\01_uid_root.txt" >nul 2>nul
if not errorlevel 1 (
  set "NOGATE=1"
  echo   [OK] adb root uid=0 shell
) else (
  echo   [..] adb root echo ^|adb shell
  call :SH "id" 01_uid.txt
)

echo.
echo ============================================================
echo   [1/7] 
echo ============================================================
call :SH "getprop ro.product.model"            10_model.txt
call :SH "getprop ro.build.version.release"    11_android_ver.txt
call :SH "getprop ro.build.version.sdk"        12_sdk.txt
call :SH "getprop ro.build.display.id"         13_build_id.txt
call :SH "id"                                  14_uid_final.txt
echo      : 
type "%OUTDIR%\10_model.txt"
echo   Android: 
type "%OUTDIR%\11_android_ver.txt"
echo   SDK    : 
type "%OUTDIR%\12_sdk.txt"
echo   uid    : 
type "%OUTDIR%\14_uid_final.txt"

echo.
echo ============================================================
echo   [2/7]  / layer stack 
echo ============================================================
echo   ( display )
call :SH "dumpsys SurfaceFlinger --display-id" 20_sf_displayid.txt
call :SH "dumpsys display"                     21_display.txt
call :SH "dumpsys SurfaceFlinger --list"       22_sf_layerlist.txt
echo   --- SurfaceFlinger display-id ---
type "%OUTDIR%\20_sf_displayid.txt" 2>nul
echo   --- display  ---
findstr /i "mVirtualDisplays VirtualDisplay mDisplayId FLAG" "%OUTDIR%\21_display.txt" > "%OUTDIR%\21b_display_filtered.txt" 2>nul
type "%OUTDIR%\21b_display_filtered.txt" 2>nul
echo   ---  ---
for /f %%c in ('type "%OUTDIR%\22_sf_layerlist.txt" 2^>nul ^| find /c /v ""') do echo    %%c  22_sf_layerlist.txt

echo.
echo ============================================================
echo   [3/7] App 
echo ============================================================
call :SH "dumpsys package com.driver.clustermirror.rs" 30_pkg_dump.txt
findstr /i "READ_FRAME_BUFFER CAPTURE_VIDEO_OUTPUT CAPTURE_SECURE_VIDEO_OUTPUT" "%OUTDIR%\30_pkg_dump.txt" > "%OUTDIR%\31_perm_lines.txt" 2>nul
echo   ---  ---
type "%OUTDIR%\31_perm_lines.txt" 2>nul
echo.
findstr /i "READ_FRAME_BUFFER" "%OUTDIR%\30_pkg_dump.txt" >nul 2>nul
if errorlevel 1 (
  echo   [] / READ_FRAME_BUFFER  
  echo           1  manifest + 1  XML
) else (
  echo   []  READ_FRAME_BUFFER  
)
findstr /i "CAPTURE_VIDEO_OUTPUT" "%OUTDIR%\30_pkg_dump.txt" >nul 2>nul
if errorlevel 1 (
  echo   []  CAPTURE_VIDEO_OUTPUT  priv-app 
) else (
  echo   []  CAPTURE_VIDEO_OUTPUT  priv-app 
)

echo.
echo ============================================================
echo   [4/7] screencap 
echo ============================================================
echo   ( 2 = md5 =)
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
echo   shot1.png = !S1!     shot2.png = !S2! 
echo   1920x720  PNG  KB 50KB 
if !S1! GEQ 20000 (
  echo   [] screencap   
) else (
  echo   [] screencap /  
)

echo.
echo ============================================================
echo   [5/7] screenrecord 
echo ============================================================
echo   ( 5 /)
call :SH "screenrecord --help" 50_screenrecord_help.txt
call :SH "rm -f /sdcard/cm_diag.h264" 51_rm.txt
call :SH "screenrecord --output-format=h264 --time-limit 5 /sdcard/cm_diag.h264" 52_screenrecord.txt
echo   --- screenrecord  ---
type "%OUTDIR%\52_screenrecord.txt" 2>nul
call :SH "ls -l /sdcard/cm_diag.h264" 53_h264_ls.txt
type "%OUTDIR%\53_h264_ls.txt" 2>nul
call %ADB% pull /sdcard/cm_diag.h264 "%OUTDIR%\diag.h264" >nul 2>nul

set "H=0"
for %%F in ("%OUTDIR%\diag.h264") do set "H=%%~zF"
echo   diag.h264 = !H! 5 
findstr /i "No such file" "%OUTDIR%\53_h264_ls.txt" >nul 2>nul
if not errorlevel 1 (
  echo   []    ROM  screenrecord 
  echo           52_screenrecord.txt  50_screenrecord_help.txt 
) else if !H! GEQ 30000 (
  echo   []   direct  T2 
) else (
  echo   []   
  echo          direct / MediaProjection 
)

echo.
echo ============================================================
echo   [6/7] 
echo ============================================================
call :SH "ls -l /dev/graphics/fb0"                      60_fb0.txt
call :SH "dumpsys media_projection"                     61_media_projection.txt
call :SH "ls -l /system/bin/screencap /system/bin/screenrecord" 62_bins.txt
echo   --- /dev/graphics/fb0 ---
type "%OUTDIR%\60_fb0.txt" 2>nul
echo   ---  ---
type "%OUTDIR%\62_bins.txt" 2>nul
echo   --- media_projection  ---
findstr /i "Active Projection Token" "%OUTDIR%\61_media_projection.txt" > "%OUTDIR%\61b_mp_filtered.txt" 2>nul
type "%OUTDIR%\61b_mp_filtered.txt" 2>nul

echo.
echo ============================================================
echo   [7/7] 
echo ============================================================
echo ClusterMirror > "%OUTDIR%\SUMMARY.txt"
echo %DATE% %TIME%>> "%OUTDIR%\SUMMARY.txt"
echo.>> "%OUTDIR%\SUMMARY.txt"
echo []>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\10_model.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [Android ]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\11_android_ver.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [SDK]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\12_sdk.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [uid]>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\14_uid_final.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo [screencap ] shot1=!S1!  shot2=!S2! >> "%OUTDIR%\SUMMARY.txt"
echo [screenrecord ] diag.h264=!H! >> "%OUTDIR%\SUMMARY.txt"
echo []>> "%OUTDIR%\SUMMARY.txt"
type "%OUTDIR%\31_perm_lines.txt">> "%OUTDIR%\SUMMARY.txt" 2>nul
echo.>> "%OUTDIR%\SUMMARY.txt"
echo >> "%OUTDIR%\SUMMARY.txt"

echo   SUMMARY.txt %OUTDIR%\SUMMARY.txt
echo.
echo ============================================================
echo   
echo     %OUTDIR%
echo ============================================================
echo.
pause
goto :EOF


rem ============================================================
rem  
rem ============================================================

rem :SH "<>" <>
rem  call  adb PATH  adb.bat / adb.cmd
rem       ""
:SH
if "%NOGATE%"=="1" (
  call %ADB% shell %~1 > "%OUTDIR%\%~2" 2>&1
) else (
  echo %PWD_TXT%| call %ADB% shell %~1 > "%OUTDIR%\%~2" 2>&1
)
goto :EOF

:NO_ADB
echo []  adb platform-tools  PATH
pause
exit /b 1

:NO_DEV
echo [] adb devices  device 
echo         adb 
pause
exit /b 1
