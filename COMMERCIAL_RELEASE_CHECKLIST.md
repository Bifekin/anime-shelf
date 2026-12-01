# 次元相册（AnimeShelf）商用发布核对清单

## 1. 正式签名与密钥管理（PR-4.2）

1. 运行 `.\scripts\generate_release_keystore.ps1` 生成独立商用 `.jks` 签名密钥（**严禁提交至 Git**）。
2. 通过环境变量或本机 `local.properties` 注入签名参数：
   - `ANIME_SHELF_KEYSTORE` / `RELEASE_STORE_FILE`
   - `ANIME_SHELF_STORE_PASSWORD` / `RELEASE_STORE_PASSWORD`
   - `ANIME_SHELF_KEY_ALIAS` / `RELEASE_KEY_ALIAS`
   - `ANIME_SHELF_KEY_PASSWORD` / `RELEASE_KEY_PASSWORD`
3. 从旧开发签名升级到正式商用签名时，提示用户先在「设置 → 备份和还原」导出完整图库备份及 XMP，卸载旧版后再安装正式版还原。

## 2. 多芯片 AI 与 AAB 分发

- 商店分发使用 `.\gradlew.bat bundleImageSearch`（或 `bundleRelease`）产出 `.aab`，已启用 `abi` / `density` / `language` split。
- 若需面向非骁龙 8 Elite 旗舰机型（如骁龙 8 Gen 2/3）打全量 QNN SoC 包，构建时附加 `-PincludeAllQnnSocs=true`。

## 3. 发布前自动化门禁（PR-4.3）

- [ ] 全量单测通过（Windows 建议 `-Djava.io.tmpdir=C:\tmp`）：`.\gradlew.bat testDebugUnitTest testImageSearchUnitTest`
- [ ] 性能门禁通过：`.\gradlew.bat testDebugUnitTest --tests "com.animeshelf.app.CommercialPerformanceGateTest"`
- [ ] R8 混淆与资源裁剪构建通过：`.\gradlew.bat assembleRelease lintRelease`
- [ ] 第三方许可证核对：`THIRD_PARTY_NOTICES.md`、`licenses/`（ONNX Runtime、QNN Runtime、BouncyCastle、Metadata-Extractor）随包分发合规，项目主体许可证已在根目录补充确认。
