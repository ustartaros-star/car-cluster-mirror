# 竞品分析：UNIV ADB Manager vs ClusterMirror

- 分析日期：2026-10-15
- 分析对象：`app-debug-memopt.apk`（微信收到的文件）
- **性质说明**：本文档是对另一个 App 的**技术架构对比分析**（基于包信息、清单、资源与 dex 字符串的静态观察），
  用于学习其思路、改进本项目；**不含任何反编译源码**，也不建议直接复制其代码。
  本项目仍是私有仓库；如将来开源，本文档应一并评估是否保留。

---

## 1. 对方是什么

| 项 | 值 |
|---|---|
| 包名 | `com.univ.adbmanager` |
| 应用名 | UNIV ADB Manager |
| 版本 | versionCode 1 / versionName 1.0 |
| 构建 | **debug 构建**（文件名带 `-memopt`，疑似"内存优化"实验版） |
| git 提交 | `05b2e96`（`git.properties` 残留） |
| 体积 | 13.6 MB / 962 个文件 |
| SDK | minSdk 26 / targetSdk 34 / compileSdk 34 |
| 语言 | Kotlin（含协程、大量 `$i$a$-...` 内联类名） |
| 主组件 | 只有 `MainActivity` + `KeepAliveService`（其余是 androidx） |

**体积为什么这么大**：7 个 dex + 一堆 native 库，因为**它把整个 ADB 协议栈打包进了 App**。
`libadb.so` 直接链接 `libprotobuf.so` / `libabsl_*.so`（这些是 AOSP `packages/modules/adb` 的依赖），
说明 `libadb.so` 是从 **AOSP 的 adb 源码编译出来的库**。

---

## 2. 它的核心资产（apk 内打包的东西）

| 文件 | 大小 | 作用 |
|---|---|---|
| `lib/arm64-v8a/libadb.so` | — | **内置 ADB 客户端**（App 自己能连 adbd 发命令） |
| `assets/scrcpy-server` | 734 KB | **scrcpy 的服务端**（H.264 采集链路） |
| `assets/capdaemon.dex` | 16 KB | **自研采集守护进程**（包名 `com.univ.capdaemon`） |
| `assets/aapt` | 1.3 MB | 解析 APK 用 |
| `assets/extra_libs/*` | — | expat / png / z |

推送目标目录：`/data/local/tmp/`

> 这些信息来自 dex 字符串：`/data/local/tmp/capdaemon.dex`、`/data/local/tmp/scrcpy-server`、
> `/data/local/tmp/aapt`、`/data/local/tmp/capdaemon.log`、`/data/local/tmp/capdaemon.pid`

---

## 3. 它的采集方式（关键）

### 3.1 `capdaemon.dex` —— 和我们的技术同源

它是被 `app_process` 拉起来的一个独立 Java 进程，内部逻辑（按字符串还原）：

```
step1: Class.forName("android.view.SurfaceControl")
  ↓
findScreenshot / SurfaceControl.screenshot   ← 反射调用，和我们完全一样
  ↓
缩放 scale= + JPEG 压缩 jpeg= quality= (预设 JPEG50 / JPEG60 / JPEG75 / JPEG90)
  ↓
按 maxFps= 节流输出
  ↓
日志写 /data/local/tmp/capdaemon.log，pid 写 /data/local/tmp/capdaemon.pid
```

还有 `ImageScanner` / `LocalImage` / `univ_diag_dash.png` / `univ_diag.png` 等诊断落盘。

### 3.2 另外两条备选后端

- **scrcpy-server**（`ScrcpyMirror` 日志标签）：H.264 硬件编码链路。
  App 侧配套有 `AnnexBAuFramer`（Annex-B 访问单元切分）+ `YuvToBitmap`（解码后转 Bitmap）。
- **screenrecord**：字符串里出现 `[screenrecord-err]`，说明它也探测该系统二进制。

三套后端并存 → 说明作者在车上试过多条路，最后**以 `capdaemon` 为主、其余兜底**。

---

## 4. 它的上屏方式（和我们几乎一样）

```
com/univ/adbmanager/mirror/DashboardDisplayManager.kt   ← 找仪表盘屏
        （字符串：android.hardware.display.category.PRESENTATION）
com/univ/adbmanager/mirror/DashboardMirrorPresentation.kt ← Presentation 上屏
com/univ/adbmanager/mirror/ImageMirrorView                 ← 承载画面的 View
com/univ/adbmanager/mirror/InCallClusterBridge.kt          ← 仪表投影激活
```

**特别注意**：它的 `InCallClusterBridge` 里的标识符是

```
com.incall.double.INTERACTIVE_SERVICE
com.incall.interactive.service.DoubleInteractiveService
com.incall.serversdk.interactive.IDouInteractiveManager
```

**和我们项目 `InCallClusterBridge.java` 里的完全一致** —— 同源（都出自 UNI-V 飞屏那套协议）。

---

## 5. 逐项对比

