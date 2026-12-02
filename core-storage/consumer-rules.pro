# Native SIMD JNI methods (libanimeshelf_fileops.so)
-keep class com.animeshelf.app.VectorSimd { native <methods>; }

# BouncyCastle optional desktop/JDK references
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
