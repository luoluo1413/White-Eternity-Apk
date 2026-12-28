<div align="center">
  <img src="docs/assets/app_icon.png" width="112" height="112" alt="星辰恋曲的白色永恒 应用图标" />
  <h1>星辰恋曲的白色永恒 · Android 移植版</h1>
  <p>White Eternity FHD Re:Eternity · Powered by rfvp (Rust)</p>
  <p>
    <a href="https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.10">
      <img src="https://img.shields.io/badge/Release-v1.0.10-ff69b4?style=flat-square" alt="Release v1.0.10" />
    </a>
    <img src="https://img.shields.io/badge/Platform-Android%209.0%2B%20%7C%20arm64--v8a-3ddc84?style=flat-square" alt="Android 9.0+ arm64-v8a" />
    <img src="https://img.shields.io/badge/Engine-Rust%20%C2%B7%20rfvp-orange?style=flat-square" alt="Rust rfvp" />
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-MPL--2.0-blue?style=flat-square" alt="MPL-2.0" />
    </a>
  </p>
  <p>
    <a href="#实机预览">实机预览</a> ·
    <a href="#核心特性">核心特性</a> ·
    <a href="#操作速查">操作速查</a> ·
    <a href="#安装与使用">安装与使用</a> ·
    <a href="#更新记录">更新记录</a> ·
    <a href="#从源码构建">从源码构建</a> ·
    <a href="#特别鸣谢">特别鸣谢</a>
  </p>
</div>

<br />

> [!IMPORTANT]
> 本项目由个人开发者落落基于 rfvp 引擎移植适配，仅供学习交流，**禁止用于任何商业用途**。
>
> 仓库与 Release 仅分发引擎源码与**不含任何游戏资源**的瘦身轻量更新包 APK（约 23.0 MB），请自备正版游戏数据后使用。

<br />


## 赞赏与支持

本项目与所有适配工具均保持完全免费开源。如果觉得帮到你了，欢迎通过爱发电随手投喂一点维护与算力开销：
https://ifdian.net/a/luoluo1413


## 实机预览

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/assets/screenshot_cg.jpg" alt="安卓真机 CG 与右下角系统栏实机截图" /><br />
      <sub>1080p 真机实拍 · 淡粉紫圆角系统栏与全屏 CG 呈现</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/assets/screenshot_dialogue.jpg" alt="安卓真机对话界面与统一字体实机截图" /><br />
      <sub>对话界面实拍 · 统一字体排布、动态雪花与原生系统栏</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/assets/screenshot_launcher.jpg" alt="新版启动页六瓣晶雪与粉色关于鸣谢入口" /><br />
      <sub>新版启动页 · 六瓣冰晶飘雪、多目录识别与粉色关于鸣谢卡片</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/assets/screenshot_saves.jpg" alt="独立大存档目录隔离管理界面" /><br />
      <sub>独立大存档管理 · 手动游玩档与全 CG 赏析档完全隔离互不覆盖</sub>
    </td>
  </tr>
</table>

<br />

## 核心特性

- **原生系统栏与独立大存档**：完整保留 FVP 原生右下角按键与存档 / 读档 / 覆写 / EXIT 界面（1.7× 放大 + 淡粉紫圆角底衬）；新增独立大存档管理，隔离手动游玩档与全 CG 赏析档，支持原子落盘与 PC 全局档导入校验。
- **全语音稳定与开源瘦身**：彻底修复部分机型/章节 OGG 语音静音与 `VOICE` 重播失效（短音频改用静态顺序解码 + 流式回退）；移除 28 MB 专有微软字体、改用 SIL OFL 1.1 开源字体保底，轻量包瘦身约 24 MB，游戏内中文（`snow.ttf`）清晰度不变。
- **隐藏模式与多设备适配**：支持双指缩放、单指拖动平移 CG，仅在隐藏模式下于 16:9 画幅左上角显示 `← 返回`（无操作 3 秒自动隐藏，触摸重新呼出）；渲染、触控与控件定位共用同一套等比画幅变换。
- **OP / ED 音画与双击跳过**：支持 WMV 视频与 WMA 伴奏同步播放；播放期间在屏幕任意位置 1.2 秒内轻点两下即可呼出右上角 `跳过 »` 按钮（5 秒自动隐藏）。
- **暖心启动页与便捷更新**：启动页内置六瓣冰晶飘雪背景与云端热同步「关于与鸣谢」弹窗；支持完整包 APK 一键导入与国内优先应用内更新（Gitee 主源 + GitHub 备源，支持断点续传与 `SHA-256` 双校验）。

<details>
<summary>查看主要适配源码模块</summary>

<br />

