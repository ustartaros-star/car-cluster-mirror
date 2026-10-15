# ClusterMirror v1.37-only-ok

> ## ⚠️ 请先读这一段：不要轻易尝试
>
> 本应用**不是通用软件**。它依赖车机里非常具体、且各家各不相同的底层能力 ——
> 屏幕拓扑结构、"仪表投影"的握手协议、`init` 服务启动方式、SELinux 策略等。
> **这些在不同车型、不同年款、甚至同一车型的不同批次之间，都可能完全不同。**
>
> **在未经实测的车型上安装，有可能导致车机功能异常，甚至变砖（无法开机），一切后果需自行承担。**
>
> 安装过程还会**写入 `/system` 分区、并修改开机启动配置 `init.aee.rc`** ——
> 这属于不可逆的系统级改动，写错一个字就可能开不了机。
>
> **动手前请确认三件事：**
>
> 1. 你的车型在下面「已通过实测的车型」表里；
> 2. 你已具备**完整备份能力与回滚手段**（能进工程模式、能刷机恢复原厂系统）；
> 3. 你清楚并接受由此带来的所有风险。
>
> 本项目为**个人自用**性质，**不提供任何形式的担保**。

**仪表盘投屏 RS** —— 把车机**中控屏**的画面镜像到**仪表盘辅助屏**。

- 包名：`com.driver.clustermirror.rs`
- versionCode 29 / versionName 1.37-only-ok
- APK：`ClusterMirror-v1.37-only-ok.apk`（964,315 B，md5 `87e1cc5491eea7db6470ec7630baf3f7`）

---

## ✅ 已通过实测的车型

| 车型 | 车机标识 | 系统 | 实测状态 |
|---|---|---|---|
| **长安 UNI-V 2022 款 尊贵版** | `spm8666p1_64_car` | Android 9（userdebug / test-keys） | ✅ **全部功能实测通过**：投屏出图，10~14 fps |

> **除上表这个车型以外，其它任何车型都未做过测试，请不要套用。**

---

## 本版功能

### 一键投屏（本版重点）
打开 App 点 **【开始投屏】** 就直接出图，**不需要选引擎** —— 界面已固定为唯一实测可用的方案。

```
投屏方式
  投屏（root 守护进程 · 已自动选择）
```

### 其它
- **root 守护进程**：由 init 服务开机自启，App 连本地 socket 收帧，10~14 fps
- **画面裁剪**：上下左右 4 边可调，适配不同仪表盘安全区
- **虚拟显示取证**（诊断按钮）：一次跑 5 种 flag 组合，各存一帧 PNG + 像素统计，用于排查虚拟显示问题
- **开机自启**开关
- **诊断日志**：关键行带 ASCII 标记（`[ENG]` `[CHK]` `[FPS]` `[T2]` `[VDP]` `[ERR]`），可直接 `findstr`

---

## 附件怎么用

1. 把下面这些附件**全部下载到同一个文件夹**里（例如 `桌面\cm\`）；
2. 车机切到 **adb 模式**，数据线连电脑，确认 `adb devices` 能看到设备；
3. **双击 `install.bat`** → 提示选 APK 时**直接回车**；
4. 脚本自动完成：remount → 放 priv-app → 写权限白名单 → 写 init 服务定义 → 装 App → 自检，
   然后**自动重启车机**并等待开机（约 3 分钟）；
5. 看到 `全自动安装完成！ init.svc.clustermirror = running` 即成功；
6. 车机切 **U 盘模式** → 打开 App → 点 **【开始投屏】**。

**附件清单**

| 文件 | 用途 |
|---|---|
| `安装指南.md` | 一页纸操作说明（含排查与 FAQ） |
| `ClusterMirror-v1.37-only-ok.apk` | 应用本体 |
| `install.bat` | Windows 一键完整安装 |
| `install_new_car.sh` | 车机端安装脚本（`install.bat` 必需） |
| `diag_daemon.sh` | 守护进程状态诊断（`install.bat` 会一并推送） |
| `uninstall_all.bat` / `uninstall_all.sh` | 一键彻底清除，恢复到"从没装过" |

> 用 `uninstall_all.bat` 可以完全回退（会还原 `init.aee.rc` 并删掉 priv-app / 白名单 / 应用数据）。

---

## 环境要求

| 项 | 要求 |
|---|---|
| 车型 | 仅上表列出的车型实测通过，其它车型请勿尝试 |
| 权限 | adb root（本车密码 `adb36987`）+ 能 remount `/system` |
| 系统改动 | 会写 `/system`（priv-app + `init.aee.rc`）——**不可逆，请先备份** |

---

## 本版实测结论（为什么只有一条路）

| 引擎 | 机制 | 结果 |
|---|---|---|
| **自动 / Root 帧流** | root 守护进程 socket（`SurfaceControl.screenshot` 反射） | ✅ **出图 10~14 fps** |
| 直连镜像 | 虚拟显示（`createVirtualDisplay` + `ImageReader`） | ❌ 帧 **全 0 零填充**（5 种 flag 组合实测一致） |
| 媒体投影 | MediaProjection 虚拟显示 | ❌ 同上 |
| Root 截屏 | `su` + `screencap` | ❌ App 无权执行 `/system/xbin/su`（`error=13 Permission denied`） |

- 虚拟显示在本车**拿不到画面**，且与 flag 组合无关 → 只能靠 root 采集。
- 本车**普通安装的 App 无权限执行 `su`**，所以必须保留 **init 启动的 root 守护进程**。

---

## 已知限制

- **只能在 U 盘模式下投屏** —— 投影通道在 adb 模式下开不了，这是本车硬约束，不是 bug；
- 帧率约 10~14 fps，瓶颈在采集侧（`SurfaceControl.screenshot` 反射本身）；
- 抖音 / 视频类画面播放时可能偏黑 —— `SurfaceControl` 类采集的已知现象。

---

## 回退

```
双击 uninstall_all.bat → 输入 YES → 自动清除并重启
```

会把 `/system/etc/init/hw/init.aee.rc` 里的服务定义剥掉、删除 priv-app 与权限白名单、
卸载数据区 App 并清空其数据，恢复到「从没装过」的状态。
