@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 媒体投影(MediaProjection) 可用性测试

rem ============================================================
rem  目的：验证 MediaProjection 在这台车上到底能不能拿到画面。
rem
rem  为什么它重要：
rem    screenrecord 已实测能拿到完整非黑画面（工程模式界面，平均亮度 138）。
rem    screenrecord 与 MediaProjection 用的是同一类"非安全虚拟显示"，
rem    所以 MediaProjection 大概率也能用 —— 若成立，
rem    priv-app / 白名单 / init.aee.rc / 重启 这四样可以全部去掉。
rem
rem  为什么在 adb 模式下就能测：
rem    MediaProjection -> VirtualDisplay -> ImageReader 取帧这一步不依赖仪表盘，
rem    只有最后"把画面显示到仪表盘"才需要 U 盘模式。所以看 App 的取帧日志就够了。
rem
rem  本脚本单文件自包含，不依赖任何 .sh
rem ============================================================

set "PWD_TXT=adb36987"
set "PKG=com.driver.clustermirror.rs"
set "LOGPATH=/data/data/%PKG%/files/diagnostic-reports/clustermirror_diag_live.txt"
set "OUT=%USERPROFILE%\Desktop\cm_mp_test"
set "TMPF=%TEMP%\cm_mp"

echo ============================================================
echo   MediaProjection 可用性测试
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

echo [1/4] 获取 root ...
%ADB% root >nul 2>&1
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK]
echo.

echo [2/4] 预授权媒体投影（免掉每次的投屏弹窗）...
echo %PWD_TXT%| %ADB% shell "appops set %PKG% PROJECT_MEDIA allow" 2>&1
echo %PWD_TXT%| %ADB% shell "appops get %PKG% PROJECT_MEDIA" 2>&1
echo.

echo [3/4] 清空旧日志（便于只看本次）...
echo %PWD_TXT%| %ADB% shell "rm -f %LOGPATH%" >nul 2>&1
echo   done
echo.

echo [4/4] 启动 App ...
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>&1
echo.

echo ============================================================
echo   现在请在车机上操作（3 步）：
echo ------------------------------------------------------------
echo   1) 在 App 的「投屏引擎」里选 【媒体投影】（不是自动）
echo   2) 点【开始投屏】
echo   3) 等 10~15 秒
echo.
echo   注意：adb 模式下投影通道开不了，所以【不会有画面】，
echo         这是正常的。我们这一步只看后端有没有拿到帧。
echo ============================================================
echo.
pause

echo.
echo 采集 App 诊断日志 ...
echo %PWD_TXT%| %ADB% shell "cat %LOGPATH%" 2>nul > "%OUT%\diag_live.txt"
if exist "%OUT%\diag_live.txt" (echo   已保存: %OUT%\diag_live.txt) else (echo   !! 没取到日志)
echo.

echo ---- 关键行（帧检测 / 媒体投影 / 异常）----
findstr /i "帧检测 媒体投影 MediaProjection ImageReader 异常 失败 错误 权限" "%OUT%\diag_live.txt"
echo -----------------------------------------
echo.

echo ============================================================
echo   怎么判断结果
echo ============================================================
echo   [可用] 日志里出现:
echo            [帧检测] ... 判定=画面源=有内容(非黑，截屏正常)
echo          => MediaProjection 能用！四样(priv-app/白名单/init.rc/重启)全可去掉。
echo.
echo   [不可用] 日志里出现:
echo            [帧检测] ... 判定=画面源=纯黑(...)
echo          或  媒体投影启动失败 / createVirtualDisplay 返回 null
echo          => 与 screenrecord 的结果矛盾，把完整日志发我深挖。
echo.
echo   [没跑到取帧] 只有 "媒体投影启动..." 没有 [帧检测]
echo          => 可能还没等到帧，或授权没生效；把完整日志发我。
echo.
echo   完整日志: %OUT%\diag_live.txt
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
echo     4) 然后执行：
echo          appops set %PKG% PROJECT_MEDIA allow
echo          am start -n %PKG%/.MainActivity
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