- [`mobile_profile.rs`](crates/rfvp/src/mobile_profile.rs)：系统栏缩放、热区与脚本提示位配置（支持外置 [`game_profile.example.json`](game_profile.example.json)）
- [`mobile_input.rs`](crates/rfvp/src/mobile_input.rs)：跨帧悬停与拖拽取消状态机、等比坐标反算、隐藏模式与动画状态联动
- [`kira.rs`](crates/rfvp/src/rfvp_audio/kira.rs)：短语音静态顺序解码与流式播放失败自动回退，解决 OGG `SeekError` 静音问题
- [`gpu_prim.rs`](crates/rfvp/src/rendering/gpu_prim.rs)：系统栏放大、未悬停图标清晰度增强与淡粉紫圆角底衬
- [`texture.rs`](crates/rfvp/src/subsystem/resources/texture.rs)：`WIMG + NVSG + hzc1` 转场蒙版解包、128 MB WebP LRU 缓存与 `WMP2` 并行解码
- [`std_fs.rs`](crates/rfvp/src/host_api/std_fs.rs)：同目录 `.tmp` + `sync_all()` + `rename` 原子存档写入
- [`SaveProfileManager.java`](platform/android/app/src/main/java/com/rfvp/launcher/SaveProfileManager.java) / [`SaveProfileActivity.java`](platform/android/app/src/main/java/com/rfvp/launcher/SaveProfileActivity.java)：独立大存档槽位隔离与切换管理
- [`SnowfallView.java`](platform/android/app/src/main/java/com/rfvp/launcher/SnowfallView.java)：启动页六瓣冰晶飘雪与柔光散景动效
- [`RfvpGameActivity.java`](platform/android/app/src/main/java/com/rfvp/launcher/RfvpGameActivity.java)：沉浸式宿主、双指缩放、3 秒自动隐藏 `← 返回` 与 OP 双击 `跳过 »`
- [`UpdateChecker.java`](platform/android/app/src/main/java/com/rfvp/launcher/UpdateChecker.java)：Gitee 主源 + GitHub 备源应用内更新、Range 断点续传、`SHA-256` 校验与 `credits.json` 云端同步

</details>

<br />

## 操作速查

| 场景 | 操作 | 说明 |
| :--- | :--- | :--- |
| 正常对话 | 单指轻点 | 推进剧情 / 跳过当前打字 |
| 系统菜单 | 右下角系统栏 | 原版 SAVE / LOAD / LOG / HIDE 等功能 |
| 隐藏鉴赏 | 双指捏合 / 单指拖动 | 缩放与平移 CG，左上角 `← 返回` 退出（3 秒无操作自动隐藏） |
| OP / ED | 1.2 秒内连点两下 | 右上角呼出 `跳过 »`（5 秒自动隐藏） |
| 通用返回 | 系统返回键 / 侧滑 | 等效右键与 `Esc` |

<br />

## 安装与使用

