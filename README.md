<div align="center">
  <img src="docs/assets/app_icon.png" width="128" height="128" alt="星辰恋曲的白色永恒 应用图标" />
  <h1>星辰恋曲的白色永恒 · Android 移植版</h1>
  <p><strong>White Eternity FHD Re:Eternity · Powered by rfvp (Rust)</strong></p>
  <p>
    <a href="https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.1">
      <img src="https://img.shields.io/badge/Release-v1.0.1-ff69b4?style=flat-square" alt="Release v1.0.1" />
    </a>
    <img src="https://img.shields.io/badge/Platform-Android%209.0%2B%20%7C%20arm64--v8a-3ddc84?style=flat-square" alt="Android 9.0+ arm64-v8a" />
    <img src="https://img.shields.io/badge/Engine-Rust%20%C2%B7%20rfvp-orange?style=flat-square" alt="Rust rfvp" />
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-MPL--2.0-blue?style=flat-square" alt="MPL-2.0" />
    </a>
  </p>
</div>

> [!IMPORTANT]
> 本项目《星辰恋曲的白色永恒》Android APK 移植版由个人开发者 **落落**（[@luoluo1413](https://github.com/luoluo1413)）基于开源项目 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp) 适配完成，仅作技术学习与交流使用，**禁止用于任何商业用途**。
>
> 本仓库与 Release 仅包含引擎源码、Android 宿主工程以及**不含任何游戏资源**的轻量化版 APK（约 51.2 MB），**不提供商业游戏本体或汉化数据包**，请自备正版游戏资源后使用。

---

## 核心适配特性（相对上游 `xmoezzz/rfvp`）

### 1. 模块化移动端交互核心
- **原生系统栏与原生存档界面直用**（[`mobile_profile.rs`](crates/rfvp/src/mobile_profile.rs)、[`mobile_input.rs`](crates/rfvp/src/mobile_input.rs)）：
  - 放弃简陋的宿主替代弹窗，完整复用 FVP 原生右下角系统栏与存档 / 读档 / 覆写 / 设置界面。
  - 通过 **1.7× 图标等比放大** 与 **跨帧悬停状态机 + 拖拽取消判定**，实现 `SAVE`、`LOAD`、`Q.SAVE`、`Q.LOAD`、`AUTO`、`SKIP`、`VOICE`、`LOG`、`MENU`、`LOCK`、`HIDE` 及右上角 `EXIT` 等按钮的稳定触控。
- **细笔画文字 Sprite 命中容差**（[`gpu_prim.rs`](crates/rfvp/src/rendering/gpu_prim.rs)）：对镂空/细笔画按钮文字在严格包围盒内做邻域 Alpha 采样，避免指尖落入笔画空隙时判定落空。
- **外置热区配置支持**：在游戏根目录放置 `game_profile.json`（参见 [`game_profile.example.json`](game_profile.example.json)），无需重编即可微调系统栏放大倍率、热区与脚本同步提示位。

### 2. 多设备画幅适配、隐藏模式与 OP 播放
- **严格统一的等比画幅映射**（[`RfvpGameActivity.java`](platform/android/app/src/main/java/com/rfvp/launcher/RfvpGameActivity.java)）：渲染居中、物理像素反算虚拟坐标与原生悬浮控件锚点共用同一套 16:9 Letterbox 变换公式，适配 20:9 全面屏、16:9 平板等不同比例设备。
- **隐藏模式（HIDE）专属手势**：双指张合缩放 CG（映射为滚轮事件）、单指拖动平移视角，并仅在隐藏模式下于 16:9 画幅左上角显示醒目的 `← 返回` 按钮，避免在正常阅读时遮挡画面。
- **OP / ED 音画同步与双击跳过**：完整支持 WMV 视频与 WMA 伴奏同步播放；过场影片播放期间，在屏幕任意位置 **1.2 秒内轻点两下**即可在画幅右上角呼出 `跳过 »` 按钮（5 秒无操作自动隐藏）。
- **系统返回手势支持**：发送稳定的跨帧 `MouseRight + Esc` 脉冲，方便一键退出菜单或隐藏模式。

### 3. 启动页直入与底层兼容修复
- **全屏启动声明页与免导入直入**（[`SplashActivity.java`](platform/android/app/src/main/java/com/rfvp/launcher/SplashActivity.java)）：检测到内置数据包或本地游戏目录后自动跳过导入列表直入游戏；支持一体打包模式首次启动自解压。
- **瘦身包转场蒙版与文本修复**（[`texture.rs`](crates/rfvp/src/subsystem/resources/texture.rs)）：兼容解包 `WIMG + NVSG + hzc1` 封装格式的 8-bit 转场蒙版（`graph/diss*`）与 1-bit 外字；结合 `has_outline()` 空字形过滤、系统 CJK 字体回退与 `.chb -> .bch` 自动别名，默认启用 GBK 编码。
- **流畅度与后台保活**：移除热路径同步写盘诊断逻辑以保证对话与特效帧率；切至后台时保留引擎会话并静音挂起音频，切回无缝续玩。

---

## 移动端操作速查

| 场景 | 操作方式 | 说明 |
| :--- | :--- | :--- |
| **正常对话** | 单指轻点画面 | 推进剧情 / 跳过当前打字动画 |
| **功能菜单** | 点击右下角原生系统栏 | 使用 `SAVE`、`LOAD`、`LOG`、`HIDE` 等原版功能 |
| **隐藏鉴赏（HIDE）** | 双指捏合 / 单指拖动 | 缩放与平移 CG；点击画幅左上角 `← 返回` 退出 |
| **OP / ED 影片** | 1.2 秒内连点屏幕两下 | 在画幅右上角呼出 `跳过 »` 按钮（5 秒自动隐藏） |
| **通用返回 / 取消** | 系统返回键 / 侧滑返回 | 等效右键与 `Esc` |

---

## 轻量化版 APK 安装与使用

1. 前往 [Releases v1.0.1](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.1) 下载 `White-Eternity-v1.0.1-lite.apk`（**Android 9.0+ / arm64-v8a**，约 51.2 MB）并安装。
2. 可通过以下任意一种方式载入游戏数据：
   - **从完整包 APK 一键导入（推荐）**：打开轻量化版后会自动扫描常见下载目录中的完整包 APK，也可直接点击「从完整包 APK 一键导入资源」选中手机里的完整包 `.apk` 或独立 `data.zip` 自动解压启动（无需安装大包，也无需「所有文件访问」权限）。
   - **手动放置外部目录**：将游戏目录整体放到 `/sdcard/StarWhite`、`/sdcard/0StarWhite`、`/sdcard/Download/StarWhite` 或 `/sdcard/Games/StarWhite`；首次打开按提示授权后，后续启动将经启动页直入游戏。

---

## 从源码构建

### 环境要求
- **Rust**：已安装 `aarch64-linux-android` Target 与 `cargo-ndk`
- **Android SDK / NDK**：`compileSdk 36` / `minSdk 28` / `targetSdk 35` / `NDK 25.2.9519653`
- **JDK**：JDK 17+（推荐 JDK 21）

### 构建命令（Windows PowerShell）

```powershell
# 1. 编译 arm64-v8a Rust 动态库至 platform/android/app/src/main/jniLibs
cargo ndk -t arm64-v8a -o platform/android/app/src/main/jniLibs build --release -p rfvp --lib

# 2. 构建签名 Release APK（轻量化版）
Set-Location platform/android
.\gradlew.bat :app:assembleRelease
```

> [!TIP]
> 如需打包本地一体直装版，可将自备数据包 `data.zip` 放入对应 Assets 目录后附加 `-PbundleData=true` 参数构建。

---

## 版本更新记录（v0.99 → v1.0.1）

- **[v1.0.1](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.1)**（`vc55`，当前正式版 `Latest`）：
  - **独立包名防冲突**：将 `applicationId` 改为 `com.luoluo.whiteeternity`，彻底解决 `安装失败(-112)` 与其他 `rfvp` 移植游戏权限名冲突问题；补全 `v1 + v2 + v3` 全套签名。
  - **完整包 APK 一键导入资源**：轻量化版支持自动扫描常见下载目录并一键从完整包 `.apk` 或 `data.zip` 解压部署资源，无需安装 >2 GB 大包。
  - **右下角系统栏清晰度增强**：自动提实未悬停系统栏图标（`fc_*_1`）笔画不透明度并添加跟随淡入淡出的深色半透明底衬，白雪背景下依然清晰锐利。
- **[v1.0.0](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.0)**（`vc52`）：相对于 [v0.99](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v0.99)（`vc37` / `1.1.3-starwhite`，早期原版 ~13 GB 外部目录测试归档）主要新增与修复：
  - **启动页与直装体验**：由旧版 `LauncherActivity` 列表启动升级为全屏声明启动页 `SplashActivity`，自动识别数据直入游戏，并支持一体包首次启动自解压部署。
  - **原生系统栏与原生存档直用**：抽离 `mobile_profile.rs` 与 `mobile_input.rs`，实现右下角原生按键 `1.7×` 放大 + 坐标反算、跨帧悬停与拖拽取消状态机、细笔画 `PrimTypeSprt` ±4px 邻域采样及弹窗光标唤醒，完整适配原生存档 / 读档 / 覆写 / `EXIT`。
  - **隐藏模式（HIDE）手势与返回键**：支持双指捏合缩放、单指拖动平移 CG，并仅在该模式下于 16:9 画幅左上角显示 `← 返回` 按钮。
  - **OP / ED 音画修复与双击跳过**：修复 `Movie(..., nil)` 无声问题并修正影片图层 Z 序；播放期间屏幕任意位置 1.2 秒内连点两下可呼出右上角 `跳过 »` 按钮（5 秒自动隐藏），修复右键按压跨帧保持。
  - **转场蒙版与流畅度优化**：兼容解包 `WIMG + NVSG + hzc1` 转场蒙版（`graph/diss*`）与外字，消除快进中途黑屏；移除热路径 `prim_dump` 同步写盘诊断，解决对话与弹窗卡顿。
  - **系统返回与多设备适配**：统一 16:9 Letterbox 变换公式；系统返回键/侧滑等效 `MouseRight + Esc` 脉冲。

---

## 开源协议与致谢

- 上游引擎：[xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)（采用 **MPL-2.0** 协议）
- 本项目继续遵循 [LICENSE](LICENSE)（MPL-2.0）开源，署名与声明细则见 [NOTICE](NOTICE)。

### 衍生移植与署名说明（Attribution）

基于本项目源码文件进行修改、二次分发或移植其他 FVP 作品时，请按 **MPL-2.0** 与 [NOTICE](NOTICE) 保留原有的版权/来源声明并公开修改后的源码文件。欢迎在发布页、README 或致谢中直接复制以下声明：

```markdown
移动端原生 UI 适配与工作流基于 [White-Eternity-Apk](https://github.com/luoluo1413/White-Eternity-Apk)（[落落](https://github.com/luoluo1413)）及上游引擎 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)（MPL-2.0）。
```
