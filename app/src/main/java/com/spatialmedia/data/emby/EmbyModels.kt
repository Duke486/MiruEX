package com.spatialmedia.data.emby

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class EmbyAuthRequest(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val pw: String
)

@Serializable
data class EmbyAuthResponse(
    @SerialName("User") val user: EmbyUserDto,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String? = null
)

@Serializable
data class EmbyUserDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("ServerId") val serverId: String? = null
)

@Serializable
data class EmbyItemsResponse(
    @SerialName("Items") val items: List<EmbyItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
    @SerialName("StartIndex") val startIndex: Int = 0
)

@Serializable
data class EmbyItemDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("Type") val type: String = "",
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("CommunityRating") val communityRating: Float? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("UserData") val userData: EmbyUserDataDto? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @SerialName("ParentThumbItemId") val parentThumbItemId: String? = null,
    @SerialName("ParentThumbImageTag") val parentThumbImageTag: String? = null,
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropImageTags: List<String> = emptyList(),
    @SerialName("MediaSources") val mediaSources: List<EmbyMediaSourceDto> = emptyList(),
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("PartCount") val partCount: Int? = null,
    @SerialName("LocationType") val locationType: String? = null,
    @SerialName("IsMissing") val isMissing: Boolean = false
)

@Serializable
data class EmbyUserDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0L,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("IsFavorite") val isFavorite: Boolean = false
)

@Serializable
data class EmbyMediaSourceDto(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Protocol") val protocol: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("DirectStreamUrl") val directStreamUrl: String? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("ETag") val etag: String? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = true,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean = true,
    @SerialName("SupportsTranscoding") val supportsTranscoding: Boolean = false,
    @SerialName("IsRemote") val isRemote: Boolean = false,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("RequiredHttpHeaders") val requiredHttpHeaders: Map<String, String> = emptyMap(),
    @SerialName("MediaStreams") val mediaStreams: List<EmbyMediaStreamDto> = emptyList()
)

@Serializable
data class EmbyMediaStreamDto(
    @SerialName("Type") val type: String = "",
    @SerialName("Index") val index: Int = 0,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("CodecTag") val codecTag: String? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("Level") val level: Double? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("AspectRatio") val aspectRatio: String? = null,
    @SerialName("AverageFrameRate") val averageFrameRate: Float? = null,
    @SerialName("RealFrameRate") val realFrameRate: Float? = null,
    @SerialName("BitRate") val bitRate: Long? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("VideoRange") val videoRange: String? = null,
    @SerialName("ColorSpace") val colorSpace: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("ChannelLayout") val channelLayout: String? = null,
    @SerialName("SampleRate") val sampleRate: Int? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
    @SerialName("DeliveryMethod") val deliveryMethod: String? = null,
    @SerialName("Path") val path: String? = null
)

@Serializable
data class EmbyDirectPlayProfile(
    @SerialName("Container") val container: String,
    @SerialName("Type") val type: String = "Video",
    @SerialName("VideoCodec") val videoCodec: String? = null,
    @SerialName("AudioCodec") val audioCodec: String? = null
)

@Serializable
data class EmbySubtitleProfile(
    @SerialName("Format") val format: String,
    @SerialName("Method") val method: String = "External"
)

@Serializable
data class EmbyTranscodingProfile(
    @SerialName("Container") val container: String = "ts",
    @SerialName("Type") val type: String = "Video",
    @SerialName("VideoCodec") val videoCodec: String = "h264,hevc",
    @SerialName("AudioCodec") val audioCodec: String = "aac,mp3,ac3",
    @SerialName("Protocol") val protocol: String = "hls",
    @SerialName("Context") val context: String = "Streaming",
    @SerialName("BreakOnNonKeyFrames") val breakOnNonKeyFrames: Boolean = true
)

