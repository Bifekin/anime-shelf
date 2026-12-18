# Manifest entry points and custom Views are retained by Android's default rules.
# XMP is parsed using namespace-aware DOM; no application models use reflection.

# Native JNI methods (libanimeshelf_fileops.so)
-keep class com.animeshelf.app.LocalFileMove { native <methods>; }
-keep class com.animeshelf.app.VectorSimd { native <methods>; }

# WorkManager persists the worker class name between app versions.
-keep class com.animeshelf.app.LibraryMaintenanceWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ONNX Runtime & Qualcomm QNN JNI callbacks
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn com.qualcomm.qti.**

# Metadata Extractor & BouncyCastle optional desktop/JDK references
-dontwarn com.drew.**
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
