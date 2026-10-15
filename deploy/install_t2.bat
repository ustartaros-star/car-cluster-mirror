@echo off
chcp 936 >nul
setlocal
title ClusterMirror T2 测试版 - 一键安装（无守护进程 / 安全虚拟显示）

rem ============================================================
rem  T2 测试：验证 VIRTUAL_DISPLAY_FLAG_SECURE 能否承载 FLAG_SECURE 画面，
rem           从而彻底去掉 root 守护进程。
rem
rem  双击本文件即可，全程免手输密码（adb root + 管道喂口令）。
rem
rem  流程：检查 adb -^> 选 APK -^> 选设备 -^> 推送 -^> adb root/remount
rem        -^> 执行 install_t2.sh（装 priv-app + 白名单 + 移除守护进程 + 装数据区）
rem        -^> 等重启 -^> 【验证特权权限是否真的授予】-^> 启动 App
rem
rem  用法：install_t2.bat                         （默认 v1.32-t2）
rem        install_t2.bat "D:\某个\其它版本.apk"   （直接指定 APK）
rem ============================================================

set "DEPLOY=%~dp0"
set "PROJ=%~dp0.."
rem APK 目录：优先项目结构，找不到就回退到本脚本所在目录（放到哪都能跑）
set "APKDIR=%PROJ%\ClusterMirror"
if not exist "%APKDIR%" set "APKDIR=%~dp0"
set "DEFAPK=%APKDIR%\ClusterMirror-v1.32-t2.apk"
set "SH=%DEPLOY%install_t2.sh"
set "PWD_TXT=adb36987"
set "TMPF=%TEMP%\cm_t2"
set "PKG=com.driver.clustermirror.rs"
set "SECURE_OK="

echo ============================================================
echo   ClusterMirror T2 测试版一键安装
echo   （无守护进程 / 安全虚拟显示 FLAG_SECURE）
echo ============================================================
echo.

where adb >nul 2>nul
if errorlevel 1 goto NO_ADB
if not exist "%TMPF%" mkdir "%TMPF%" >nul 2>nul

rem ---------- 选 APK ----------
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

rem ---------- 选设备 ----------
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

rem ---------- 推送 ----------
echo.
echo [1/5] 目标设备：
%ADB% devices
echo.
echo [2/5] 推送文件到 /data/local/tmp ...
%ADB% push "%APK%" /data/local/tmp/ClusterMirrorRS.apk
if errorlevel 1 goto PUSH_FAIL
%ADB% push "%SH%" /data/local/tmp/install_t2.sh
if errorlevel 1 goto PUSH_FAIL
echo.

rem ---------- 拿 root ----------
echo [3/5] 获取 root 并执行安装脚本...
%ADB% root > "%TMPF%\root.txt" 2>&1
type "%TMPF%\root.txt"
%ADB% wait-for-device >nul 2>nul
ping 127.0.0.1 -n 3 >nul
echo %PWD_TXT%| %ADB% shell "id" 2>nul > "%TMPF%\id.txt"
type "%TMPF%\id.txt"
findstr /c:"uid=0" "%TMPF%\id.txt" >nul
if errorlevel 1 goto MANUAL
echo   [OK] 已获得 root
echo.
%ADB% remount
ping 127.0.0.1 -n 2 >nul
echo.
echo   ^>^> 执行安装脚本（输出较长，耐心等待）...
echo.
echo %PWD_TXT%| %ADB% shell "sh /data/local/tmp/install_t2.sh auto"
echo.
echo   ^>^> 车机将自动真重启。

rem ---------- 等重启 ----------
echo.
echo [4/5] 等待车机重启（最多约 3 分钟，请勿拔线）...
set /a T=0
:WAIT_BOOT
echo %PWD_TXT%| %ADB% shell "getprop sys.boot_completed" 2>nul > "%TMPF%\boot.txt"
findstr /c:"1" "%TMPF%\boot.txt" >nul && goto BOOTED
set /a T+=1
if %T% GEQ 18 goto AUTO_TIMEOUT
ping 127.0.0.1 -n 11 >nul
goto WAIT_BOOT

:BOOTED
ping 127.0.0.1 -n 8 >nul

rem ---------- 验证权限（T2 第一判据） ----------
echo.
echo [5/5] 验证特权权限是否真的授予（T2 成败第一判据）...
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\perm.txt"
echo.
echo ---- 权限授予状态 ----
findstr /i "CAPTURE_VIDEO_OUTPUT CAPTURE_SECURE_VIDEO_OUTPUT" "%TMPF%\perm.txt"
echo ----------------------
echo.
findstr /c:"CAPTURE_SECURE_VIDEO_OUTPUT: granted=true" "%TMPF%\perm.txt" >nul && set "SECURE_OK=1"

if defined SECURE_OK goto PERM_OK
echo ============================================================
echo   [X] CAPTURE_SECURE_VIDEO_OUTPUT 未授予！
echo ============================================================
echo   含义：这台车机的 ROM 不按 AOSP 的 Android 9 规则给 priv-app 授予该权限，
echo         因此「安全虚拟显示」这条路走不通 =^> T2 失败。
echo   （可先把上面的完整权限输出发我确认，再决定回滚。）
echo.
echo   回滚：重跑 deploy\install_new_car.sh 恢复守护进程方案。
echo.
pause
goto :EOF

