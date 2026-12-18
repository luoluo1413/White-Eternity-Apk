# 贡献指南（Contributing）

感谢关注《星辰恋曲的白色永恒》Android 移植版（基于 [xmoezzz/rfvp](https://github.com/xmoezzz/rfvp)）。

## 提交规范

- **严禁上传受版权保护的资源**：请勿在 Issue、PR 或提交历史中附带任何商业游戏本体文件（`*.bin`、`*.wmv`、`*.hcb`、`*.bch` 等）或汉化数据包。
- **严禁提交签名密钥**：请勿提交任何 `.jks` / `.keystore` 或本地密钥配置。
- **遵循开源协议**：本项目沿用上游 MPL-2.0 协议，修改代码时请保留原有协议声明。

## 常见问题与新作品适配

- 若只需为其他 FVP 作品调整右下角系统栏缩放、热区或脚本提示位，优先通过游戏根目录的 `game_profile.json`（参见 [`game_profile.example.json`](../game_profile.example.json)）进行外置配置，避免在通用引擎逻辑中硬编码特定作品参数。

## 本地构建与验证

请参考 [README.md](../README.md) 中的构建步骤：

```powershell
cargo ndk -t arm64-v8a -o platform/android/app/src/main/jniLibs build --release -p rfvp --lib
Set-Location platform/android
.\gradlew.bat :app:assembleRelease
```

提交 PR 前请确认 Release APK 可正常编译，并附上测试机型与 Android 版本。
