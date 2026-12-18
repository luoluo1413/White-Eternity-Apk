# 星辰恋曲的白色永恒 Android 移植版（White-Eternity-Apk）

> 该包体「星辰恋曲的白色永恒」的 APK 移植由个人开发者 **落落**（[@luoluo1413](https://github.com/luoluo1413)）基于 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp) 开发移植，仅供学习交流使用，**禁止用于任何商业用途**。
>
> 本仓库仅包含引擎源码、Android 宿主工程与不含游戏资源的轻量化 APK，**不包含任何商业游戏本体资源或汉化数据包**，请自备正版游戏数据后使用。

---

## 核心特性（相对上游 `xmoezzz/rfvp` 的移动端深度适配）

1. **模块化移动端适配核心**（[mobile_profile.rs](crates/rfvp/src/mobile_profile.rs)、[mobile_input.rs](crates/rfvp/src/mobile_input.rs)）：
   - **原生系统栏与原生存档/读档界面直用**：摒弃简陋的宿主替代存档弹窗，通过脚本状态机驱动**跨帧悬停预热 + 防误触/拖拽取消状态机**，让右下角原生系统栏按钮（`SAVE` / `LOAD` / `Q.SAVE` / `Q.LOAD` / `AUTO` / `SKIP` / `VOICE` / `LOG` / `MENU` / `LOCK` / `HIDE`）与存档/设置界面的所有按键（含右上角 `EXIT`）直接手指点按即可稳定响应。
   - **细笔画文字 Sprite 命中容差**：对空心/镂空字形（如 `SAVE` / `LOAD`）在严格包围盒内做邻域 alpha 采样，避免点中笔画空隙时判定失败。
   - **支持 `game_profile.json` 外置配置**：在游戏根目录放置 `game_profile.json`（参见 [`game_profile.example.json`](game_profile.example.json)）即可调整系统栏缩放、热区与脚本提示位，无需重新编译。
2. **多设备画幅自适应与手势交互**（[RfvpGameActivity.java](platform/android/app/src/main/java/com/rfvp/launcher/RfvpGameActivity.java)）：
   - **严格统一的等比画幅映射**：渲染居中、触摸物理像素到虚拟画幅反算、原生叠加控件定位共用同一套 Letterbox 变换公式，适配 20:9 全面屏、16:9 平板等不同设备比例。
   - **隐藏模式（HIDE / CG 鉴赏）专属手势**：双指张合缩放（映射为滚轮事件）、单指拖动平移；仅在隐藏模式下于 16:9 游戏画幅左上角显示醒目的 `← 返回` 按钮，避免遮挡正常阅读且不落入黑边。
   - **系统返回键/手势支持**：发送 `MouseRight + Esc` 脉冲，方便从菜单或隐藏状态一键退出。
3. **直入启动与免导入支持**（[SplashActivity.java](platform/android/app/src/main/java/com/rfvp/launcher/SplashActivity.java)）：
   - 全屏启动声明页，检测到内置数据包（`assets/data.zip`）或手机本地目录时自动跳过启动列表直入游戏；支持无存储权限的一体包首次自解压。
4. **中文文本、字体与性能修复**：
   - 字体 `has_outline()` 空字形过滤与系统 CJK 字体回退，修复中文 GBK 缺字问题。
   - `.chb -> .bch` 自动别名，默认启用 GBK 编码。
   - Android 后台切出时保活引擎实例并静音挂起音频，切回无缝续玩；移除热路径同步写盘诊断代码以保证对话与雪花流畅度。

---

## 轻量化版 APK 使用方法

1. 在 GitHub Releases 下载 `v1.0.0` 中的轻量化版 `星辰恋曲的白色永恒.apk`（仅约 50 MB，不含游戏数据）并安装到 Android（arm64-v8a，Android 9.0+）。
2. 将你自己持有的 PC 版游戏文件夹整个放到手机存储根目录下，例如：
   - `/sdcard/StarWhite` 或 `/sdcard/0StarWhite`
   - `/sdcard/Download/StarWhite` 或 `/sdcard/Games/StarWhite`
3. 首次打开若尚未自动识别，进入导入页授权「所有文件访问」权限并选择游戏目录；识别成功后后续启动将自动经过启动页直入游戏。

---

## 从源码构建（Windows / Android）

### 环境要求
- Rust（已安装 `aarch64-linux-android` target）与 `cargo-ndk`
- Android SDK（`compileSdk 36` / `minSdk 28` / `targetSdk 35` / `NDK 25.2.9519653`）
- JDK 17+（推荐 JDK 21）

### 构建步骤

```powershell
# 1. 编译 arm64-v8a Rust 动态库到 platform/android/app/src/main/jniLibs
cargo ndk -t arm64-v8a -o platform/android/app/src/main/jniLibs build --release -p rfvp --lib

# 2. 打签名 Release APK（轻量化版）
cd platform/android
.\gradlew.bat :app:assembleRelease
```

如需构建自包含数据包的一体包，可将打包好的 `data.zip` 置于 `assets` 路径下并配合 `-PbundleData=true` 构建。

---

## 开源协议与致谢

- 上游引擎：[xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)（采用 **MPL-2.0** 开源协议）。
- 本项目继续遵循 [LICENSE](LICENSE)（MPL-2.0）开源。
