# 开发交付规则

- 每次完成代码改动和验证后，将本次改动提交到 Git，并推送到仓库对应的 GitHub 远端分支。核对远端已包含本次提交后，再报告交付完成。
- Git 提交作者名按所用 Agent 区分：Codex 使用 `Codex`，邮箱 `<noreply@openai.com>`，Gemini Agent（Antigravity）使用 `Antigravity`，邮箱：`<noreply@google.com>`。仅为当前提交设置作者身份，保留开发者的 Git 全局配置。
- 从 2.0.128 起统一按全功能产品交付。正式应用 ID 固定为 `com.animeshelf.app`。debug、preview、benchmark 分别使用独立后缀。应用显示名固定为「次元相册」，开发、预览与基准版保留用途后缀。推荐模型使用 Haruka Base 448，必须保留离线中英词典、模型标签中文翻译和译名搜索。以图搜图与相似图片使用 DINOv2 和 SSCD。CPU、GPU、NPU 由运行时选择，所有常规构建使用相同的完整模型标注、图搜和堆叠功能，不再单独维护基础版、autoTag、autoTagGpu 或 imageSearch 产品。
- 每次独立代码提交都在 `app/build.gradle` 递增统一的 `versionCode` 与 `versionName`。3.0.0 的版本码为 291，后续从已交付的最大版本码继续递增，禁止重置或复用。实验分支使用 `3.1.0-alpha.N`，候选版使用 `3.1.0-rc.N`，验收通过后才使用 `3.1.0`。各分支提交前核对已占用的版本码，构建类型共享版本码。算法对照实验可在同一提交内完成，核心功能可验收时再归档预览包，无需为每个参数组合打包。
- APK 统一命名为 `AnimeShelf-<buildType>-v<versionName>-<versionCode>-<abi>.apk`。手机默认 arm64-v8a，模拟器 x86_64 另包。交付前归档并核对应用 ID、版本、签名和 SHA-256，不覆盖历史产物。正式 release 只用独立的正式密钥，不得回退到调试签名，禁止把私钥、密码及本机签名配置提交入库。
- 一次性 migration 仅用于从 `com.animeshelf.app.imagesearch` 原地升级并迁出，沿用旧签名并核对证书。正式版在独立身份下接收。验收前不得清空、卸载源应用或覆盖已有目标库。完成交接后停止交付迁移包，不产生第二条产品线。
- 性能模式默认为均衡，允许手动选择浏览优先或处理优先。各模式均须遵守内存、温控、隐私及文件与元数据完整性约束。
- APP 说明同步规则：如果增加一个新的模块、功能或变更核心交互流程，必须将新功能的使用方式、适用范围、具体行为与边界限制同步补充到 APP 说明中（同时更新 `app/src/main/java/com/animeshelf/app/AppGuideActivity.java` 与 `docs/APP指南.md`）。
