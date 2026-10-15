# Car Cluster Mirror · 仪表盘投屏

把**车机中控屏上当前打开的画面**整屏镜像到**仪表盘辅助屏**。
面向已 root、可用 adb 安装任意应用的车机（Android 9 系车机系统）。

> ⚠️ **使用前必读**：[DISCLAIMER.md](DISCLAIMER.md)
> 本项目仅供个人自有车辆的学习与自用，需要 root 权限并会修改系统分区，
> 可能导致保修失效甚至车机故障，风险自负。

---

## ⚠️ 实测车型（先看这条）

| 项目 | 内容 |
|---|---|
| **实测车型** | **长安 UNI-V 2022款 尊贵版** |
| 车机系统 | 飞鱼 OS / Android 9 |
| 测试结论 | 唯一实测通过的车型，可正常投屏 |

> **除此之外的其它车型，本项目一律未做任何测试。**
>
> 不同车型 / 不同年款之间，车机系统版本、系统服务（尤其是"仪表投影"的握手协议）、
> 屏幕拓扑结构**可能存在本质差异**。本项目在其它车型上：
>
> - **可能完全无法使用**（找不到仪表盘屏、投不上去、黑屏）；
> - **也可能引发车机异常**（开机自检失败、服务冲突等）。
>
> **请勿盲目套用。** 如要在其它车型上尝试，请先自行评估风险，
> 并务必提前做好完整备份与回滚准备
> （见 `deploy/全新车完整安装教程.txt` 的备份 / 回滚章节）。

---

## 目录结构

