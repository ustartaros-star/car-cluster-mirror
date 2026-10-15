# JPEG 传输改造与实车验证

- 日期：2026-10-15
- 版本：**v1.33-jpeg**（versionCode 25）
- 基线：v1.31（生产版）+ 本次改造；**不含** T2 的"direct 优先"逻辑（T2 仍可在界面上手动选「直连镜像」复测）

---

## 1. 改了什么

### 1.1 守护进程侧（`CaptureServer.java`）

| 改动 | 说明 |
|---|---|
| **传输格式 RGBA → JPEG** | 抓到 Bitmap 后缩放 → `compress(JPEG, quality)` 再发。<br>旧：`CMFR` 裸 RGBA **5.27 MiB/帧**；新：`JPEG` 帧 |
| **新增内容变化跳过** | 稀疏采样 24×14=336 个像素算签名，**签名未变则跳过编码与发送**。<br>车机界面大部分时间静止 → 静止期流量近似归零 |
| **新增缩放参数** | `scale` < 1 时先缩放再编码，像素数与体积同步下降 |
| **参数可调** | 命令行第 6/7 个参数 = 质量(1~100)、缩放百分比。<br>默认 **quality=80 / scale=100%**，**不改 init 服务定义**即可生效 |
| **日志落盘** | 除 stderr 外，同时写 `/data/local/tmp/capdaemon.log`（init 服务的 stderr 可能被丢弃，落盘才能验证） |

**帧格式（大端）**：`int32 magic("JPEG"=0x4A504547) / int32 宽 / int32 高 / int32 长度 / byte[长度]`

### 1.2 App 侧（`SocketFrameSource.java`）

| 改动 | 说明 |
|---|---|
| 支持 `JPEG` magic | 走 `BitmapFactory.decodeByteArray` |
| **解码复用 inBitmap** | 复用 3 缓冲环形 Bitmap，**避免每帧新分配 5.27 MiB**（原 GC 抖动来源之一） |
| **接收缓冲复用** | 读循环改用预分配的 `mPayload`，**消除了每帧 `new byte[len]`** |
| 保留旧格式 | `CMFR`(RGBA) / `HVCC`(H264) 分支保留 → 新旧守护进程都能兼容 |

### 1.3 预期收益

| 指标 | 旧（裸 RGBA） | 新（JPEG q80） | 量级 |
|---|---|---|---|
| 单帧字节 | 5,529,600 B | 估计 **80 ~ 300 KB**（车机 UI 大片纯色，压缩率高） | **约 20~60×** |
| 每帧内存搬运 | ≈ 22~26 MiB | 降到几 MiB 级 | 约 5~8× |
| 静止时流量 | 仍满速推 5.27 MiB/帧 | **近似 0**（跳过发送） | — |
| 延迟 | 受 socket 积压影响会越跑越大 | 帧变小后消费端轻松跟上，**积压问题基本消失** | — |

> 注：JPEG 编解码本身有 CPU 开销（守护进程编码、App 解码各一次），但相比省下的
> 5.27 MiB × 5 遍搬运，净收益是明确的。实际数字以实车 `capdaemon.log` 为准。

---

## 2. 兼容性（重要）

- **App 必须与守护进程同时更新**：它们来自**同一个 APK**，一次更新即可。
- **只更新 App（不更新守护进程）** → App 仍能解旧版 RGBA 帧，**不会坏**。
- **只更新守护进程（不更新 App）** → 旧 App 不认识 `JPEG` magic → 会报"帧流 magic 异常"。
  **所以不要只换 priv-app 里的 APK 而不管数据区的那份** —— 本仓库的更新脚本两份都会换。
- **init 服务定义不需要改**（默认参数已内置）。

---

## 3. 实车验证步骤

### 3.0 前置

车机切到 **adb 模式**，数据线连好。

### 3.1 热更新（不需要重启车机）

双击 **`deploy\update_app.bat`**（APK 直接回车用默认 v1.33-jpeg）。

它会：推送 → `adb root` → 执行 `update_app.sh`（替换 priv-app APK + 数据区安装
+ **`setprop ctl.restart clustermirror`** 重启守护进程）→ 打印守护进程日志。

> 关键点：**守护进程是 init 服务，`ctl.restart` 就能让它加载新 APK，不需要整车重启。**

### 3.2 验证 A：adb 模式下先看能不能出画面

车机还在 adb 模式，打开 App → 点「开始投屏」。

- 预期：仪表盘出画面，**拖动/滑动明显比旧版跟手**；
- 若黑屏/无画面 → 把 `update_app.bat` 打印的日志发我。

### 3.3 验证 B：切 U 盘模式再测（**本次重点**）

拔数据线 → 车机切 **U 盘模式** → 再点一次「开始投屏」。

- 预期：**仍然出画面**（守护进程是常驻的，切 USB 模式不影响它）；
- 若这里不出画面 → 说明切模式会杀掉守护进程，这一条要告诉我，它会影响后续方案选型。

### 3.4 验证 C：看关键指标

切回 adb 模式，再双击一次 `update_app.bat`，或手动：

```bat
echo adb36987|adb shell "cat /data/local/tmp/capdaemon.log"
```

重点看这两行：

```
[CaptureServer] 开始推流：JPEG quality=80 scale=1.0
[CaptureServer] 实测帧率=xx.x fps (seq=..., jpeg=xxxxx B/frame, 跳过静止帧=xxx)
```

| 指标 | 说明 | 参考 |
|---|---|---|
| `jpeg=...B/frame` | **每帧实际字节数** | 旧版固定 5,529,600 B；新版估计 80~300 KB |
| `实测帧率` | 实际帧率 | 接近 30fps 为佳 |
| `跳过静止帧` | 静止帧被跳过的次数 | 界面不动时应持续增长 |

### 3.5 可选：调参

想更省 / 更清晰，可以在 init 服务定义的末尾追加两个参数（**改这个需要重跑 install 脚本**）：

```
service clustermirror /system/bin/app_process -Djava.class.path=/system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk /system/bin com.driver.clustermirror.rs.CaptureServer socket 24680 1920 720 30 80 100
                                                                                                                                                        ↑质量 ↑缩放百分比
```

- 质量 60 / 缩放 75 → 体积再降数倍，代价是文字边缘变软；
- 不改也可以，默认值已能拿到主要收益。

---

## 4. 回滚

两种方式，都不需要重启车机：

**方式一（推荐，脚本已自动备份）：**

```bat
echo adb36987|adb shell "cp /data/local/tmp/ClusterMirrorRS.apk.prev /system/priv-app/ClusterMirrorRS/ClusterMirrorRS.apk"
echo adb36987|adb shell "setprop ctl.restart clustermirror"
```

再双击 `update_app.bat` 时选 `ClusterMirror-v1.31.apk` 把数据区那份也换回去即可。

**方式二：** 重新跑 `deploy\install.bat`（生产安装脚本）选 v1.31。

---

## 5. 本次没做的（避免误解）

- **没有**去掉 priv-app / 白名单 / init.aee.rc（那是《去特权化路径评估》的话题）；
- **没有**改 T2 相关代码，仍可在 App 界面手动选「直连镜像」复测 T2；
- **没有**实现"裁剪下推到 screenshot"（需要 App 把裁剪参数传给守护进程，属于协议扩展，另做）。

---

*所有性能数字均为估算或旧版实测值，新版实际数字以实车 `capdaemon.log` 为准。*
