# Third-party notices

Runtime dependencies recorded from the resolved Maven metadata:

| Component | Version | License |
|---|---|---|
| AndroidX ExifInterface, Android Open Source Project | 1.4.1 | Apache License 2.0 |
| metadata-extractor, Drew Noakes and contributors | 2.19.0 | Apache License 2.0 |
| Adobe XMPCore | 6.1.11 | BSD 3-Clause |
| Bouncy Castle Java Cryptography Provider | 1.79 | [Bouncy Castle Licence](licenses/bouncycastle-LICENSE.txt) |
| ONNX Runtime (auto-tagging experiment only) | 1.22.0 | [MIT](licenses/onnxruntime-LICENSE.txt) · [Third-party notices](licenses/onnxruntime-ThirdPartyNotices.txt) |

Upstream license/notice files found in the resolved archives are copied into `licenses/`. Android API classes are supplied by the operating system. JUnit, Robolectric, Gradle and Android Gradle Plugin are development tools; they are not application services and do not give this application network access.

This project references F-Stop Gallery's workflows and XMP interoperability. It does not include F-Stop application code or claim affiliation. Existing AnimeShelf icon assets are retained from the user's prototype.

The auto-tagging experiment can download or import the [quantized Xenova conversion of OpenAI CLIP ViT-B/32](https://huggingface.co/Xenova/clip-vit-base-patch32/blob/6ef1ebc8b0766a7a8d11b146462c99cdf74dd22d/onnx/vision_model_quantized.onnx), under the [CLIP MIT license](licenses/clip-LICENSE.txt). Model weights and sample images are not bundled in the APK.

The assist-tagging experiment can download or import [SmilingWolf's WD ViT Tagger v3](https://huggingface.co/SmilingWolf/wd-vit-tagger-v3), licensed under [Apache License 2.0](licenses/wd-apache-2.0.txt). The app includes an adapted copy of its [ordered output labels](https://huggingface.co/SmilingWolf/wd-vit-tagger-v3/blob/main/selected_tags.csv), omitting IDs and counts and preserving row order.