```
ClusterMirror/            Android 工程（纯 Java，无 NDK）
  ├─ app/src/main/java/   业务源码
  ├─ gradlew / gradlew.bat
  └─ README.md            架构说明 / 双引擎 / 版本演进（先看这个）

deploy/                   部署与安装
  ├─ 全新车完整安装教程.txt   ★ 从零装到一辆新车的完整流程（含边界情况、回滚）
  ├─ install.bat            Windows 一键安装（自动 push → 安装 → 校验）
  ├─ install_new_car.sh     车机端一键安装脚本（真正干活的）
  ├─ update_app.bat / update_app.sh  ★ 热更新（换 APK + 重启守护进程，不重启车机；bat 为单文件版）
  ├─ recon.bat              ★ 环境侦察（adb 模式下一次性采集所有关键环境信息，单文件）
  ├─ test_mp.bat            ★ 媒体投影(MediaProjection)可用性一键测试（单文件）
  ├─ diag_daemon.sh         守护进程状态诊断
  ├─ fix_daemon_autostart.sh 老车自启修复（仅旧版安装需要）
  ├─ head.txt / 守护进程自启修复说明.txt
  ├─ start_app.bat          免密启动 App（adb shell 有密码门，需管道喂口令）
  └─ 【T2 实验】T2测试安装说明.txt / install_t2.bat / install_t2.sh
                collect_t2_log.bat（切回 adb 后取日志）/ start_app.bat（免密启动 App）
                            验证"安全虚拟显示能否替代守护进程"（三段式：装→U盘模式测→取日志）

> ⚠️ **维护注意（重要，踩过坑）**
> `deploy/` 与根目录下的 **`.bat` 文件是 GBK(cp936) 编码 + CRLF 行尾**，且内部用 `chcp 936`。
> 这是必须的，不要改成 UTF-8：
> - 纯 LF 行尾 → cmd 报「命令语法不正确」；
> - `chcp 65001` + UTF-8 中文 → cmd 重读批处理时字节错位，会把 `rem`/`echo` 行从中间截断，
>   残段被当命令执行（实测复现）。
>
> 因此：**不要用 UTF-8 编辑器直接改这些 .bat**。要改就整份重写后再转码：
> ```bash
> sed -i 's/chcp 65001 >nul/chcp 936 >nul/' x.bat
> iconv -f UTF-8 -t GBK x.bat > x.gbk && mv x.gbk x.bat
> sed -i 's/\r$//' x.bat && sed -i 's/$/\r/' x.bat
> ```
> ⚠️ **还有一个坑（踩过）**：用 `sed -i` 直接改这些文件会**把 CRLF 弄丢**，
> 之后 cmd 会再次报「命令语法不正确」。改完务必用
> `od -c x.bat | grep -c '\\r'` 确认 CR 还在（应远大于 0），丢了就重跑上面的转码。
> 另外 GBK 不支持 `✅❌⚠★✔` 等字符，正文里请用 `[OK]/[X]/[!]/*` 代替。

docs/                     技术文档
  ├─ 截屏链路评估与优化方案.md   ★ 截屏成本拆解 + 备选捕获通道 + 录屏方案 + 验证计划
  ├─ 去守护进程改造方案.md       ★ 目标架构（App 内虚拟显示）+ 延迟归因 + 分阶段改造
  ├─ 去特权化路径评估.md         ★ 能否砍掉 priv-app/白名单/init.aee.rc/重启（含判定实验）
  ├─ JPEG传输改造与实车验证.md   ★ v1.33 传输改造说明 + 实车验证步骤 + 回滚
  ├─ 实车验证清单.md             ★ 所有待实车验证项汇总（按 adb/U盘 模式分组）
  ├─ 实车侦察结果与发现.md       ★ 2026-10-15 实车侦察（含 userdebug/test-keys 重大发现）
  └─ 竞品分析_UNIV_ADB_Manager.md ★ 同类 App 架构对比（shell+ADB 路线 / JPEG 传输）

clustermirror.rc          init 服务定义（参考）
install_privapp.bat       priv-app 手工部署辅助脚本
privapp部署手册.txt / v1.26部署说明.txt   历史部署说明
```

---

## 快速开始

### 1. 编译

前置：Android Studio + JDK 17/21 + Android SDK。

```bat
cd ClusterMirror
gradlew.bat assembleDebug
```

产物：`ClusterMirror\app\build\outputs\apk\debug\app-debug.apk`

> 命令行直接编译时，`ClusterMirror\local.properties` 需要有一行 `sdk.dir=...` 指向你的 SDK。
> Android Studio 打开工程会自动生成；本项目未把它入库（每台机器路径不同）。

### 2. 部署到车机

见 **`deploy/全新车完整安装教程.txt`**（完整版，含边界情况与回滚）。
最省事的方式：

```bat
deploy\install.bat
```

它会自动：推送文件 → 请求 root → 执行安装脚本 → 等待重启 → 校验守护进程状态。

---

## 它是怎么工作的（一段话）

车机中控的画面要投到仪表盘，有一个绕不开的前提：**普通应用拿不到中控屏的合成帧**
（系统级截图接口不对外，`MediaProjection` 在部分车机 ROM 上返回黑帧），
而仪表盘的 HDMI 管线**只转发应用窗口层**（不转发悬浮窗）。

所以本项目分成两部分，用的是同一个 APK：

| 角色 | 说明 |
|---|---|
| **守护进程** | 由 `init` 以 root 身份开机启动，用系统截图接口抓中控整屏，经本地 TCP 回环推给 App |
| **App** | 普通安装在数据区，用 `Presentation` 把画面显示到仪表盘辅助屏 |

详细的架构、双引擎、版本演进见 `ClusterMirror/README.md`。

---

## 合规与免责

- 本项目需要车机 root 权限，**请自行通过合法途径获取**；本项目不提供、不鼓励任何绕过厂商安全机制的行为。
- 会修改系统分区与 init 服务定义，**可能导致保修失效或车机异常**，风险自负。
- 与任何汽车制造商、车机厂商、导航服务商**无关联**，未获其授权。文中商标归各自权利人所有。
- **禁止商业用途**，禁止用于非自有设备。**请勿在驾驶过程中操作**。

完整条款见 [DISCLAIMER.md](DISCLAIMER.md)。
