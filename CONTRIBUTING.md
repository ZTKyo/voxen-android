# 参与贡献（Contributing to Voxen）

欢迎任何形式的 Issue 反馈、功能建议与 Pull Request！

## 1. 开发与测试

- 环境：JDK 17 + Android SDK 36
- 提交代码前请确保全部 JVM 单元测试与 Debug 包编译通过：

```powershell
# Windows
.\gradlew.bat --no-daemon testDebugUnitTest assembleDebug
```

## 2. 核心设计红线

- **隐私与零中转**：不得引入遥测、统计 SDK 或第三方中转服务器；所有 API Key 必须经 `SecretVault`（AndroidKeyStore）存储。
- **最小权限原则**：无障碍服务严禁监听 `typeViewTextChanged` / `typeWindowContentChanged`；严禁在密码或敏感输入框内录音或写入文本。
- **许可证兼容**：本项目采用 MIT 协议，请勿直接复制 GPL/AGPL 等传染性许可证源码。
- **事实保护**：任何文本后处理优化不得静默篡改用户口述的数字、单位或否定关系。

## 3. 提交 Issue 建议附上

- 手机型号、系统版本（如 HyperOS / OneUI / ColorOS 及 Android 版本）
- 所用 ASR / LLM 引擎与「记录」页里的 6 阶段耗时数据
- 若触发闪退，可直接点击内置崩溃诊断页的「一键复制崩溃日志」粘贴到 Issue 中。
