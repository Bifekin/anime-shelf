# Third-party notices

Selected runtime dependencies of the unified application. Versions refer to the project declarations and their resolved artifacts.

| Component | Version | License |
|---|---|---|
| AndroidX ExifInterface, Android Open Source Project | 1.4.1 | [Apache License 2.0](licenses/exifinterface-LICENSE.txt) |
| AndroidX Media3 ExoPlayer | 1.5.1 | [Apache License 2.0](licenses/Apache-2.0.txt) |
| AndroidX RecyclerView | 1.4.0 | [Apache License 2.0](licenses/Apache-2.0.txt) |
| AndroidX WorkManager | 2.10.0 | [Apache License 2.0](licenses/Apache-2.0.txt) |
| AndroidX ProfileInstaller | 1.4.1 | [Apache License 2.0](licenses/Apache-2.0.txt) |
| metadata-extractor, Drew Noakes and contributors | 2.19.0 | [Apache License 2.0](licenses/Apache-2.0.txt) · [notice](licenses/metadata-extractor-source-notice.txt) |
| Adobe XMPCore | 6.1.11 | [BSD 3-Clause](licenses/xmpcore-BSD-3-Clause.txt) |
| Bouncy Castle Java Cryptography Provider | 1.79 | [Bouncy Castle Licence](licenses/bouncycastle-LICENSE.txt) |
| ONNX Runtime | 1.29.0 | [MIT](licenses/accelerated-onnxruntime-LICENSE.txt) · [Notices](licenses/accelerated-onnxruntime-ThirdPartyNotices.txt) |
| Qualcomm ONNX Runtime QNN EP | 2.7.0 | [MIT](licenses/accelerated-onnxruntime-qnn-LICENSE.txt) · [Notices](licenses/accelerated-onnxruntime-qnn-ThirdPartyNotices.txt) |
| Qualcomm QNN / QAIRT runtime | 2.51.0 | [Qualcomm license](licenses/accelerated-qualcomm-qnn-runtime-LICENSE.pdf) · [Notices](licenses/accelerated-qualcomm-qnn-runtime-NOTICE.txt) |

The repository keeps upstream notices under [licenses](licenses/). The APK carries the model and inference notices in its assets and additional library notices under `assets/notices`. Android API classes are supplied by the operating system. JUnit, Robolectric, Gradle, Android Gradle Plugin and the optional Rust benchmark are development tools. The old ONNX Runtime 1.22 and WD label experiments are no longer active. Their notices are retained for older releases.

This project references F-Stop Gallery's workflows and XMP interoperability. It does not include F-Stop application code or claim affiliation. Existing AnimeShelf icon assets are retained from the user's prototype.

## Optional offline models

The CLIP feature can download or import the [quantized Xenova conversion of OpenAI CLIP ViT-B/32](https://huggingface.co/Xenova/clip-vit-base-patch32/blob/6ef1ebc8b0766a7a8d11b146462c99cdf74dd22d/onnx/vision_model_quantized.onnx), under the [CLIP MIT license](licenses/clip-LICENSE.txt). Model weights and sample images are not bundled in the APK.

The app can download or import the [Mexes INT8 ONNX export](https://huggingface.co/Mexes/pixai-tagger-v1.0-onnx-fp32-fp16-int8/tree/0800778) of [PixAI Tagger v1.0](https://huggingface.co/pixai-labs/pixai-tagger-v1.0) (Apache 2.0). The bundled PixAI output label list is derived from the export's `selected_tags.csv` with IDs and counts removed. Output order is retained. Weights are downloaded separately.

The app can download or import [Haruka Tagger Base 448 by KaraKaraWitch](https://huggingface.co/KaraKaraWitch/haruka-tagger/tree/a65f3de8a32da3a40eec6b41bd45b47ad1a1e7be) ([Apache License 2.0](licenses/Apache-2.0.txt)). The bundled Haruka vocabulary retains the `idx_to_tag` order and category mapping from `haruka-tagger_metadata.json`. The complete weights are acquired separately. The Chinese reference labels are indexed by the same vocabulary.

The full app also includes a modified static Haruka graph with folded constants (12.8 MB). Most parameters reference byte ranges in the separately downloaded, checksum-verified original ONNX file. The graph fixes batch size to one and replaces the final Einsum with equivalent matrix operations. Its source model is licensed under Apache 2.0. See the [external tensor mapping](app/src/autoTagGpu/assets/haruka-qnn.json). It does not include the full original weight file or sample images.

Image search downloads or imports the [Xenova INT8 conversion of Meta DINOv2 ViT-S/14](https://huggingface.co/Xenova/dinov2-small/tree/c2bb04a51fab207c420665f1946016107bffc701) under the [Apache License 2.0](licenses/Apache-2.0.txt). It imports a separately distributed, fixed-input ONNX export of Meta's [SSCD DISC Mixup checkpoint](https://github.com/facebookresearch/sscd-copy-detection#pretrained-models). See `scripts/export_image_search_sscd.py` for the export and the [SSCD MIT notice](app/src/imageSearch/assets/image-search/SSCD-LICENSE.txt).
