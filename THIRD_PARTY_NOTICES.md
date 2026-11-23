# Third-party notices

Runtime dependencies recorded from the resolved Maven metadata:

| Component | Version | License |
|---|---|---|
| AndroidX ExifInterface, Android Open Source Project | 1.4.1 | Apache License 2.0 |
| metadata-extractor, Drew Noakes and contributors | 2.19.0 | Apache License 2.0 |
| Adobe XMPCore | 6.1.11 | BSD 3-Clause |
| Bouncy Castle Java Cryptography Provider | 1.79 | [Bouncy Castle Licence](licenses/bouncycastle-LICENSE.txt) |
| ONNX Runtime (CPU auto-tagging experiment) | 1.22.0 | [MIT](licenses/onnxruntime-LICENSE.txt) · [Third-party notices](licenses/onnxruntime-ThirdPartyNotices.txt) |
| ONNX Runtime (Haruka acceleration and image search experiments) | 1.29.0 | [MIT](licenses/accelerated-onnxruntime-LICENSE.txt) · [Notices](licenses/accelerated-onnxruntime-ThirdPartyNotices.txt) |
| Qualcomm ONNX Runtime QNN EP (Haruka acceleration and image search experiments) | 2.7.0 | [MIT](licenses/accelerated-onnxruntime-qnn-LICENSE.txt) · [Notices](licenses/accelerated-onnxruntime-qnn-ThirdPartyNotices.txt) |
| Qualcomm QNN / QAIRT runtime (Haruka acceleration and image search experiments) | 2.51.0 | [Qualcomm license](licenses/accelerated-qualcomm-qnn-runtime-LICENSE.pdf) · [Notices](licenses/accelerated-qualcomm-qnn-runtime-NOTICE.txt) |

Upstream license/notice files found in the resolved archives are copied into `licenses/`. Android API classes are supplied by the operating system. JUnit, Robolectric, Gradle and Android Gradle Plugin are development tools; they are not application services and do not give this application network access.

This project references F-Stop Gallery's workflows and XMP interoperability. It does not include F-Stop application code or claim affiliation. Existing AnimeShelf icon assets are retained from the user's prototype.

The auto-tagging experiment can download or import the [quantized Xenova conversion of OpenAI CLIP ViT-B/32](https://huggingface.co/Xenova/clip-vit-base-patch32/blob/6ef1ebc8b0766a7a8d11b146462c99cdf74dd22d/onnx/vision_model_quantized.onnx), under the [CLIP MIT license](licenses/clip-LICENSE.txt). Model weights and sample images are not bundled in the APK.

The assist-tagging experiment can download or import [SmilingWolf's WD ViT Tagger v3](https://huggingface.co/SmilingWolf/wd-vit-tagger-v3), licensed under [Apache License 2.0](licenses/wd-apache-2.0.txt). The app includes an adapted copy of its [ordered output labels](https://huggingface.co/SmilingWolf/wd-vit-tagger-v3/blob/main/selected_tags.csv), omitting IDs and counts and preserving row order.

The app can also download or import the [Mexes INT8 ONNX export](https://huggingface.co/Mexes/pixai-tagger-v1.0-onnx-fp32-fp16-int8) of [PixAI Tagger v1.0](https://huggingface.co/pixai-labs/pixai-tagger-v1.0) (Apache 2.0). The bundled PixAI output label list is derived from the export's `selected_tags.csv` with IDs and counts removed; output order is retained. Weights are downloaded separately.

The app can download or import [Haruka Tagger Base 448 by KaraKaraWitch](https://huggingface.co/KaraKaraWitch/haruka-tagger/tree/a65f3de8a32da3a40eec6b41bd45b47ad1a1e7be) ([Apache License 2.0](licenses/wd-apache-2.0.txt)). The bundled Haruka vocabulary retains the `idx_to_tag` order and category mapping from `haruka-tagger_metadata.json`; training metadata and weights are omitted.

The acceleration experiment also includes a modified static Haruka graph with folded constants (12.8 MB). Most parameters reference byte ranges in the separately downloaded, checksum-verified original ONNX file. The graph fixes batch size to one and replaces the final Einsum with equivalent matrix operations; its source-model license remains Apache 2.0. See `scripts/prepare_haruka_acceleration.py` for reproducible preparation. It does not include the full original weight file or sample images.

The image search experiment downloads or imports the [Xenova INT8 conversion of Meta DINOv2 ViT-S/14](https://huggingface.co/Xenova/dinov2-small/tree/c2bb04a51fab207c420665f1946016107bffc701) under the [Apache License 2.0](licenses/Apache-2.0.txt). It imports a separately distributed, fixed-input ONNX export of Meta's [SSCD DISC Mixup checkpoint](https://github.com/facebookresearch/sscd-copy-detection#pretrained-models). See `scripts/export_image_search_sscd.py` for the export and the [SSCD MIT notice](app/src/imageSearch/assets/image-search/SSCD-LICENSE.txt).
