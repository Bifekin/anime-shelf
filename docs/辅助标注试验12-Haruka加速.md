# Haruka 加速试验 12

基于试验 11，分支 `experiment/auto-tagging`。CPU 试验 11 和普通 v107 的安装包保留。本次重点是 Haruka Base 448，WD／PixAI 不接入 QNN。

## 安装与使用

- 加速版包名 `com.animeshelf.app.autotag.gpu`，应用名「次元相册·加速试验」，版本 `2.0.11-autotag.12-gpu`，versionCode 118，只打包 ARM64。
- 数据库与 `com.animeshelf.app.autotag` 独立。按用户本次要求，以全新安装、重新授权和扫描为默认流程，不为旧格式增加兼容；正式标注从已保存的同名 XMP 重建，模型候选缓存重新生成。当前格式的图库备份仍可使用。无需卸载原版。
- Haruka 沿用同一份原始模型及校验码；未捆绑完整权重。导入已有 ONNX 即可。加速图引用原文件中的权重字节，不再复制整份权重。
- 在模型任务页或推荐页更多菜单打开「Haruka 加速设置」。默认自动比较，至少 8 张待识别图片时，用前两张热身后对照 CPU、NPU、GPU，再选择后端。缓存已完整命中的批次不会触发重新推理或测速。
- 首次编译每个后端最多等待 180 秒，单张推理最多等待 45 秒；可以离开页面浏览或立即请求暂停。后台任务和完成日志保留实测耗时或失败原因。

## 实现

1. 固定输入为 `1×3×448×448`，常量折叠，去掉动态批维度；用等价矩阵操作替代最后一个 Einsum。保留 RGB、白底、双三次缩放、ImageNet 归一化、98782 项 sigmoid 输出，未重新训练或 INT8 量化。
2. 捆绑的 12,771,710 字节图包含约 12.6 MB 折叠常量，其余 809,321,944 字节初始化数据通过 ONNX external data 偏移引用原始模型。原始 SHA-256：`b28b2297e3b17609ee4f1bb211f4f84906cfa9b35fad7f51a99bd492c774d2f5`；图 SHA-256：`2acb6b781d1b1ec41cad43cce085e7b8c88067e2b7f9820c2760244efffe7ce3`。
3. 加速包的 CPU 路径也复用固定输入图。CPU 试验 11 仍使用原图和 ORT 1.22.0。
4. 加速包使用 ORT 1.29.0、QNN EP 2.7.0、QAIRT 2.51.0。小米 15 Ultra 的 SM8750 明确配置 `soc_model=69`、`htp_arch=79`，NPU 开启 FP16 和 balanced 性能模式。仅保留 v79 的 HTP stub／skeleton；GPU 使用 QNN 的 OpenCL 后端。
5. Native 推理在独立的 `:accelerator` 进程，非导出绑定服务。同 UID 通过 URI 读取图片，只回传压缩分数，不跨 Binder 传递超大输入张量。服务不打开图库数据库。超时、驱动崩溃或错误会结束该进程并回退 CPU；暂停也会终止未完成的加速请求。
6. 每个会话解析实际 ORT Node profile，必须执行过 QNN 内核。自动比较只在热身后计入预处理、推理和进程通信的完整耗时；必须比 CPU 快超过 10%，且样本分数差异通过保护门槛。支持 CPU 混合执行，界面明确标注「NPU＋CPU／GPU＋CPU」。强制试验某后端也不绕过分数／执行检查。
7. 每次仅持有一个大型会话，CPU 在探测前关闭，避免三个模型同时占用内存。通过后的 QNN 编译上下文按模型版本、运行时版本、系统指纹和后端保存在应用目录；下次优先加载，加载失败重新编译。首次选择的样本量较小，后续仍需真实图库评估。
8. 成功、失败和中断状态分开保存。初始化／测速前同步写入标记，异常中断后跳过该后端；主动暂停不拉黑。设置可重新比较，避免无限循环尝试坏驱动。系统更新后按新指纹重新比较。

## 已完成的离线模型对照