1. 前往 [Releases v1.0.10](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.10)（国内可走 [Gitee Releases](https://gitee.com/luoluo1413/White-Eternity-Apk/releases)）下载 `White-Eternity-v1.0.10-updater-no-data.apk`（23.0 MB **轻量更新包，不含游戏本体**，需搭配完整包或外置数据使用）。
2. 已安装旧版的用户直接覆盖安装即可（保留游戏本体、存档与 Album，**请勿先卸载**）；若提示「签名不一致 / 软件包冲突 / 应用未安装」，说明当前为非官方修改包，请先导出存档并卸载旧包后前往官方 B 站指引 `BV1npUsz5Ek9` 获取正版。首次安装可按以下任一方式载入数据：
   - 从完整包 APK 一键导入：打开后会自动扫描常见下载目录，也可点击「从完整包 APK 一键导入资源」直接选中完整包 `.apk` 或独立 `data.zip` 解压启动（无需安装大包与「所有文件访问」权限）。
   - 手动放置目录：将数据放到 `/sdcard/StarWhite`、`/sdcard/0StarWhite`、`/sdcard/Download/StarWhite` 或 `/sdcard/Games/StarWhite`，授权后下次直入游戏。

<br />

## 更新记录

### [v1.0.10](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.10)（vc71 · Latest）

- **修复 PC 存档导入 BGM 叠加**：导入 PC 存档后正确将 BGM 槽位映射到引擎 BGM 播放器，切换场景或切歌时旧 BGM 正常停止，不再新旧双播。
- **已污染旧存档自动自愈**：读档时自动清理误存入音效槽位的残留 BGM，无需回退旧存档即可恢复正常单曲播放。

### [v1.0.9](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.9)（vc70）

- **正版运行环境与完整性强化**：进一步完善官方安装包完整性与运行环境保护，维护免费正版体验。
- **鸣谢面板新增反馈群入口**：应用内「关于与鸣谢」支持云端同步展示交流与 Bug 反馈群号。
- **包含 v1.0.8 全部优化**：原生零拷贝 OP 硬解（修复高通旧机型绿屏并保留发光字幕）、修复跳过 OP 偶发 ANR 及 23.0 MB 轻量化瘦身。

### [v1.0.8](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.8)（vc69）

- **安卓原生零拷贝 OP 硬解与发光字幕保留**：重构安卓端 `.mp4` 播放链路为系统原生硬解直出，彻底解决高通旧机型（如三星 Tab S4 / Android 10）播放 OP 绿屏花屏问题，同时完整保留开场发光字幕叠加显示。
- **修复 OP 跳过/结束偶发卡死（ANR）**：改为异步释放视频解码器，消除部分机型退出或跳过 OP 时的主线程阻塞。
- **安装包瘦身与发布优化**：优化 Release 构建与资源精简，轻量更新包体积由 `29.1 MB` 降至 `23.0 MB`，并完善启动引导与应用内更新下载校验。

### [v1.0.7](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.7)（vc68）

- **正版指引与更新机制升级**：接入官方正版指引（B 站 `BV1npUsz5Ek9`，支持一键跳转与复制 BV 号），升级版本更新机制并加固安装包完整性。
- **导出崩溃日志**：启动器「↻ 检查更新」正下方新增「导出崩溃日志」，并内置应用内诊断追踪，兼容更多机型排查闪退与异常。
- **OP 硬解 MP4 导包与自动检测**：启动器新增「导入 OP 硬解 MP4」入口，支持直接导入 `.mp4` 或视频补丁 `.zip`；设备支持 H.264 硬解且存在同名 `.mp4` 时自动优先硬解播放。
- **对话框字号与行距调节**：启动器新增分段滑条，支持自由调整对话字号（`80%`～`125%`）与行距（`-6`～`+8`）并支持一键重置。
- **存档与字幕修复**：修复部分 PC 存档读档后后续字幕消失、出现粉色无描边异色文字的问题，并补充立绘表情叠加层恢复。

### [v1.0.6](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.6)（vc67）

- **修复部分机型/章节语音静音**：解决 Symphonia OGG Vorbis 流式 `seek(0)` 越界导致的语音播放失败（含点 `VOICE` 重播无声），短音频（`<= 256 KiB`）改用静态顺序解码并加流式失败回退。
- **修复快进卡死与提速**：扩容 Kira 主轨至 256 路、切音前立即停止旧句柄并去除重复流探测，修复快进至序章桥上白屏时的卡死 / ANR。
- **轻量包大幅瘦身约 24 MB**：移除内置的 4 个微软字体（28 MB），改用 SIL OFL 1.1 开源字体 `BIZUDGothic-Regular.ttf`（4.45 MB）保底，合规且游戏内中文（`snow.ttf`）显示不变。
- **独立大存档管理与全 CG 清理**：新增 `SaveProfileManager` 隔离手动游玩档与全 CG 赏析档，清理内置全 CG 档多余的 `DATA.048 NEW` 游标，并加固 PC 存档导入校验。
- **启动页视觉升级**：新增六瓣冰晶飘雪动效与居中樱花粉「关于与鸣谢」弹窗（支持 68 元档金色置顶区与 `credits.json` 云端热同步）。
- **引擎与 JNI 补全**：修复 `IntToText` / `TextFontSet(-1)` 边界语义，补齐 Android JNI 的按键与字体接口。

### [v1.0.5](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.5)（vc66）

- **修复 Option 偏好重置**：安卓切后台（`onPause`）与手动存档后自动原子落盘 `rfvp_global.bin`，划掉后台重进游戏不再重置音量、已读跳过、文字速度等 Option 偏好。
- **安卓文字观感优化**：小幅放大安卓端字号（`1.06×`）并增加 `+2px` 字间距，小屏阅读更清晰舒展且不撑爆对话框。
- **包含 v1.0.4-beta 全部加固**：下载断点续传（Range）、字节数与 `SHA-256` 双校验、安装权限前置检查与缓存复用、无资源引导弹窗。

### [v1.0.4-beta](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.4-beta)（vc65 · Pre-release）

- **下载完整性加固**：应用内更新中途断流自动 Range 断点续传（最多 3 次），下载完成后先校验字节数再校验 `SHA-256`，修复偶发误报「SHA-256 校验不一致」。
- **前置安装权限与缓存复用**：下载前先检查「安装未知应用」权限，授权返回后自动继续；已校验通过的安装包直接复用，避免重复下载。
- **无资源引导弹窗**：未检测到游戏数据时新增资源下载引导弹窗。

### [v1.0.4](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.4)（vc64）

- **隐藏模式自动隐藏返回键**：进入隐藏模式后左上角 `← 返回` 无操作 3 秒自动隐藏（轻触/拖动/缩放重新呼出并重置计时），方便纯净截图。
- **界面文案统一优化**：整理引导页 3 步说明、权限引导与更新弹窗文案，明确区分完整包覆盖与首次导入流程，并提示保留游戏本体、存档与 Album。
- **包含 v1.0.3 全部改进**：原子存档写入、`canRequestPackageInstalls()` 安装权限引导、雪花动效流畅度优化、字体统一与读档淡入修复。

### [v1.0.3](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.3)（vc63）

- **隐藏模式自动隐藏返回键**：进入隐藏模式后左上角 `← 返回` 无操作 3 秒自动隐藏（轻触/拖动/缩放重新呼出并重置计时），方便纯净截图。
- **原子存档写入**：`std_fs.rs` 写入存档与 `rfvp_global.bin` 改为先写同目录 `.tmp` 并 `sync_all()` 刷盘，成功后 `rename` 原子替换，防止中途杀进程/断电/空间满损坏原存档。
- **安装权限引导**：应用内更新拉起安装器前检查 `canRequestPackageInstalls()`，未授权时弹窗引导前往系统设置开启「安装未知应用」。

### [v1.0.2](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.2)（vc62）

- **轻量更新包与国内应用内更新**：新增 Gitee 主源 + GitHub 备源的 51 MB 覆盖安装更新器（校验 `SHA-256`，保留游戏本体、存档与 Album）；附件更名为 `White-Eternity-v1.0.2-updater-no-data.apk` 并明确引导页提示。
- **点击流畅度优化**：将每句对话触发的 `SaveCreate(3, nil)` 改为 GPU 缩略图缩放 + 异步回读 + 延迟序列化；新增 WebP 贴图 LRU 缓存（128 MB）与 `WMP2` 多帧并行解码；移除残留 `/sdcard` 调试写入。
- **字体与读档显示修复**：有自带字体的汉化包优先使用 `snow.ttf` 统一对话框字号与标点；修复存档捕获时淡入动画未结算导致的读档文字变淡问题（并兼容旧存档）。
- **系统栏视觉调整**：右下角系统栏圆角底衬改为贴合对话框风格的淡粉紫渐变配色。

### [v1.0.1](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.1)（vc55）

- 更换独立包名 `com.luoluo.whiteeternity`，修复 `-112` 权限冲突，补全 `v1 / v2 / v3` 签名。
- 轻量化版新增完整包 APK 自动识别与一键导入资源。
- 增强右下角系统栏未悬停图标清晰度，并添加跟随淡入淡出的深色半透明底衬。

<details>
<summary>查看历史版本（v1.0.0 / v0.99）</summary>

<br />

- **[v1.0.0](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v1.0.0)**（vc52）：升级全屏启动页 `SplashActivity`；抽离 `mobile_profile.rs` / `mobile_input.rs` 完整适配原生系统栏与存档界面；新增隐藏模式双指缩放、单指平移与左上角 `← 返回`；修复 OP/ED 无声与影片 Z 序，新增 1.2 秒双击跳过；修复 `WIMG+hzc1` 蒙版黑屏与热路径卡顿；统一 16:9 画幅映射与系统返回脉冲。
- **[v0.99](https://github.com/luoluo1413/White-Eternity-Apk/releases/tag/v0.99)**（vc37 · Pre-release）：早期 `LauncherActivity` 列表启动测试归档包（对应原版约 13 GB 外部数据）。

</details>

<br />

## 从源码构建

环境要求：Rust（`aarch64-linux-android` + `cargo-ndk`）、Android SDK（`compileSdk 36` / `minSdk 28` / `targetSdk 35` / `NDK 25.2.9519653`）、JDK 21。

```powershell
# 编译 arm64-v8a Rust 动态库
cargo ndk -t arm64-v8a -o platform/android/app/src/main/jniLibs build --release -p rfvp --lib

# 构建轻量更新包 Release APK（一体直装包可附带 -PbundleData=true）
Set-Location platform/android
.\gradlew.bat :app:assembleRelease
```

<br />

## 特别鸣谢

感谢支持着哈基落从零做到现在的诸位，你们的善意会狠狠变成我开码的动力喵！

- **爱发电投喂名单**（同步维护于根目录 [`credits.json`](credits.json)）：`★ TAD`、`♥ alche`、`♥ yunluo`、`♥ 澄澈の雨`、`♥ 鱼中老大`、`♥ 3 位神秘小伙伴`

<br />

## 协议与署名

本项目基于 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)，遵循 [LICENSE](LICENSE)（MPL-2.0）开源，细则见 [NOTICE](NOTICE)。基于本项目源码修改、分发或移植其他 FVP 作品时，请保留原有声明并公开修改后的源码，欢迎使用以下致谢模板：

```markdown
移动端原生 UI 适配与工作流基于 [White-Eternity-Apk](https://github.com/luoluo1413/White-Eternity-Apk)（[落落](https://github.com/luoluo1413)）及上游引擎 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)（MPL-2.0）。
```
