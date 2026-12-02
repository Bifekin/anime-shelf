# 次元相册（AnimeShelf）模块化架构规范

本规范对应商用演进计划 `PR-4.1`，定义当前单模块 `com.animeshelf.app` 向五个 Gradle 子模块演进的清晰边界与依赖方向（严格单向依赖，禁止循环引用）。

## 已落地的 Java 功能子包边界

在保持 `review` / `autoTag` / `autoTagGpu` / `imageSearch` 源码变体边界与 115+ Robolectric 测试兼容的前提下，已将核心高内聚功能模块拆分到独立 Java 子包，消除原平铺 `com.animeshelf.app` 命名空间耦合：

| 子包 | 源码变体 | 核心职责与包含类 |
| :--- | :--- | :--- |
| `com.animeshelf.app.security` | `main` | 应用锁与保险箱底层加密：`AppLockManager`, `AppLockActivity`, `VaultCrypto`, `VaultDeviceKey` |
| `com.animeshelf.app.rename` | `main` | 批量重命名模板与交互：`RenameSpec`, `RenamePlan`, `RenameDialog`, `BatchRenameActivity` |
| `com.animeshelf.app.grid` | `main` | 现代化 RecyclerView 网格视图：`MediaRecyclerAdapter`, `MediaRecyclerView` |
| `com.animeshelf.app.imagesearch` | `autoTag` / `imageSearch` | 以图搜图、相似图聚类与无损 ASV2 内存映射向量缓存：`ImageSearchVectorCache`, `ImageSearchPixels`, `ImageSearchModel`, `ImageSearchEngine`, `ImageSearchGrid`, `ImageSearchPreview`, `ImageSearchService`, `ImageSearchActivity`, `ImageSearchPickerActivity`, `SimilarImageMatcher`, `SimilarImageClusters`, `SimilarImagesActivity` |
| `com.animeshelf.app.accel` | `autoTagGpu` / `imageSearch` | QNN/GPU 独立进程硬件加速与基准策略：`QnnProfile`, `HarukaGraph`, `AcceleratorClient`, `AccelerationPolicy`, `AcceleratorService`, `AcceleratedTagModel` |

### ASV2 内存映射向量缓存设计（`imagesearch/ImageSearchVectorCache`）

- 针对全库检索场景采用变长无损 `ASV2`（Magic `0x41535632`）格式，保存完整 `summary`（144 字节基础头 + 全部多尺度角点 band 哈希）、128-bit 摘要双字哈希、384D DINO 全局向量与 512D SSCD 副本向量，并通过记录偏移表提供 O(1) 顺序与随机访问。
- 通过 `ImageSearchIndex.activeVectorSignature()` 聚合 `COUNT(*)`、`MAX(id)`、`SUM(id)`、`SUM(bytes)`、`SUM(modified)` 校验活跃索引快照，配合代际缓存文件名，在文件复制/新增/修改后自动触发无阻塞原子重建。

## 目标多模块拓扑（Gradle 子模块演进路线）

```text
:app (Application 入口 + 变体装配 + 权限/服务声明)
 ├── :feature-gallery  (MainActivity, GalleryActivity, ViewerActivity, MediaGridView, PagedGrid, GlobalSearchActivity, grid/*, rename/*)
 ├── :feature-vault    (VaultActivity, VaultMoveJobs, security/*)
 ├── :core-ai          (imagesearch/*, accel/*, AssistActivity, AutoTagActivity)
 ├── :core-media       (ThumbnailLoader, TiledDrawable, VideoPlayer, MediaAdapter, MediaScanner)
 └── :core-storage     (AppDatabase, LibrarySchema, LibraryQuery, SidecarManager, FileOperations, FileJobs, VectorSimd, local_file_move.c)
```

## 依赖铁律

1. `:core-storage` 不得依赖任何 `Activity`、`View` 或 AI 运行时（`ort`/`qnn`），保证可独立在纯 JVM/Robolectric 下高速单测。
2. `:core-media` 仅依赖 `:core-storage`，所有位图解码、磁盘缓存与视频播放生命周期均受 `GalleryApplication.onTrimMemory(level)` 统一调控。
3. `:core-ai` 仅通过 `ImageSearchIndex` / `AssistStore` 接口与 `:core-storage` 交互，跨变体反射入口（`imagesearch.ImageSearchModel.releaseIdle`、`imagesearch.ImageSearchVectorCache.markDirty`、`accel.AcceleratedTagModel`、`accel.AccelerationPolicy.show`）已在 `proguard-rules.pro` 中显式 `-keep`。
4. `:feature-gallery` 与 `:feature-vault` 严禁直接拼接 SQL 或操作裸磁盘缓存，统一通过 `:core-storage` 与 `:core-media` 暴露的仓储接口调用。
