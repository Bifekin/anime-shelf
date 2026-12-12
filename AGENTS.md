# 开发交付规则

- 每次完成代码改动和验证后，将本次改动提交到 Git，并推送到仓库对应的 GitHub 远端分支。核对远端已包含本次提交后，再报告交付完成。
- Git 提交作者名按所用 Agent 区分：Codex 使用 `Codex`，邮箱 `<noreply@openai.com>`，Gemini Agent（Antigravity）使用 `Antigravity`，邮箱：`<noreply@google.com>`。仅为当前提交设置作者身份，保留开发者的 Git 全局配置。
- 版本与 APK 命名规则（自本规则写入后的下一次代码改动起生效）：每次修改作为一个单独的 Commit 交付时，必须同步更新版本号与 APK 输出名称：
  - 在 `app/build.gradle` 中递增 `versionCode` 与 `versionName`（若涉及 `autoTag` / `autoTagGpu` / `imageSearch` 等构建变体，同步递增对应变体的 `versionNameSuffix` 与 `androidComponents` 中的 `versionCode`）。
  - 产出 APK 时修改 APK 文件名使其包含当前变体与版本号（如 `AnimeShelf-<buildType>-v<versionName>.apk`），避免与历史 APK 重名覆盖。
- APP 说明同步规则：如果增加一个新的模块、功能或变更核心交互流程，必须将新功能的使用方式、适用范围、具体行为与边界限制同步补充到 APP 说明中（同时更新 `app/src/main/java/com/animeshelf/app/AppGuideActivity.java` 与 `docs/APP指南.md`）。

