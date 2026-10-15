# 仪表盘投屏助手（ClusterMirror）

把**车机中控屏上当前打开的任意 App**（高德、视频、桌面等）整屏镜像到**仪表盘辅助屏**。

> **实测车型：长安 UNI-V 2022款 尊贵版**（飞鱼 OS / Android 9）。
> **其它车型一律未做测试** —— 系统服务、仪表投影握手协议、屏幕拓扑可能不同，
> 可能完全用不了，也可能导致车机异常，请勿盲目套用。
> 详见根目录 [README.md](../README.md) 与 [DISCLAIMER.md](../DISCLAIMER.md)。

适用于已 root、可用 adb 安装任意软件的同型车机。

## 核心机制（参照两个已实测可用的参考 App）

- **投到仪表盘的方式**：参考 AMap Companion 与 DiPlay“长安飞屏版”的做法——
  用 `DisplayManager` 找到仪表盘辅助屏（PRESENTATION 类别的非主屏）→ `createDisplayContext()` 取得该屏上下文 →
  **在其上显示一个 Presentation（display 上的正式应用窗口层）**，内含一个**普通 View（MirrorFrameView，onDraw 里 Canvas 绘制主屏帧）**承载镜像画面。
  关键：UNI-V 仪表盘是 HDMI 管线转发，**只转发“普通 View 的窗口显示列表”，不转发悬浮窗 overlay 层、也不可靠地转发 TextureView/SurfaceView 的独立 Surface 层**。
  （实测：占位 TextView 能上屏、TextureView 渲染的帧不上屏；故改用普通 View 绘制，走与占位文字完全相同的窗口路径。）
  因此必须用 Presentation，且画面承载必须用普通 View，不能用 `TYPE_APPLICATION_OVERLAY` 悬浮窗或 TextureView。
- **画面来源（两种引擎）**：
  - **引擎A · 直连镜像（非截屏、低延迟，推荐）**：`DisplayManager.createVirtualDisplay(…, VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, 仪表盘Surface)`。
    由系统合成器直接把主屏镜像进仪表盘 Surface，**不做逐帧截屏、无 MediaProjection 授权、延迟最低**。
    需要 `CAPTURE_VIDEO_OUTPUT` 权限（signature|privileged），因此须以 **priv-app** 安装（root + adb）。
  - **引擎B · 媒体投影（兜底）**：MediaProjection 授权后写入同一仪表盘 Surface。普通安装即可用，延迟略高。
- **仪表投影激活（v1.10 起无条件执行）**：点“开始投屏”时**先无条件**对 `com.incall.interactive` 发
  `InCallClusterBridge.openProjection()` 激活序列（移植自 UNI-V 官方飞屏盒子的完整协议），再建窗口。
  实车已验证：UNI-V 上仪表盘 display 在激活前就注册，找到 display ≠ 投影源已切换，所以激活必须无条件先发。

## 双引擎与自动降级

| 引擎 | 说明 | 安装方式 | 延迟 |
|---|---|---|---|
| 直连镜像 | 合成器直接镜像主屏，非截屏 | 必须 priv-app | 低 |
| 媒体投影 | MediaProjection 截屏投屏 | 普通安装 | 略高 |

App 默认“自动”：装成 priv-app 就走引擎A；否则走引擎B；引擎A因权限失败会自动降级到引擎B。
主界面可手动指定引擎。

## 仪表投影激活（v1.5 新增，重要）

长安飞鱼 OS 上，**仪表盘辅助屏(display)不是一直存在的**——通常要车机自带高德运行、
或系统级“三指飞屏”开启后它才注册。因此 v1.5 起，点“开始投屏”时：

1. 先直接找仪表盘屏；**找到就直接投**（若你之前开过飞屏/高德，无需任何激活）；
2. **找不到** → 自动对 `com.incall.interactive` 系统服务做“开启仪表投影”握手
   （`InCallClusterBridge`，移植自 UNI-V 官方飞屏盒子的完整协议：10019/10116/10117 广播
   序列 + CarProperty 反射 + IDouInteractiveManager Binder 事务），并轮询等待 display 注册；
3. 激活后仍未找到 → 提示“已尝试激活仪表投影”，此时建议手动三指飞屏一次或先启动一次车机高德，
   再点开始。

> 广播部分普通应用即可发送；CarProperty / Binder 事务部分可能需要系统签名，
> 若车机拒绝会仅记日志，不影响主流程（激活不成功就提示，不会卡死）。