| 维度 | 我们的 ClusterMirror | UNIV ADB Manager |
|---|---|---|
| **需要 root** | ✅ 是（init.rc 以 root 启动守护进程） | ❌ **不需要** |
| **需要 priv-app** | ✅ 是（引擎A 要 `CAPTURE_VIDEO_OUTPUT`） | ❌ **不需要** |
| **改 /system** | ✅ 是（priv-app APK + 白名单 XML + `init.aee.rc`） | ❌ **不改**（全在 `/data/local/tmp`） |
| **需要重启车机** | ✅ 是 | ❌ 不需要 |
| **声明的高危权限** | `CAPTURE_VIDEO_OUTPUT`（+T2 的 `CAPTURE_SECURE_VIDEO_OUTPUT`） | **一个都没有**（只要 INTERNET / 存储 / 前台服务 / 悬浮窗） |
| **采集进程身份** | root（uid 0，init 拉起） | **shell（uid 2000，ADB 拉起）** |
| **采集实现** | `SurfaceControl.screenshot` 反射 | **同样是 `SurfaceControl.screenshot` 反射** |
| **传输格式** | **RGBA 裸帧，5.27 MiB/帧** | **JPEG（缩放 + 质量可调，4 档预设）**；备选 H.264 |
| **传输通道** | 本地 TCP 24680（自定义 CMFR/HVCC 协议） | ADB 通道 + 应用侧解码（`org.jcodec` 解 JPEG） |
| **上屏** | Presentation + 普通 View + Canvas | **同样 Presentation**（`DashboardMirrorPresentation`） |
| **仪表激活** | `InCallClusterBridge`（`com.incall.*`） | **同名同标识符，同源** |
| **开机自启** | init.rc 服务 + BootReceiver | `KeepAliveService` |
| **解除限制的辅助手段** | 无 | 会去拉起第三方 App：`am start -n rikka.appops/.main.MainActivity`（AppOps）、`com.pyler.ktmaster` |

---

## 6. 三个最重要的结论

### 6.1 「必须有 root」这个前提，被它推翻了

它证明了：**`shell` 身份就能用 `SurfaceControl.screenshot` 抓到这块被 FLAG_SECURE 标记的屏幕。**

这一点其实和之前的实测吻合 —— `adb shell screencap` 也是 shell 身份，照样出图。
我们当初得出"必须 root"，是因为**守护进程以 App 自己的 uid 运行**；
换成 **shell uid（由 adbd 拉起）就绕开了**。

也就是说：**priv-app + 白名单 + init.aee.rc + 重启这一整套，理论上都可以不要。**

### 6.2 它的传输格式，直接对应你说的"慢几百毫秒 + CPU 高"

我们现在每帧搬 **5.27 MiB 裸 RGBA**；它每帧是**缩放后的 JPEG**（有 `JPEG50/60/75/90` 四档质量预设）。

JPEG 在"缩放 50% + 质量 75"下典型只有 **30~120 KB/帧** —— 比裸帧小 **1~2 个数量级**。
这基本就是"每帧被搬 5 遍、700 MB/s 内存带宽"那套问题的**现成解药**。

而且：**这个改动不需要动架构**。守护进程里把 `Bitmap` 编码成 JPEG 再发，App 侧解 JPEG 即可。

### 6.3 但它有一个前提依赖，可能和我们的约束冲突

它需要**连得上车机的 adbd**（字符串里有 **`5555`**，即 ADB over TCP）。

- 好处：不用 root、不用改系统；
- 代价：**必须先能 adb 连上**（要么车机工程模式里开了"网络 adb"，要么先用电脑 `adb tcpip 5555` 打开）。
- **风险点**：你说过"投屏只能在 U 盘模式下进行，而 U 盘模式下没有 adb"。
  如果 U 盘模式下 adbd 也断，那这条路线就**没法在 U 盘模式下重新拉起守护进程** ——
  除非守护进程一旦拉起就一直存活（它写了 `capdaemon.pid`，看起来就是为此设计的）。
  **这一点必须实测才能确认。**

---

## 7. 建议的动作

### 建议 1（最快、最省事）：先把它装到车上实测一次

它能开箱即用，**比我们自己改代码验证快得多**。装上后重点观察：

1. 它在你们车上**到底能不能出画面**（这是"shell 路线是否可行"的直接答案）；
2. **延迟和流畅度**对比我们的版本（JPEG 路线的实际观感）；
3. 它是否**需要先 adb tcpip** 才能工作；
4. 拉起守护进程后，**切到 U 盘模式还能不能继续投**（对应 6.3 的风险点）；
5. `adb shell cat /data/local/tmp/capdaemon.log` 看它实际用的 scale/quality/maxFps。

这五条信息，比我们做任何推断都值钱。

### 建议 2（不管实测结果如何，都该做）：把传输改成 JPEG

收益大、风险低、不动架构。具体：
- 守护进程侧：`SurfaceControl.screenshot` 拿到的 Bitmap 先 `createScaledBitmap`，再 `compress(JPEG, quality)`
- `quality` / `scale` / `maxFps` 做成可配置（守护进程启动参数已有先例）
- App 侧：`BitmapFactory.decodeByteArray` 解 JPEG
- 帧协议 `CMFR` 增加一个"格式"字段区分 RGBA / JPEG，便于回退

### 建议 3（依赖实测结论）：评估"去 root"路线

若 6.3 的风险点能解决（守护进程可常驻），那么可以考虑把守护进程的启动方式
从 "init.rc + root" 换成 "ADB 拉起 + shell"：

- 去掉：priv-app 安装、白名单 XML、init.aee.rc 注入、重启要求
- 保留：`SurfaceControl.screenshot` 反射 + 上屏链路
- 新增依赖：能连到 adbd（这是关键权衡）

---

## 8. 待确认的疑点（记录，未验证）

1. 它是怎么**开启/获得 adbd TCP 访问**的？需要用户手动开，还是车机工程模式里本就有？
2. `capdaemon` 进程在 **adb 断开后是否存活**？（决定 U 盘模式可行性）
3. `org.jcodec` 是否用于 JPEG 解码（纯 Java 解码 JPEG 会比 `BitmapFactory` 慢，需注意）
4. 它拉起 `rikka.appops` / `com.pyler.ktmaster` 是**必需**还是可选辅助？
5. 它的 JPEG 实际参数与帧率 —— 需要上车看 `capdaemon.log`。

---

*本文档只做架构层面的对比，不包含对方任何代码。*
