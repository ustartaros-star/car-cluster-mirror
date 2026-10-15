@echo off
chcp 936 >nul
setlocal
title ClusterMirror - 一键安装（仪表盘投屏RS）
set "CMVER=v3"

rem ============================================================
rem  双击本文件即可，全程无需手输密码（自动模式）。
rem
rem  原理（与第三方工具箱同款）：
rem    1) adb root      -^> adbd 以 root 身份重启，之后 adb shell 直接是 #
rem    2) adb remount   -^> 直接可写 /system
rem    3) echo 口令^|adb shell "命令"  -> 把校验口令用管道喂进去，非交互
rem
rem  若该车机被屏蔽了 adb root（提示 production builds / cannot run as root），
rem  会自动回退到【手动模式】（打开终端，你手输两遍密码）。
rem
rem  用法：install.bat                          （默认 v1.37）
rem        install.bat "D:\某个\其它版本.apk"    （直接指定 APK，跳过选择）
rem ============================================================

set "DEPLOY=%~dp0"
set "PROJ=%~dp0.."
rem APK 目录：优先项目结构，找不到就回退到本脚本所在目录（放到哪都能跑）
set "APKDIR=%PROJ%\ClusterMirror"
if not exist "%APKDIR%" set "APKDIR=%~dp0"
set "DEFAPK=%APKDIR%\ClusterMirror-v1.37-only-ok.apk"
set "SH=%DEPLOY%install_new_car.sh"
set "DIAG=%DEPLOY%diag_daemon.sh"
set "PWD_TXT=adb36987"
set "TMPF=%TEMP%\cm_install"

echo ============================================================
echo   ClusterMirror「仪表盘投屏RS」一键安装 %CMVER%
echo ============================================================
echo.

rem ---------- 1. adb ----------
where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

rem ---------- 2. 选 APK ----------
set "APK="
if not "%~1"=="" set "APK=%~1"
if defined APK goto HAVE_APK

echo 目录里的 APK（按文件名倒序）：
dir /b /o-n "%APKDIR%\*.apk" 2>nul
echo.
echo 直接回车 = 使用默认： %DEFAPK%
set /p APK=或粘贴其它 APK 的完整路径后回车：
if not defined APK set "APK=%DEFAPK%"

:HAVE_APK
echo.
if not exist "%APK%" goto NO_APK
if not exist "%SH%" goto NO_SH

rem ---------- 3. 选设备 ----------
set "ADB=adb"
set N=0
for /f "skip=1 tokens=1,2" %%a in ('adb devices') do if "%%b"=="device" set /a N+=1
if %N%==0 goto NO_DEV
if %N% GTR 1 (
  echo 检测到多台设备，请选一台：
  echo.
  adb devices
  echo.
  set /p SERIAL=输入要安装的序列号后回车：
)
if %N% GTR 1 set "ADB=adb -s %SERIAL%"

rem ---------- 4. 推送 ----------
echo.
echo [1/4] 目标设备：
%ADB% devices
echo.
echo [2/4] 推送文件到 /data/local/tmp ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
%ADB% push "%SH%" /data/local/tmp/install_new_car.sh
if errorlevel 1 goto PUSH_FAIL
if exist "%DIAG%" %ADB% push "%DIAG%" /data/local/tmp/diag_daemon.sh
echo.

rem ---------- 5. 尝试全自动模式 ----------
echo [3/4] 尝试【全自动】安装（免手输密码）...
echo.
%ADB% root > "%TMPF%\root.txt" 2>&1
type "%TMPF%\root.txt"
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul

echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root 权限（无需再手输 su 密码）
echo.

%ADB% remount
ping 127.0.0.1 -n 2 >nul
echo.
echo   ^>^> 开始执行安装脚本，输出较长，请耐心等待...
echo.
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/install_new_car.sh auto"
echo.
echo   ^>^> 安装脚本已执行完毕，车机将自动真重启。
echo.