## v1.13：画面源修复 + 自动写日志（重要更新）

**症状定案**：v1.12 实测仪表盘显示了 App 的诊断占位文字 —— 证明 Presentation + incall 投影通道已通，
黑屏 = 画面源没写进 TextureView。日志确认 MediaProjection 虚拟显示创建成功(state ON)，
但 Android 9 车机上虚拟显示直接输出到 TextureView 的 SurfaceTexture(GPU consumer) **不渲染**。

**v1.13 修复**：画面源改用 **MediaProjection → VirtualDisplay → ImageReader(RGBA) → Canvas 画到 TextureView**。
这是业界验证可行的截屏上屏链路，能可靠显示到仪表盘（约 30fps，已限帧率防卡死）。画面调整(缩放/平移)仍有效。

**日志自动写**：不再等点"导出日志"按钮。Service 启动后每 30s 自动把内存日志刷到
`/data/data/com.driver.clustermirror/files/diagnostic-reports/clustermirror_diag_live.txt`（固定名覆盖，不堆积）；
点"导出日志"仍生成带时间戳的归档份（保留最新 8 份）。内存缓冲限 600 行、单份上限 200KB，不会无限增长。

**拿到日志**（上车后随时可看，不用点导出）：
```bat
adb shell su -c "cat /data/data/com.driver.clustermirror/files/diagnostic-reports/clustermirror_diag_live.txt"
```
（root 密码 `adb36987`。文件固定名覆盖写，直接 cat 即最新。）

若想看是否已写入：`adb shell su -c "ls -la /data/data/com.driver.clustermirror/files/diagnostic-reports/"`

## 环境要求（构建）

- Android Studio 已装，且本机 `C:\Android\Sdk` 有 SDK（android-36）、NDK（本项目未用 NDK，纯 Java）。
- JDK 17/21。Gradle 用本机已缓存的 9.5.0（wrapper 会自动定位）。

## 构建

```bat
cd ClusterMirror
gradlew.bat assembleDebug
```

产物：`app\build\outputs\apk\debug\app-debug.apk`

## 安装

### 方式一：普通安装（推荐，v1.6 主路径，走媒体投影截屏）

直接 `adb install app-debug.apk` 或用 Android Studio Run 即可，无需 root、无需动系统目录。
首次点“开始投屏”会弹系统授权框，点允许即开始投屏。

> 说明：普通安装没有 `CAPTURE_VIDEO_OUTPUT` 权限，投屏走**媒体投影（截屏）**引擎，
> 镜像分辨率已按仪表盘尺寸封顶（长边 ≤1920），正常使用流畅、不会卡死。
> App 已自动把“直连镜像”在无权限时改走媒体投影，无需手动干预。
>
> **可选：免 MediaProjection 授权弹窗（root 车机）**——执行一次即可让授权框永久不再弹出：
> ```
> adb shell appops set com.driver.clustermirror PROJECT_MEDIA allow
> ```

### 方式二：priv-app（可选，走引擎A 非截屏低延迟，需 root）

只有在你想追求“非截屏、更低延迟”时才需要：

1. 用 USB 连接车机/盒子，确保 adb 可识别（`adb devices`）。
2. 双击 `install_privapp.bat`（或命令行执行）。
   - 脚本内置了 **adb root 密码 `adb36987`**（可在脚本顶部 `ROOT_PWD` 修改），
     通过 `su + 密码` 的方式以 root 操作：推 APK 到 `/system/priv-app/ClusterMirror/`、
     写权限白名单 `/system/etc/permissions/privapp-permissions-clustermirror.xml`，然后重启车机。
3. 重启后打开 App，诊断区应显示 **“直连镜像权限：已授予(priv-app)”**。
4. 点“开始投屏”即可（无需再弹授权框，走直连镜像引擎A）。

## 使用

1. 选择引擎（默认“自动”）。
2. 点“开始投屏”——找不到仪表盘屏时会自动激活仪表投影（见上文），激活后中控当前画面实时出现在仪表盘。
3. “停止投屏”或下拉通知栏停止。

> 说明：v1.11 起仪表盘画面改用 **Presentation（应用窗口层）** 显示，不再需要悬浮窗权限；
> UNI-V 仪表盘是 HDMI 管线转发，只转发应用窗口层、不转发 overlay 层（这就是此前用悬浮窗导致“App 显示成功、仪表盘却显示高德”的根因）。

