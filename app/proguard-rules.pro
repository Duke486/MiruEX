# ==============================================================================
# ProGuard / R8 规则 — MiruEX (MediaLib-VR)
# ==============================================================================
# 设计原则：
# 1. 严格基于 AAR/JAR 官方 consumer proguard rules、JNI 符号与公开 API 规范编写；
# 2. 避免过度宽泛的整包 -keep，确保 R8 能充分裁剪 material-icons-extended（实测仅用 69 个图标）、
#    Meta Spatial SDK 未使用模块与业务侧死代码；
# 3. 所有跨 JNI / 反射 / 序列化入口均提供精准、可追溯的保留规则。
# ==============================================================================

# ------------------------------------------------------------------------------
# 1. 基础字节码属性、堆栈可读性与通用 JNI / Parcelable 保护
# ------------------------------------------------------------------------------
# 保留注解（kotlinx.serialization / Compose / Meta @DoNotStrip）、泛型签名与内部类元数据；
# 保留行号表并将源文件名统一重命名为 SourceFile，兼顾崩溃定位与构建脱敏。
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# 通用 JNI 保护：防止 native 方法名及其参数/返回值描述符中的类被混淆或移除
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Parcelable CREATOR 保护（兼容 SDK 内部如 com.meta.spatial.channels.ChannelId/ChannelRef 等 Parcelable）
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# ------------------------------------------------------------------------------
# 2. Meta Spatial SDK 0.15.0 (SDK / Toolkit / VR / ISDK / Compose)
# ------------------------------------------------------------------------------
# 说明：meta-spatial-sdk-0.15.0.aar 已内置 18.5KB 官方 consumer proguard.txt，覆盖：
# - @DoNotStrip / @DoNotStripNative 类、构造器、成员、枚举及静态 native 方法；
# - @HoldsNativeHandle 包装类 finalize() 及持有 native 句柄的字段（防死存储消除导致提前 GC）；
# - Activity 的 C++ JNI 回调（onVRReady / onVRPause / onRecenter / internalOnSessionStateChanged /
#   onHMDMounted / onHMDUnmounted / setBaseHref）与 SpatialHostCallbacks / DataModel.nativeDeleteCallback；
# - ComponentBase 子类的 Companion / static int id / static int **Id；
# - com.meta.spatial.toolkit.**Loader 反射构造器、SDK 枚举 values()/valueOf() 与 **.R$id。
# 官方 proguard.txt 明确建议避免整包 `-keep class com.meta.spatial.** { *; }`，以允许 R8 裁剪未用模块。
#
# 以下为未自带 proguard.txt 的附属模块（meta-spatial-sdk-isdk / vr / toolkit）补充精准加固：

# libMetaSpatialSDKIsdk.so 直接绑定的 JNI 桥接类（虽带 @DoNotStripNative，此处做双保险）
-keep,includedescriptorclasses class com.meta.spatial.isdk.IsdkSystemNativeApi { *; }

# libMetaSpatialSDKIsdk.so 通过 FindClass/GetStaticIntField 访问的 ISDK ECS 组件
-keep class com.meta.spatial.isdk.Isdk* extends com.meta.spatial.core.ComponentBase {
    public static ** Companion;
    static int id;
    static int **Id;
}

# 保留自定义及 SDK 活跃 SystemBase 子类类名（仅 keepnames，不阻止未用 System 被裁剪），便于 SystemManager/日志追踪
-keepnames class * extends com.meta.spatial.core.SystemBase

# 抑制 Meta Quest / Horizon OS 仅编译期或设备侧系统类（如 AugmentSupportedAPI / VrosBuild / horizonos）告警
-dontwarn com.meta.spatial.**
-dontwarn vros.os.**
-dontwarn horizonos.**

# ------------------------------------------------------------------------------
# 3. Kotlinx Serialization (1.8.1) — 精准注解驱动规则
# ------------------------------------------------------------------------------
# 说明：kotlinx-serialization-core-jvm-1.8.1.jar 已自带 kotlinx-serialization-common.pro 与
# kotlinx-serialization-r8.pro。以下规则按 @Serializable 精准覆盖全部 DTO / 内部私密载荷
# （含 LanConfigServer$LanConfigPayload、DoubaoStreamingAsrProtocol、HomePageSnapshot、
# Emby/TMDB/AI/WebDAV/Domain 模型）及可序列化枚举，同时避免整包 -keep 业务 Repository/Client。