:PERM_OK
echo ============================================================
echo   [OK] CAPTURE_SECURE_VIDEO_OUTPUT 已授予！
echo ============================================================
echo   重要：这已经证明本车 ROM 按 AOSP 的 Android 9 规则给了 priv-app 该特权权限，
echo         即「安全虚拟显示」这条路在权限层面是通的。剩下就看它能不能出画面。
echo.
echo   ------------------------------------------------------
echo   关于桌面图标：priv-app 的 APK 在本车桌面（白名单制）不会显示图标。
echo   可选：再装一份到数据区拿图标，但这【可能影响特权权限】，装完会重新校验。
echo   ------------------------------------------------------
set /p ICON=是否装到数据区拿图标？(Y=装一下试试 / 其他键=先不装，只走 am start)：
if /i not "%ICON%"=="Y" goto SKIP_ICON
echo.
echo   正在 pm install -r -d ...
echo %PWD_TXT%| %ADB% shell "pm install -r -d /data/local/tmp/ClusterMirrorRS.apk" 2>nul
ping 127.0.0.1 -n 4 >nul
echo %PWD_TXT%| %ADB% shell "dumpsys package %PKG%" 2>nul > "%TMPF%\perm2.txt"
echo.
echo   ---- 装完数据区后的权限复核 ----
findstr /i "CAPTURE_VIDEO_OUTPUT CAPTURE_SECURE_VIDEO_OUTPUT" "%TMPF%\perm2.txt"
findstr /c:"CAPTURE_SECURE_VIDEO_OUTPUT: granted=true" "%TMPF%\perm2.txt" >nul
if errorlevel 1 goto ICON_LOST
echo   [OK] 权限仍在 -^> 既有图标、又有特权权限，最理想。
goto SKIP_ICON

:ICON_LOST
echo   [!] 特权权限已丢失 -^> 说明"数据区覆盖安装"会顶掉特权身份。
echo      两个选择：
echo        A) 卸载数据区那份恢复权限： adb shell pm uninstall %PKG%  然后重启
echo        B) 不用图标，靠 App 的「开机自启」自动拉起（日常反而更省事）
echo      建议先选 A 把 T2 测完，图标的事等 T2 结论出来再定。

:SKIP_ICON
echo.
echo   ------------------------------------------------------
echo   下一步很关键：先启动 App，然后【车机切到 U 盘模式】去点开始投屏。
echo   [!] 本车投屏只能在 U 盘模式下进行，而 U 盘模式下【没有 adb】。
echo   ------------------------------------------------------
echo %PWD_TXT%| %ADB% shell "getprop init.svc.clustermirror" 2>nul > "%TMPF%\svc.txt"
echo   守护进程状态（应为空或 stopped，表示已无守护进程）：
type "%TMPF%\svc.txt"
echo.
echo   正在启动 App...
echo %PWD_TXT%| %ADB% shell "am start -n %PKG%/.MainActivity" 2>nul
echo.
echo ============================================================
echo   接下来在车机上操作（不需要电脑）：
echo ============================================================
echo    1) 确认 App 已打开。诊断区第一行应显示：
echo         【T2 测试结论】T2 前置通过：已持有 CAPTURE_SECURE_VIDEO_OUTPUT...
echo       并确认这一行：
echo         安全虚拟显示权限(CAPTURE_SECURE_VIDEO_OUTPUT)：已授予 [OK]
echo       若是「未授予 [X]」-^> 不用往下做了，直接把 App 界面截图发我。
echo.
echo    2) 拔掉数据线，把车机切到【U 盘模式】
echo.
echo    3) 打开「仪表盘投屏RS」，点【开始投屏】
echo.
echo    4) 等 5~10 秒，看仪表盘：
echo         - 出画面     -^> T2 成功
echo         - 还是占位文字 -^> 占位文字会直接写出结论（[OK]/[X] 开头），
echo                         App 状态栏也会同步显示同一句话
echo.
echo    5) 记下结论后，把车机切回【adb 模式】、插上数据线，
echo       双击 deploy\collect_t2_log.bat ---- 自动取回结果与完整日志。
echo.
echo   另外：结论已自动落盘，U 盘模式下可用车机文件管理器直接打开：
echo     /sdcard/Android/data/%PKG%/files/diagnostic-reports/t2_result.txt
echo.
pause
goto :EOF

rem ---------- 超时 ----------
:AUTO_TIMEOUT
echo.
echo   等待重启超时。请确认车机屏幕已亮、数据线插好，然后手动跑：
echo     adb shell  (输密码) -^> su (再输密码) -^> sh /data/local/tmp/diag_daemon.sh
echo.
pause
goto :EOF

rem ---------- 手动模式（adb root 不可用时）----------
:MANUAL
echo.
echo   [注意] 该车机不支持 adb root，回退手动模式。进入终端后请依次：
echo     1) please input verify password:  输入 %PWD_TXT%
echo     2) 提示符变 $ 后输入： su
echo     3) 再输入一次 %PWD_TXT% 直到变成 #
echo     4) 执行： sh /data/local/tmp/install_t2.sh auto
echo.
pause
%ADB% shell
echo.
pause
goto :EOF

:NO_ADB
echo [错误] 找不到 adb。请安装 platform-tools 并加入 PATH，然后重开窗口。
pause
exit /b 1

:NO_APK
echo [错误] 找不到 APK：%APK%
echo        用法：install_t2.bat "D:\路径\xxx.apk"
pause
exit /b 1

:NO_SH
echo [错误] 找不到安装脚本：%SH%
echo        请确认 install_t2.bat 与 install_t2.sh 都在 deploy\ 目录。
pause
exit /b 1

:NO_DEV
echo [错误] 没有检测到已授权的车机设备。
echo        请确认：车机处于 adb 模式、数据线已连接、驱动正常。
pause
exit /b 1

:PUSH_FAIL
echo [错误] 文件推送失败。请确认车机连接正常、/data/local/tmp 可写。
pause
exit /b 1