### 画面调整（v1.7）

投屏时拖动主界面的“画面调整”滑条，可实时调整仪表盘上镜像画面的**大小与位置**：

- **缩放**：相对“铺满”基准的倍率（50%～200%，100% 为按仪表盘比例完整铺满居中）。
- **水平偏移 / 垂直偏移**：左右 / 上下平移画面（相对视口尺寸的比例）。
- **复位画面**：一键恢复默认（铺满居中）。
- 调整参数会自动保存，下次投屏沿用。

### 导出日志（诊断，v1.7）

主界面“导出日志”按钮会生成一份诊断报告（设备/系统/权限/引擎/画面调整参数 + 最近 600 条运行日志）：

- **Android 10+**：写入公共目录 `下载/ClusterMirror/`。
- **Android 9（本车机）**：主写内部私有目录
  `/data/data/com.driver.clustermirror/files/diagnostic-reports/`（与 DiPlay 一致，root 车机 adb 可直接查看），
  同时写外部 `/sdcard/Android/data/com.driver.clustermirror/files/diagnostic-reports/` 备份一份。界面会显示内部路径，
  用 adb 拉取即可：
  ```bat
  adb shell ls /data/data/com.driver.clustermirror/files/diagnostic-reports/
  adb pull /data/data/com.driver.clustermirror/files/diagnostic-reports/ <本地目录>
  ```
  把这份 txt 发我即可做问题分析（黑屏/找不到屏/卡顿/引擎异常等）。

## 诊断区

主界面底部会列出：检测到的所有屏幕、仪表盘候选、直连镜像权限是否授予、系统指纹。
若“未检测到辅助屏”，请确认车机确实把仪表盘作为第二块安卓显示（UNI-V 已确认可以）。

## 工程结构

```
ClusterMirror/
├─ app/src/main/java/com/driver/clustermirror/
│  ├─ MainActivity.java           控制面板（引擎选择/权限/启停/诊断）
│  ├─ MirrorService.java          前台服务（双引擎投屏核心 + 仪表投影激活轮询 + 画面变换）
│  ├─ InCallClusterBridge.java    长安仪表投影激活桥（incall 握手协议，v1.5 新增）
│  ├─ DiagnosticLog.java          内存环形日志缓冲（v1.7 新增）
│  ├─ DiagnosticExportStore.java  诊断报告导出（MediaStore/私有目录，v1.7 新增）
│  ├─ DisplayHelper.java          仪表盘屏幕与前台应用探测
│  ├─ AppPrefs.java               偏好与权限判定
│  └─ BootReceiver.java           开机自启
├─ app/src/main/res/              界面与图标
├─ install_privapp.bat            priv-app 安装脚本(root+adb)
└─ README.md
```

## 版本记录

- v1.37-only-ok（当前）：**界面只保留实测可用的方案**。versionCode 29。
  - 依据本轮实车实测：
    | 界面选项 | 实测 | 处置 |
    |---|---|---|
    | 自动（优先直连镜像） | ✅ 出图 | 保留（内部走 root 守护进程 socket） |
    | Root 帧流 | ✅ 出图 | 保留（与「自动」是同一段代码） |
    | 直连镜像 | ❌ 黑屏（虚拟显示帧全 0 零填充） | 从界面移除 |
    | 媒体投影 | ❌ 黑屏（同上） | 从界面移除 |
    | Root 截屏 | ❌ 只有占位文字（App 无权执行 `/system/xbin/su`，`error=13`） | 从界面移除 |
  - `activity_main.xml`：`engineGroup` 加 `android:visibility="gone"`；
    新增 `engineFixed` 一行「投屏（root 守护进程 · 已自动选择）」；`label_engine` 改为「投屏方式」。
  - `MainActivity`：启动时强制 `AppPrefs.setEngine(this, "auto")`，移除引擎切换监听。
    **底层引擎代码与降级链（socket→root_stream→root_capture→direct）完整保留**，
    将来若换车/换 ROM 需要用，把布局里的 `visibility` 去掉即可恢复选择器。
  - `engine_root_socket` 文案改为「投屏中（root 守护进程）」。