环境：Windows Ryzen 5800H、ORT 1.18.0、4 线程、同一批 12 张不同画风的已有测试图。先热身，原始模型和固定图均使用 BASIC 优化。输入预处理相同。

| 项目 | 原始 Haruka | 固定输入图 |
| --- | ---: | ---: |
| 加载耗时 | 1.65 秒 | 1.41 秒 |
| 单图推理中位数 | 1.93 秒 | 1.72 秒 |
| 最大 logit 差异 | — | 0 |
| 最大概率差异 | — | 0 |
| 0.35 门槛候选变化 | — | 0 |

这是一次 PC 对照，CPU 耗时会受机器状态影响，不能代表手机提速幅度。它证明本次图变换在这些样本上保持了原有输出，不能证明手机 FP16 输出完全相同。

## 待真机验收

当前没有连接 Android 手机，尚未证明小米 15 Ultra 上 QNN 能完整运行该模型，也未测得手机 NPU／GPU 的速度、耗电、温度或识别误差。模型包含大量注意力和矩阵算子，QNN 可能部分回退或拒绝建图；若两种后端都未通过，仍使用固定输入 CPU 图。

建议在手机使用同一批至少 100 张新图，分别选择 CPU、NPU、GPU，以模型任务日志记录完整批次时间，留意首次编译与后续运行的区别；抽查角色、画师、普通属性和分级候选，尤其是门槛附近的误报／漏报。再验证浏览时的流畅度、暂停续跑、切后台、故意结束任务进程及新批次读取缓存。不要以加速库可加载或设备具备 NPU 代替实测。

## 本次安装包验证

- API 29／34 共 **85 项定向测试全部通过**：加速策略与设置交互 18 项、辅助标注／索引／缓存／任务 56 项、扩展备份检查 11 项。包含无效浮点结果拒绝缓存、错误分数保护、真实执行内核检查、异常探测标记、Haruka 选图记录保留及新格式往返。
- 初始广泛检查遇到 Windows SQLite 路径问题，改用短临时目录后相关检查通过；完整历史测试集未重新跑完。历史 schema 11 备份恢复和旧弹窗背景类型的断言按本次要求更新，分别检查拒绝旧格式且不修改图库、恢复确认和取消行为。没有为旧格式增加兼容代码。
- `assembleAutoTagGpu`、`lintAutoTagGpu` 通过；CPU 版 `lintAutoTag`、核心流程 56 项及更新后的新格式检查 6 项通过。静态检查仍有项目已有警告，未报告错误。
- APK 签名验证通过、16 KB 对齐检查通过，包内只有 `arm64-v8a`。开发证书 SHA-256：`1c9e8e252b4b2a2744b795170e3c275a3f15ecdcc9c41fe0f41040bbff9058f3`。
- APK 大小：82,115,884 字节；SHA-256：`03e99b6846fd1442ccc63e2f021ae73c3d97d26e561c3b35b0cf821b8cee0f53`。

## 官方参考

- [QNN 执行提供器文档](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md)：动态形状限制、FP16、QNN GPU 与编译上下文。
- [SM8750 芯片识别修复](https://github.com/onnxruntime/onnxruntime-qnn/pull/736)：SM8750 的 SoC 枚举 69、HTP v79、小米系统识别失败原因。
- [Haruka 原模型固定版本](https://huggingface.co/KaraKaraWitch/haruka-tagger/tree/a65f3de8a32da3a40eec6b41bd45b47ad1a1e7be)。

## 构建与复现

在项目根目录：`gradlew.bat assembleAutoTagGpu testAutoTagGpuUnitTest lintAutoTagGpu`。准备图脚本需要 Python、ONNX 1.22、ORT 1.18 和 NumPy；完整原模型须另行准备。`scripts/prepare_haruka_acceleration.py <原始ONNX> <输出目录>` 会校验原模型、生成图并验证外部权重可以加载；`scripts/verify_haruka_acceleration.py <原PC测试目录> <生成图>` 读取现有只读测试素材核对数值。