@Serializable
data class EmbyDeviceProfile(
    @SerialName("Name") val name: String = "MiruEX-Quest",
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long = 140_000_000L,
    @SerialName("MaxStaticBitrate") val maxStaticBitrate: Long = 140_000_000L,
    @SerialName("DirectPlayProfiles") val directPlayProfiles: List<EmbyDirectPlayProfile> = emptyList(),
    @SerialName("TranscodingProfiles") val transcodingProfiles: List<EmbyTranscodingProfile> = emptyList(),
    @SerialName("SubtitleProfiles") val subtitleProfiles: List<EmbySubtitleProfile> = emptyList()
) {
    companion object {
        fun permissiveDirectPlay(): EmbyDeviceProfile = EmbyDeviceProfile(
            directPlayProfiles = listOf(
                // 通配 DirectPlayProfile（对齐主流媒体客户端标准）：
                // videoCodec / audioCodec 置空，避免漏写 pcm_s24le / dca / truehd / mpeg4 等编码名被服务端拒绝直连
                EmbyDirectPlayProfile(
                    container = "",
                    type = "Video",
                    videoCodec = null,
                    audioCodec = null
                ),
                EmbyDirectPlayProfile(
                    container = "mkv,mp4,m4v,mov,avi,ts,m2ts,webm,flv,wmv,asf,strm,mpegts,ogv,3gp",
                    type = "Video",
                    videoCodec = null,
                    audioCodec = null
                )
            ),
            transcodingProfiles = listOf(
                EmbyTranscodingProfile()
            ),
            subtitleProfiles = listOf(
                EmbySubtitleProfile(format = "srt", method = "External"),
                EmbySubtitleProfile(format = "subrip", method = "External"),
                EmbySubtitleProfile(format = "ass", method = "External"),
                EmbySubtitleProfile(format = "ssa", method = "External"),
                EmbySubtitleProfile(format = "vtt", method = "External"),
                EmbySubtitleProfile(format = "webvtt", method = "External"),
                EmbySubtitleProfile(format = "ttml", method = "External"),
                EmbySubtitleProfile(format = "pgssub", method = "External"),
                EmbySubtitleProfile(format = "sup", method = "External"),
                EmbySubtitleProfile(format = "pgs", method = "External"),
                EmbySubtitleProfile(format = "srt", method = "Embed"),
                EmbySubtitleProfile(format = "subrip", method = "Embed"),
                EmbySubtitleProfile(format = "ass", method = "Embed"),
                EmbySubtitleProfile(format = "ssa", method = "Embed"),
                EmbySubtitleProfile(format = "vtt", method = "Embed"),
                EmbySubtitleProfile(format = "webvtt", method = "Embed"),
                EmbySubtitleProfile(format = "ttml", method = "Embed"),
                EmbySubtitleProfile(format = "mov_text", method = "Embed"),
                EmbySubtitleProfile(format = "tx3g", method = "Embed"),
                EmbySubtitleProfile(format = "pgssub", method = "Embed"),
                EmbySubtitleProfile(format = "dvdsub", method = "Embed"),
                EmbySubtitleProfile(format = "dvbsub", method = "Embed")
            )
        )
    }
}

@Serializable
data class EmbyPlaybackInfoRequest(
    @SerialName("UserId") val userId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long = 140_000_000L,
    @SerialName("IsPlayback") val isPlayback: Boolean = true,
    @SerialName("EnableDirectPlay") val enableDirectPlay: Boolean = true,
    @SerialName("EnableDirectStream") val enableDirectStream: Boolean = true,
    @SerialName("EnableTranscoding") val enableTranscoding: Boolean = true,
    @SerialName("AutoOpenLiveStream") val autoOpenLiveStream: Boolean = true,
    @SerialName("DeviceProfile") val deviceProfile: EmbyDeviceProfile = EmbyDeviceProfile.permissiveDirectPlay()
)

@Serializable
data class EmbyPlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<EmbyMediaSourceDto> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null
)

@Serializable
data class EmbyPlaybackStartPayload(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long = 0L,
    @SerialName("CanSeek") val canSeek: Boolean = true,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay"
)

@Serializable
data class EmbyPlaybackProgressPayload(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean,
    @SerialName("CanSeek") val canSeek: Boolean = true,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    @SerialName("EventName") val eventName: String = "TimeUpdate"
)

@Serializable
data class EmbyPlaybackStopPayload(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long
)
