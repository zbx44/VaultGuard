# llmcore 对外契约：JNI 入口与独立进程服务
-keep class com.vaultguard.llm.LlmNative {
    static native <methods>;
    *;
}
-keep class com.vaultguard.llm.LlmService { *; }
