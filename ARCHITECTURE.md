# 次元相册（AnimeShelf）模块化架构规范

主线运行同一套完整功能。正式身份为 `com.animeshelf.app`，调试、预览和基准构建使用独立后缀，图库相互隔离。

## 运行时与发布边界

| 层次 | 职责 |
|---|---|
| 应用启动 | [MainActivity](app/src/main/java/com/animeshelf/app/MainActivity.java) 直接打开本应用的图库。已有数据库的升级和恢复检查仍走原启动流程。[后台维护](app/src/main/java/com/animeshelf/app/LibraryMaintenanceWorker.java) 只处理已经存在的图库。 |
| 持久化 | [AppDatabase](app/src/main/java/com/animeshelf/app/AppDatabase.java) 管理库结构与版本。[LibraryBackup](app/src/main/java/com/animeshelf/app/LibraryBackup.java) 负责用户明确发起的 V4 备份还原，会校验隐藏记录。[FolderMigration](app/src/main/java/com/animeshelf/app/FolderMigration.java) 只负责目录映射。应用更新不复制或重写原文件。 |
| 功能装配 | [app/build.gradle](app/build.gradle) 定义统一版本、构建身份、ABI 和依赖。历史命名的 `autoTag`、`autoTagGpu` 与 `imageSearch` 目录提供共享代码和资源。CPU、GPU、NPU 在运行时选择。 |
| 发行 | [distribution.gradle](app/distribution.gradle) 生成第三方许可资源，按 ABI 命名 APK，校验签名、原生库与资源，拒绝覆盖不同内容的同名归档。仅构建侧读取[正式证书指纹](app/distribution-certificates.properties)。[发布脚本](scripts/release.ps1) 在本地向构建进程提供签名配置。 |

## Gradle 模块与测试范围

```text
:app (Application 入口 + UI / Activities + 变体装配 + WorkManager + 中文界面及离线词典)
 ├── :core-ai      (AssistEngine, HarukaInput, imagesearch/ImageSearchPixels, imagesearch/SimilarImageMatcher)
 ├── :core-media   (TiledDrawable, VideoSurfaceView, MediaContentObserver, VisualFingerprint, VisualAlignment)
 └── :core-storage (Models, LibrarySchema, TagSearchIndex, SelectionStore, NaturalNames, FolderUtils, StoragePaths, XmpCodec, VectorSimd, security/VaultCrypto, jni/local_file_move.c)
```

| Gradle 模块 | Android Namespace | 依赖范围 | 核心职责 |
| :--- | :--- | :--- | :--- |
| `:core-storage` | `com.animeshelf.core.storage` | 零项目依赖（仅 `bcprov` + NDK JNI） | 数据模型、Schema 与物化索引、内存标签索引、原始数组选集缓存、XMP 编解码、保险箱加密与原生 NEON SIMD (`libanimeshelf_fileops.so`) |
| `:core-media` | `com.animeshelf.core.media` | 仅依赖 `:core-storage`（+ `media3-exoplayer`、`exifinterface`、`metadata-extractor`） | 分片区域解码、Media3 双平面视频视口（SurfaceView / WebM Alpha TextureView）、防抖 MediaStore 监听、视觉指纹与几何对齐 |
| `:core-ai` | `com.animeshelf.core.ai` | 仅依赖 `:core-storage`、`:core-media` | AI 推理引擎元数据、模型输入预处理、静图解码裁切与 LSH 相似图聚类匹配器 |
| `:app` | `com.animeshelf.app` | 依赖 `:core-storage`、`:core-media`、`:core-ai` | Activity/UI 交互壳层、SQLite 仓储编排、后台维护 Worker、ONNX/QNN 运行时装配、简体中文界面资源和独立的标签译文 |
| `:benchmark` | `com.animeshelf.benchmark` | 独立 Android 测试包，只针对 `com.animeshelf.app.benchmark` 采集启动、滚动及 ART 配置。合成数据入口和可选向量对照仅在应用的基准变体中装配。 |

## 已落地的 Java 功能子包边界

