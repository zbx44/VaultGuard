# 保留 kotlinx.serialization 生成的 serializer（用于密文文件格式）
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization._serializationKt
-keep class kotlinx.serialization.json.** { *; }
-keepclassmembers class com.vaultguard.app.core.** {
    @kotlinx.serialization.SerializerFor static ** serializer();
}
-keep class com.vaultguard.app.core.**$$serializer { *; }