-keep,includedescriptorclasses class com.spatialmedia.**$$serializer { *; }

-if @kotlinx.serialization.Serializable class com.spatialmedia.**
-keepclassmembers class <1> {
    static <1>$Companion Companion;
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

-if @kotlinx.serialization.Serializable class com.spatialmedia.** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

# R8 full mode 下保留 @Serializable 枚举常量与 values()/valueOf()，确保 JSON 枚举编解码与 @SerialName 正常
-keepclassmembers @kotlinx.serialization.Serializable class com.spatialmedia.** extends java.lang.Enum {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ------------------------------------------------------------------------------
# 4. Media3 (1.9.0) & Jellyfin FFmpeg 音频解码扩展 (media3-ffmpeg-decoder:1.9.0+1)
# ------------------------------------------------------------------------------
# 说明：media3-exoplayer / media3-common / media3-datasource / media3-extractor / media3-ffmpeg-decoder
# 均自带官方 consumer rules。注意 Jellyfin FFmpeg AAR 实际包名为 androidx.media3.decoder.ffmpeg.*
# （而非 org.jellyfin.media3.ffmpeg.*）。

# DefaultRenderersFactory 通过 Class.forName 反射实例化扩展解码器，且 libffmpegJNI.so 通过 JNI 访问
# FfmpegAudioDecoder（含私有回调 growOutputBuffer）、FfmpegLibrary 及 SimpleDecoderOutputBuffer。
-keep,includedescriptorclasses class androidx.media3.decoder.ffmpeg.** { *; }
-keepnames class androidx.media3.decoder.SimpleDecoderOutputBuffer
-dontwarn androidx.media3.decoder.ffmpeg.**

# [关键防崩溃] ass-media:0.5.1 的 AssMatroskaExtractor 在 <clinit> 中硬编码反射访问
# MatroskaExtractor.extractorOutput 与 MatroskaExtractor.subtitleSample（且 ass-media 的 proguard.txt 为空）。
# 缺少本规则将导致 Release 包播放任何 MKV 时抛出 ExceptionInInitializerError(NoSuchFieldException)。
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    *** extractorOutput;
    *** subtitleSample;
}

# ------------------------------------------------------------------------------
# 5. libass-android (io.github.peerless2012:ass-kt:0.5.1 & ass-media:0.5.1)
# ------------------------------------------------------------------------------
# ass-kt 自带规则仅保留 Ass/AssEvent/AssFrame/AssRender/AssTex/AssTrack，补充 AssTexType 枚举与 Companion；
# libasskt.so 通过 JNI FindClass/GetFieldID/NewObject 直接构造和读写这些类。
-keep,includedescriptorclasses class io.github.peerless2012.ass.* { *; }
-keepclassmembers class io.github.peerless2012.ass.AssTexType {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# [关键防崩溃] SpatialPlaybackEngine.kt 通过反射读取 AssHandler.availableTracks 管理多轨道生命周期
-keepclassmembers class io.github.peerless2012.ass.media.AssHandler {
    private final java.util.Map availableTracks;
}

-dontwarn io.github.peerless2012.ass.**

# ------------------------------------------------------------------------------
# 6. Coil 3 (3.2.0) / OkHttp (4.12.0) / Coroutines (1.10.2)
# ------------------------------------------------------------------------------
# 说明：
# - OkHttp 4.12.0 自带 META-INF/proguard/okhttp3.pro（含 PublicSuffixDatabase 与平台 -dontwarn）；
# - kotlinx-coroutines-android/core 1.10.2 自带官方 R8 规则（保留 volatile AFU 字段并裁剪 DebugKt）；
# - Coil 3 coil-core 自带 -dontwarn coil3.PlatformContext，coil-network-okhttp 通过 ServiceLoader 注册。
-keep class * implements coil3.util.FetcherServiceLoaderTarget {
    <init>();
}
-keep class * implements coil3.util.DecoderServiceLoaderTarget {
    <init>();
}
-dontwarn okio.**

# ------------------------------------------------------------------------------
# 7. Release 构建日志裁剪（仅裁剪调试级 Log.v/d/i，保留 Log.w/e 以利异常定位）
# ------------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
