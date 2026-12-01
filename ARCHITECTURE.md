# 次元相册（AnimeShelf）模块化架构规范

本规范对应商用演进计划 `PR-4.1`，定义当前单模块 `com.animeshelf.app` 向五个 Gradle 子模块演进的清晰边界与依赖方向（严格单向依赖，禁止循环引用）。

## 目标模块拓扑

```text
:app (Application 入口 + 变体装配 + 权限/服务声明)
 ├── :feature-gallery  (MainActivity, GalleryActivity, ViewerActivity, MediaGridView, PagedGrid, GlobalSearchActivity)
 ├── :feature-vault    (VaultActivity, VaultMoveJobs)
 ├── :core-ai          (ImageSearchEngine, ImageSearchVectorCache, ImageSearchModel, AssistActivity, AcceleratorService)
 ├── :core-media       (ThumbnailLoader, TiledDrawable, VideoPlayer, MediaAdapter, MediaRecyclerAdapter, MediaScanner)
 └── :core-storage     (AppDatabase, LibrarySchema, LibraryQuery, SidecarManager, FileOperations, FileJobs, VaultCrypto, VectorSimd, local_file_move.c)
```

## 依赖铁律

1. `:core-storage` 不得依赖任何 `Activity`、`View` 或 AI 运行时（`ort`/`qnn`），保证可独立在纯 JVM/Robolectric 下高速单测。
2. `:core-media` 仅依赖 `:core-storage`，所有位图解码、磁盘缓存与视频播放生命周期均受 `GalleryApplication.onTrimMemory(level)` 统一调控。
3. `:core-ai` 仅通过 `ImageSearchIndex` / `AssistStore` 接口与 `:core-storage` 交互，跨变体反射入口（`ImageSearchModel.releaseIdle`、`ImageSearchVectorCache.markDirty`）已在 `proguard-rules.pro` 中显式 `-keep`。
4. `:feature-gallery` 与 `:feature-vault` 严禁直接拼接 SQL 或操作裸磁盘缓存，统一通过 `:core-storage` 与 `:core-media` 暴露的仓储接口调用。