- v1.36-vprobe：**虚拟显示「纯黑」成因取证**。versionCode 28。
  - 背景：实车干净 logcat 证明 **直连镜像（AUTO_MIRROR 虚拟显示）与媒体投影拿到的帧都是纯黑**
    （`平均亮度=0 黑色占比=100%`），而真机上只有 **自动 / root帧流 / root截屏** 能出图
    —— 这三个都不是虚拟显示，走 `SurfaceControl.screenshot` 反射。故虚拟显示路径需判定存废。
  - 新增 **`VirtualDisplayProbe.java`（独立探针）**：App 内一键跑 **5 种 flag 组合**
    （`AUTO_MIRROR` / `PUBLIC+AUTO_MIRROR` / `SECURE+AUTO_MIRROR` / `PUBLIC+SECURE+AUTO_MIRROR` /
    `OWN_CONTENT_ONLY` 对照），各存一帧 PNG + 像素统计 + 判定，输出 `vprobe_report.txt` 与 `[VDP]` 日志。
    对照变体用于区分"收帧链路坏了"与"本车不给镜像源"。PNG 落盘强制不透明，便于肉眼核查。
  - `MirrorService` 新增 **`computeRawAlphaStats()`**：在**强制 alpha=255 之前**统计原始分布，
    新增日志行 `[CHK] 原始alpha alpha0=x% alphaFF=y% 首像素=0x........ 尺寸=WxH`；
    `analyzeFrameContent()` 判定细分为「整块缓冲全0（从未合成）」/「alpha不透明（合成过被抹黑）」/「疑似无内容」。
  - 新增 `dumpVirtualFrame()`：首帧与第 60 帧落盘 `virt_<engine>_f<seq>.png`。
  - 新增日志标记 `[VDP]`（虚拟显示取证），`DiagnosticLog.isKeyLine()` 识别并立即刷盘。
  - 结论备忘：`CAPTURE_SECURE_VIDEO_OUTPUT` 的 protectionLevel **只有 `signature`**，
    必须平台签名，debug 签名永远拿不到 → 「安全虚拟显示」这条路正式出局。

- v1.35-logfix：**日志取证能力修复 + 帧率探针 + 无帧看门狗**。versionCode 27。
  - **修"实车取不到日志"的三个根因**：① App 侧日志刷盘周期 30s → **5s**，并新增"关键行立即刷盘"；
    ② 关键日志标记改成 **ASCII**（`[ENG]`/`[CHK]`/`[FPS]`/`[T2]`/`[ERR]`）——
    原先用中文标记，`adb logcat` 是 UTF-8 而批处理控制台是 GBK，`findstr` 中文永远匹配不到；
    ③ 脚本取日志时序从"投屏前"改成"投屏后"。
  - 新增**通用无帧看门狗** `armNoFrameWatchdog()`：虚拟显示启动后 8 秒内若一次帧回调都没有，
    明确落一条 `[T2] ❌ ...无任何帧回调` —— 用于把"虚拟显示没输出"与"有帧但画面黑"彻底分开
    （此前两者在日志里长得一样，只能靠猜）。
  - 新增**帧率探针**：`MirrorFrameView` 统计「送帧 fps」与「上屏 fps」，每 3 秒输出一行 `[FPS]`，
    用于量化"跟手性"而不是靠感觉；两者差值可定位瓶颈在采集侧还是绘制侧。
  - 修正误导文案：原先把任何引擎的首帧/检测日志都写成"普通 AUTO_MIRROR"；
    新增 `virtualDisplayModeName()` / `engineDisplayName()`，日志里现在能看出到底是哪个引擎。
  - T2 文案改成「【安全虚拟显示实验】」，避免与"投屏失败"混淆。
- v1.34-jpeg：修复 `SurfaceControl.screenshot` 返回 `Config#HARDWARE` 位图导致的崩溃
  （不支持 `getPixel`/`copyPixelsToBuffer`/`compress`，必须先 `copy(ARGB_8888)`）；
  每帧独立 try/catch，单帧异常不再打断整条流；守护进程日志落盘改 GBK。versionCode 26。
- v1.33-jpeg：传输改 JPEG（守护进程侧压缩 + App 侧 `inBitmap` 复用）、静止帧跳过、参数可调。
- v1.32-t2：T2 测试版 —— 安全虚拟显示（`VIRTUAL_DISPLAY_FLAG_SECURE`）优先 + 5 秒无帧自动回退
  + 结果自报三通道（仪表盘占位文字 / 状态广播 / 落盘 `t2_result.txt`）。
