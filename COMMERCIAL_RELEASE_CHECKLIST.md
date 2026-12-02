# 次元相册（AnimeShelf）商用发布核对清单

## 1. 正式签名与密钥管理

1. 运行 `.\scripts\generate_release_keystore.ps1` 生成独立商用 `.jks` 签名密钥（**严禁提交至 Git**）。
2. 通过环境变量或本机 `local.properties` 注入签名参数：
   - `ANIME_SHELF_KEYSTORE` / `RELEASE_STORE_FILE`
   - `ANIME_SHELF_STORE_PASSWORD` / `RELEASE_STORE_PASSWORD`
   - `ANIME_SHELF_KEY_ALIAS` / `RELEASE_KEY_ALIAS`
   - `ANIME_SHELF_KEY_PASSWORD` / `RELEASE_KEY_PASSWORD`
3. 从旧开发签名升级到正式商用签名时，提示用户先在「设置 → 备份和还原」导出完整图库备份及 XMP，卸载旧版后再安装正式版还原。

## 2. 模块化架构与多芯片 AI / AAB 分发

- 工程已拆分为 `:core-storage`（SQLite/FTS5/AES-GCM Vault）、`:core-media`（缩略图/TiledDrawable/Media3/AI 元数据与主色调提取）、`:core-ai`（NEON SIMD + LSH 搜图与缓存）、`:app`（UI/导航/业务流程）、`:benchmark`（Macrobenchmark 与 ART Baseline Profiles）。
- 商店分发使用 `.\gradlew.bat bundleImageSearch`（或 `bundleRelease`）产出 `.aab`，已启用 `abi` / `density` / `language` split，并内嵌 `app/src/main/baseline-prof.txt` + `androidx.profileinstaller`。
- 若需面向非骁龙 8 Elite 旗舰机型（如骁龙 8 Gen 2/3）打全量 QNN SoC 包，构建时附加 `-PincludeAllQnnSocs=true`。

## 3. 发布前自动化门禁

- [ ] 核心库单测通过：`.\gradlew.bat :core-storage:testDebugUnitTest :core-media:testDebugUnitTest :core-ai:testDebugUnitTest`
- [ ] 全量应用单测与国际化门禁通过（Windows 建议 `"-Djava.io.tmpdir=C:\tmp"`）：`.\gradlew.bat :app:testDebugUnitTest :app:testImageSearchUnitTest`
- [ ] 10 万张级性能与 Schema SLA 门禁通过：`.\gradlew.bat :app:testDebugUnitTest --tests "com.animeshelf.app.CommercialPerformanceGateTest"`
- [ ] 三语（简体中文 / 英语 / 日语）资源完整性与 Lint 零错误：`.\gradlew.bat :app:lintRelease`
- [ ] R8 混淆、资源裁剪与版本化 APK 产出：`.\gradlew.bat :app:assembleRelease :app:assembleReview :app:assembleImageSearch`
- [ ] Macrobenchmark 模块编译与真机基线验证：
  - 编译校验：`.\gradlew.bat :benchmark:assembleBenchmark`
  - 真机冷启动与 120Hz 滚动帧率验收（冷启动 `< 350ms`，掉帧率 `< 1%`）：`.\gradlew.bat :benchmark:connectedBenchmarkAndroidTest`
- [ ] 一键脱敏诊断包验证：在「设置 → 诊断与崩溃日志 → 导出诊断包」导出 ZIP，核对无本机真实路径与隐私信息。
- [ ] 第三方许可证核对：`THIRD_PARTY_NOTICES.md`、`licenses/`（ONNX Runtime、QNN Runtime、BouncyCastle、Metadata-Extractor、Media3）随包分发合规。