rem ---------- 6. 等待重启 + 自动验证 ----------
echo [4/4] 等待车机重启并自动验证（最多约 3 分钟，请勿拔线）...
set /a T=0
:WAIT_BOOT
echo %PWD_TXT%| %ADB% shell "getprop sys.boot_completed" 2>nul > "%TMPF%\boot.txt"
findstr /c:"1" "%TMPF%\boot.txt" >nul && goto BOOTED
set /a T+=1
if %T% GEQ 18 goto AUTO_TIMEOUT
ping 127.0.0.1 -n 11 >nul
goto WAIT_BOOT

:BOOTED
ping 127.0.0.1 -n 6 >nul
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>nul > "%TMPF%\svc.txt"
echo   守护进程状态查询结果：
type "%TMPF%\svc.txt"
findstr /c:"running" "%TMPF%\svc.txt" >nul
if errorlevel 1 goto AUTO_WARN
echo.
echo ============================================================
echo   全自动安装完成！  init.svc.clustermirror = running
echo ============================================================
echo   接下来：断开数据线、切回 U 盘模式，打开「仪表盘投屏RS」点开始投屏。
echo.
pause
goto :EOF

:AUTO_WARN
echo.
echo ============================================================
echo   安装脚本跑完了，但守护进程暂未 running（有时刚开机要等几秒）。
echo   请稍等 10 秒后再跑一次诊断确认：
echo.
echo       诊断输出请发给开发者。
echo ============================================================
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/diag_daemon.sh" 2>nul
echo.
pause
goto :EOF

:AUTO_TIMEOUT
echo.
echo   等待超时（车机可能没重启成功，或重启很慢）。
echo   请确认车机屏幕是否已经亮起、数据线是否插好，然后跑诊断：
echo.
%ADB% wait-for-device >nul 2>nul
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/diag_daemon.sh" 2>nul
echo.
pause
goto :EOF

rem ============================================================
rem  手动模式（车机屏蔽了 adb root 时的回退方案）
rem ============================================================
:MANUAL
echo.
echo   [注意] 该车机不支持 adb root（或 root 未生效），回退到【手动模式】。
echo   下面进入车机终端，请手动完成这几步：
echo.
echo     1) 出现  please input verify password:   时输入： %PWD_TXT%
echo     2) 出现 $ 提示符后输入： su
echo     3) 再输入一次： %PWD_TXT%              直到提示符变成 #
echo     4) 粘贴这一行并回车（安装 + 自动重启）：
echo.
echo            sh /data/local/tmp/install_new_car.sh auto
echo.
echo     看到  "自检结果：通过 N 项，失败 0 项"  即成功。
echo     （脚本对"已装过该应用"的车也能直接跑：会自动备份旧文件后覆盖升级）
echo.
pause
%ADB% shell

echo.
echo ============================================================
echo   已退出车机终端。
echo   车机正在重启，等 1~2 分钟后重连，跑一次诊断确认：
echo.
echo     adb shell                            输入密码 %PWD_TXT%
echo     su                                   再输一次密码
echo     sh /data/local/tmp/diag_daemon.sh    查看状态
echo.
echo   期望看到： init.svc.clustermirror = [running]  且能看到 CaptureServer 进程
echo ============================================================
echo.
echo 是否尝试自动验证（车机登录要密码，可能无效；卡住请按 Ctrl+C）？
set /p V=输入 Y 尝试，其它键跳过：
if /i "%V%"=="Y" echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror; ps -A | grep CaptureServer"
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并把它加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_APK
echo [错误] 找不到 APK：%APK%
echo        用法：install.bat "D:\路径\xxx.apk"
pause
exit /b 1

:NO_SH
echo [错误] 找不到安装脚本：%SH%
echo        请确认 install.bat 与 install_new_car.sh 在同一个目录（deploy\）。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已授权的车机设备（adb devices 里没有 device 状态的行）。
echo        请确认：车机处于 adb 模式、数据线已连接、驱动正常。
pause
exit /b 1

:PUSH_FAIL
echo [错误] 文件推送失败。请确认车机连接正常、且 /data/local/tmp 可写。
pause
exit /b 1