| 子包 | 源码位置 | 核心职责与包含类 |
| :--- | :--- | :--- |
| `com.animeshelf.app.security` | `:core-storage` + `:app` | 应用锁与保险箱底层加密：`VaultCrypto`（`:core-storage`）、`AppLockManager`, `AppLockActivity`, `VaultDeviceKey` |
| `com.animeshelf.app.rename` | `:app` | 批量重命名模板与交互：`RenameSpec`, `RenamePlan`, `RenameDialog`, `BatchRenameActivity` |
| `com.animeshelf.app.grid` | `:app` | 120Hz `RecyclerView` 网格视图：`MediaRecyclerAdapter`, `MediaRecyclerView` |
| `com.animeshelf.app.imagesearch` | `:core-ai` + `:app` （共用图搜源目录） | 以图搜图、相似图聚类与无损 ASV3 内存映射向量缓存：`ImageSearchPixels`, `SimilarImageMatcher`（`:core-ai`）、`ImageSearchVectorCache`, `ImageSearchModel`, `ImageSearchEngine`, `ImageSearchGrid`, `ImageSearchPreview`, `ImageSearchService`, `ImageSearchActivity`, `ImageSearchPickerActivity`, `SimilarImageClusters`, `SimilarImagesActivity` |
| `com.animeshelf.app.accel` | `:app` （共用加速源目录） | QNN/GPU 独立进程硬件加速与基准策略：`QnnProfile`, `HarukaGraph`, `AcceleratorClient`, `AccelerationPolicy`, `AcceleratorService`, `AcceleratedTagModel` |

### ASV3 内存映射向量缓存设计（`imagesearch/ImageSearchVectorCache`）

- 针对全库检索场景采用预归一化变长无损 `ASV3`（Magic `0x41535633`）格式，保存完整 `summary`（144 字节基础头 + 全部多尺度角点 band 哈希）、128-bit 摘要双字哈希、384D DINO 全局向量、512D SSCD 副本向量与预计算 `invNorm`，由 `:core-storage` 中的 `VectorSimd.scanAsv2Batch`（Native NEON）直接整块扫描，并辅以增量 Delta Log 与 256 桶 IVF 粗排。

## 大图库浏览与后台预算

- 只在图库修订、可见性、排序和作用域都相符时复用进程内浏览索引。图库折叠索引按时间排序时可分开读散图和有效堆叠。全局搜索有受限的只读首页预览。选集和实际操作仍以完整结果为准。
- `IndexWindow` 限制进程中额外游标窗口的使用。完整结果在同一窗口内时，网格和目录共用 `CursorRows` 顺序读取器。窗口不足、压力状态或其他游标沿用系统分段读取与校验。标签只在明确的必选关系中选择候选驱动表。
- `PerformanceBudget` 记录短时交互、活动任务、温度、电源及内存信号，在解码前或分批读取之间调整预取与后台准备。应用的三种模式共用业务逻辑、校验和恢复边界，详见 [APP 指南](docs/APP指南.md)。
- ASV3 的记录边界由 Java 与 C 在读取前核对。IVF v2 绑定主文件代次与分桶内容摘要。缓存异常时重建或重新读取 SQLite。Rust 只在基准包显式启用，可复现 [向量对照](docs/工作版2.0.135向量计算对照验证.md)。生产检索保留 C／NEON 及 Java 回退。

## 编译期依赖铁律

1. `:core-storage` 严禁依赖任何 `Activity`、`View`、媒体解码或 AI 运行时（`ort`/`qnn`），可独立通过 `:core-storage:testDebugUnitTest` 高速验证。
2. `:core-media` 仅依赖 `:core-storage`，不得反向依赖 `:core-ai` 或 `:app`。
3. `:core-ai` 仅依赖 `:core-storage` 与 `:core-media` 两个项目模块。由 `:app` 装配 ONNX/QNN 和图搜运行时。启动路径保持延迟加载，跨进程、原生方法与运行时反射入口由混淆规则保护。
4. 各子模块自带 `consumer-rules.pro`，R8 发布构建自动合并所有模块的混淆保留规则。
