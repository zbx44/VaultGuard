# ============================================================
# 私语（Siyu）R8 / ProGuard 规则
# 目标：在激进裁剪体积的同时，保证磁盘密文 JSON 与旧版本 100% 兼容
# ============================================================

# 保留注解与内部类信息（kotlinx.serialization 生成的序列化器依赖）
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

# ---------------- kotlinx.serialization ----------------
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 应用自身的 @Serializable 模型（VaultFile / SealedBlob / VaultItem / MediaIndex 等）
# 生成的 $$serializer 与 serializer() 工厂不能被删除或改名，否则无法读写既有密文
-keep,includedescriptorclasses class com.vaultguard.app.**$$serializer { *; }
-keepclassmembers class com.vaultguard.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.vaultguard.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 密文 JSON 以枚举常量名落盘（如 "PASSWORD"、"CARD"），
# 必须保留枚举字段名与 values()/valueOf()，禁止 R8 重命名或枚举优化
-keepclassmembers enum com.vaultguard.app.** {
    *;
}

# ---------------- Media3 / ExoPlayer ----------------
# Media3 各 AAR 自带 consumer ProGuard 规则（反射构造 Renderer / MediaSource 等），构建时会自动合并。
# 自定义解密数据源由 VideoDataSource 直接引用，额外保留其入口成员作为兜底。
-keep class com.vaultguard.app.core.media.VideoDataSource { *; }
