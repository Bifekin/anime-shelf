# Manifest entry points and custom Views are retained by Android's default rules.
# XMP is parsed using namespace-aware DOM; no application models use reflection.

# Native JNI methods (libanimeshelf_fileops.so)
-keep class com.animeshelf.app.LocalFileMove { native <methods>; }
-keep class com.animeshelf.app.VectorSimd { native <methods>; }

# Cross-variant reflection hooks (Phase 2 memory trim & mmap vector cache invalidation)
-keep class com.animeshelf.app.imagesearch.ImageSearchModel {
    static void releaseIdle();
}
-keep class com.animeshelf.app.imagesearch.ImageSearchVectorCache {
    static void markDirty();
    static boolean onRecordSaved(android.content.Context, long, com.animeshelf.app.ImageSearchIndex$Features, long, long);
    public static boolean compactNow(android.content.Context, com.animeshelf.app.ImageSearchIndex);
}
-keep class com.animeshelf.app.LibraryMaintenanceWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.animeshelf.app.accel.AcceleratedTagModel {
    public <init>(android.content.Context, com.animeshelf.app.AssistEngine, int, int, java.util.function.Consumer);
}
-keep class com.animeshelf.app.accel.AccelerationPolicy {
    public static void show(android.app.Activity);
    public static void show(android.app.Activity, com.animeshelf.app.AssistEngine);
}

# Dynamic Activity launches by class name across build variants
-keep class com.animeshelf.app.imagesearch.ImageSearchActivity { *; }
-keep class com.animeshelf.app.imagesearch.SimilarImagesActivity { *; }
-keep class com.animeshelf.app.AssistActivity { *; }
-keep class com.animeshelf.app.AutoTagActivity { *; }
-keep class com.animeshelf.app.ModelTasksActivity { *; }
-keep class com.animeshelf.app.ModelManagementActivity { *; }
-keep class com.animeshelf.app.accel.AcceleratorService { *; }

# ONNX Runtime & Qualcomm QNN JNI callbacks
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn com.qualcomm.qti.**

# Metadata Extractor & BouncyCastle optional desktop/JDK references
-dontwarn com.drew.**
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