- v1.11：**根因修复——仪表盘画面改用 Presentation（应用窗口层）而非悬浮窗**。
  实车确认：UNI-V 仪表盘是 HDMI 管线转发，只转发应用窗口层内容、不转发 overlay 层——
  此前 TYPE_APPLICATION_OVERLAY 悬浮窗导致“App 显示正在投屏、物理仪表盘却显示车载高德”（投影源是高德、镜像窗口没上屏）。
  改为 Presentation（与 DiPlay ClusterMapPresentation 同机制）后镜像窗口进入应用窗口层，HDMI 管线可正常转发；
  同时移除对悬浮窗权限的依赖（Service 与 MainActivity 均不再强制检查）。
  新增 `ClusterMirrorPresentation.java`；versionCode 3 / versionName 1.11。
- v1.10：修复致命逻辑——开始投屏时**无条件先发 incall 投影激活序列**（异步、不阻塞建窗），
  不再拿"能否找到仪表盘 display"当激活条件（UNI-V 上 display 在激活前即已注册，找到它不代表投影源已切换，
  原逻辑会导致 App 显示成功但物理仪表盘黑屏）；激活等待窗口放宽到 8×1000ms；README 笔误修正 + appops 免弹窗说明。
- v1.9：第二轮复查加固——状态广播接收器显式声明 `RECEIVER_NOT_EXPORTED`（Android 13+ 兼容，避免自定义广播注册抛 SecurityException）。
- v1.8：全面代码复查后的健壮性修复——
  修复"找不到仪表盘屏时 UI 层直接拦截，导致 incall 激活逻辑根本不执行"的致命问题；
  修复重复点击开始可能触发 startForeground ANR 崩溃；修复画面调整初始不生效（等布局后再应用）；
  去掉画面调整的高频日志刷屏；incall 服务解绑防泄漏；createDisplayContext 失败不再兜底到主屏（防止画面叠到中控干扰其它投屏应用）；
  FGS type 兼容 Android 10+；版本号升级（versionCode 2）。
- v1.7：+ 仪表盘画面调整（缩放/水平/垂直偏移/复位，投屏中实时生效并保存）；
  + 日志诊断与导出（内存环形日志 + MediaStore/私有目录报告，参照 DiPlay）。
- v1.6：以普通安装为主路径（无需 root/priv-app）——无直连权限时自动改走媒体投影截屏，
  诊断与提示文案同步更新；保留 priv-app 直连镜像为可选的更低延迟性能方案。
- v1.5：+ 仪表投影自动激活（InCallClusterBridge 完整握手）；+ 画面控件改 TextureView（支持缩放/平移）；
  修复引擎A 在低版本(API<36)车机上签名不兼容必挂/静默降级成截屏的问题；修复服务被杀后重启空指针问题。
- v1.0~v1.3：初版 → 防卡死（镜像分辨率封顶 1920）→ 可选投屏目标/去前台查询 → 一键整屏镜像（最简形态）。

## 局限说明（如实告知）

- 直连镜像（引擎A）与媒体投影（引擎B）都会在投 DRM 保护画面（如个别视频App）时显示黑屏，属系统安全限制。
- 整屏镜像的是车机主屏的合成输出；若车机本身把仪表盘分给系统级导航，二者会叠加，属预期。
- 若你的车机厂商固件把 `CAPTURE_VIDEO_OUTPUT` 改为仅平台签名可用，则引擎A需平台签名，此时用引擎B。

### 已实测澄清的两条（2026-10-15）

- **本车主屏并非"整屏 FLAG_SECURE 不可抓"**。此前"`FLAG_SECURE` 导致虚拟显示只能拿到黑帧"的结论**不成立**：
  ① `screenrecord`（同属"非安全虚拟显示"）能解出真实的工程模式界面（平均亮度 138、极暗像素 0%）；
  ② 「直连镜像」（`createVirtualDisplay(AUTO_MIRROR)`）实车**出图**。
  → 结论：**普通 `AUTO_MIRROR` 虚拟显示在本车可用**，`FLAG_SECURE` 那条路（T2 实验）反而是不通的。
- **`CAPTURE_VIDEO_OUTPUT`（`signature|privileged`）不需要平台签名**：
  本工程 APK 用 debug 签名，装在 `/system/priv-app/` 下即被授予，实车出图可证。
  这是 `privileged` 那一半生效；本车 `ro.control_privapp_permissions = log`（不强制），**也不需要白名单 XML**。
