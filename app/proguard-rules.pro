# Manifest entry points and custom Views are retained by Android's default rules.
# XMP is parsed using namespace-aware DOM; no application models use reflection.

# Native JNI methods (libanimeshelf_fileops.so)
-keep class com.animeshelf.app.LocalFileMove { native <methods>; }
-keep class com.animeshelf.app.VectorSimd { native <methods>; }

# Cross-variant reflection hooks (Phase 2 memory trim & mmap vector cache invalidation)
-keep class com.animeshelf.app.ImageSearchModel {
    static void releaseIdle();
}
-keep class com.animeshelf.app.ImageSearchVectorCache {
    static void markDirty();
}

# Dynamic Activity launches by class name across build variants
-keep class com.animeshelf.app.ImageSearchActivity { *; }
-keep class com.animeshelf.app.SimilarImagesActivity { *; }
-keep class com.animeshelf.app.AssistActivity { *; }
-keep class com.animeshelf.app.AutoTagActivity { *; }
-keep class com.animeshelf.app.ModelTasksActivity { *; }
-keep class com.animeshelf.app.AcceleratorService { *; }

# ONNX Runtime & Qualcomm QNN JNI callbacks
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn com.qualcomm.qti.**

# Metadata Extractor & BouncyCastle optional desktop/JDK references
-dontwarn com.drew.**
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
