# 次元相册（AnimeShelf）模块化架构规范

主线在应用层装配一套全功能产品。正式身份固定为 `com.animeshelf.app`。调试、预览和性能验收与正式数据隔离，按需启用的一次性迁移构建继承旧图搜身份。Gradle 模块保持单向依赖。

## 已落地的 Gradle 多模块拓扑（Wave 6 / P2-5）

```text
:app (Application 入口 + UI / Activities + 变体装配 + WorkManager + 三语资源)
 ├── :core-ai      (AssistEngine, HarukaInput, imagesearch/ImageSearchPixels, imagesearch/SimilarImageMatcher)
 ├── :core-media   (TiledDrawable, VideoSurfaceView, MediaContentObserver, VisualFingerprint, VisualAlignment)
 └── :core-storage (Models, LibrarySchema, TagSearchIndex, SelectionStore, NaturalNames, FolderUtils, StoragePaths, XmpCodec, VectorSimd, security/VaultCrypto, jni/local_file_move.c)
```

| Gradle 模块 | Android Namespace | 依赖范围 | 核心职责 |
| :--- | :--- | :--- | :--- |
| `:core-storage` | `com.animeshelf.core.storage` | 零项目依赖（仅 `bcprov` + NDK JNI） | 数据模型、Schema 与物化索引、内存标签索引、原始数组选集缓存、XMP 编解码、保险箱加密与原生 NEON SIMD (`libanimeshelf_fileops.so`) |
| `:core-media` | `com.animeshelf.core.media` | 仅依赖 `:core-storage`（+ `media3-exoplayer`、`exifinterface`、`metadata-extractor`） | 分片区域解码、Media3 双平面视频视口（SurfaceView / WebM Alpha TextureView）、防抖 MediaStore 监听、视觉指纹与几何对齐 |
| `:core-ai` | `com.animeshelf.core.ai` | 仅依赖 `:core-storage`、`:core-media` | AI 推理引擎元数据、模型输入预处理、静图解码裁切与 LSH 相似图聚类匹配器 |
| `:app` | `com.animeshelf.app` | 依赖 `:core-storage`、`:core-media`、`:core-ai` | Activity/UI 交互壳层、SQLite 仓储编排、后台维护 Worker、ONNX/QNN 运行时装配、三语国际化资源 |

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
