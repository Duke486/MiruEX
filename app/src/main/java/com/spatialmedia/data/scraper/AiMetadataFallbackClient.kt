package com.spatialmedia.data.scraper

import com.spatialmedia.domain.DiagnosticLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Clock
import java.time.LocalDate

/**
 * AI 兜底接口连接配置（由调用方从 Keystore 加密存储动态提供，严禁硬编码）。
 */
data class AiClientConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()
}

/**
 * 送入 AI 批量识别的单个疑难媒体路径上下文。
 */
@Serializable
data class AiFallbackInput(
    val id: String,
    @SerialName("relative_path") val relativePath: String,
    @SerialName("parsed_title_hint") val parsedTitleHint: String = "",
    @SerialName("parsed_year_hint") val parsedYearHint: Int? = null,
    @SerialName("is_tv_hint") val isTvHint: Boolean = false
)

/**
 * AI 返回的规范化片名识别结果，用于二次检索 TMDB。
 */
@Serializable
data class AiParsedSuggestion(
    val id: String,
    val title: String,
    @SerialName("original_title") val originalTitle: String? = null,
    val year: Int? = null,
    @SerialName("media_type") val mediaType: String = "movie",
    val season: Int? = null,
    val episode: Int? = null,
    val confidence: Float = 0.7f
)

@Serializable
private data class ChatCompletionsRequest(
    val model: String,
    val temperature: Float = 0.1f,
    val messages: List<ChatMessage>
)

@Serializable
private data class ChatMessage(
    val role: String,
    val content: String
)

@Serializable
private data class ChatCompletionsResponse(
    val choices: List<ChatChoice> = emptyList(),
    val usage: ChatUsage? = null
)

@Serializable
private data class ChatChoice(
    val message: ChatMessage? = null
)

@Serializable
private data class ChatUsage(
    @SerialName("prompt_tokens") val promptTokens: Int = 0,
    @SerialName("completion_tokens") val completionTokens: Int = 0,
    @SerialName("total_tokens") val totalTokens: Int = 0
)

/**
 * AI 批量推理详细结果：区分「AI 已正常评估但无命中」与「网络/鉴权失败或配额跳过」，
 * 防止后续增量扫库把早就由 AI 判断过的影片反复重复送给 AI 消耗 Token。
 */
data class AiBatchInferenceResult(
    val suggestions: Map<String, AiParsedSuggestion>,
    val evaluatedIds: Set<String>,
    val skippedByQuota: Boolean = false
)

/**
 * OpenAI Chat Completions 兼容协议的 AI 元数据兜底客户端。
 *
 * 特性：
 * - 支持任意兼容 OpenAI Chat Completions 协议的服务端（自定义 `baseUrl`、`model`、`apiKey`）；
 * - 按批（默认每批最多 15 条）发送疑难路径与目录上下文，要求返回严格 JSON 数组，自动剥离 Markdown 代码块围栏；
 * - 内置估算 Token 消耗统计与每日 Token 上限保护（超限自动跳过、绝不抛出异常阻断主流程）；
 * - 网络错误、鉴权错误或格式异常均自动降级，不影响其余正常刮削流程。
 */
class AiMetadataFallbackClient(
    private val okHttpClient: OkHttpClient,
    private val configProvider: () -> AiClientConfig,
    private val maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
    dailyTokenLimit: Int = AiTokenBudgetState.DEFAULT_DAILY_TOKEN_LIMIT,
    private val clock: Clock = Clock.systemUTC(),
    private val logger: DiagnosticLogger? = null
) {
    constructor(
        okHttpClient: OkHttpClient,
        baseUrl: String,
        model: String,
        apiKey: String,
        maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
        dailyTokenLimit: Int = AiTokenBudgetState.DEFAULT_DAILY_TOKEN_LIMIT,
        clock: Clock = Clock.systemUTC(),
        logger: DiagnosticLogger? = null
    ) : this(
        okHttpClient = okHttpClient,
        configProvider = { AiClientConfig(baseUrl = baseUrl, model = model, apiKey = apiKey) },
        maxBatchSize = maxBatchSize,
        dailyTokenLimit = dailyTokenLimit,
        clock = clock,
        logger = logger
    )

    init {
        require(maxBatchSize in 1..50) { "maxBatchSize 必须在 1..50 之间" }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val budgetLock = Any()
    private var budgetState = AiTokenBudgetState(
        dateKey = currentDateKey(),
        usedTokens = 0,
        dailyLimitTokens = dailyTokenLimit.coerceAtLeast(0),
        requestCount = 0,
        skippedBatchCount = 0
    )

    fun isConfigured(): Boolean = configProvider().isConfigured

    /**
     * 返回当前已配置的脱敏模型名称（如 "gpt-4o-mini"），未配置时返回 "未配置"。
     */
    fun getActiveModelLabel(): String {
        val config = configProvider()
        if (!config.isConfigured) return UNCONFIGURED_MODEL_LABEL
        val trimmed = config.model
            .trim()
            .substringBefore('?')
            .substringBefore('#')
        if (trimmed.isBlank()) return UNCONFIGURED_MODEL_LABEL
        if (trimmed.contains("://") ||
            trimmed.startsWith("sk-", ignoreCase = true) ||
            trimmed.contains("Bearer ", ignoreCase = true) ||
            trimmed.contains("api_key", ignoreCase = true)
        ) {
            return REDACTED_MODEL_LABEL
        }
        val normalized = trimmed.substringAfterLast('/').ifBlank { trimmed }
        return normalized.take(MAX_MODEL_LABEL_LENGTH)
    }

    fun getTokenBudgetState(): AiTokenBudgetState = synchronized(budgetLock) {
        rolloverBudgetIfNeededLocked()
        budgetState
    }

    fun updateDailyTokenLimit(limit: Int) = synchronized(budgetLock) {
        rolloverBudgetIfNeededLocked()
        budgetState = budgetState.copy(dailyLimitTokens = limit.coerceAtLeast(0))
    }

    /**
     * 批量推理低置信度/未命中媒体的真实片名与类型。
     * 自动按 `maxBatchSize`（默认 15）分批，超每日 Token 上限或请求异常时安全降级跳过。
     */
    suspend fun inferMetadataBatch(inputs: List<AiFallbackInput>): Map<String, AiParsedSuggestion> =
        inferMetadataBatchDetailed(inputs).suggestions

    /**
     * 批量推理低置信度/未命中媒体并返回详细评估集合（`evaluatedIds` 仅包含 HTTP 2xx 且响应成功解析的批次）。
     */
    suspend fun inferMetadataBatchDetailed(inputs: List<AiFallbackInput>): AiBatchInferenceResult {
        if (inputs.isEmpty()) {
            return AiBatchInferenceResult(
                suggestions = emptyMap(),
                evaluatedIds = emptySet(),
                skippedByQuota = false
            )
        }
        val config = configProvider()
        if (!config.isConfigured) {
            return AiBatchInferenceResult(
                suggestions = emptyMap(),
                evaluatedIds = emptySet(),
                skippedByQuota = false
            )
        }

        val aggregated = linkedMapOf<String, AiParsedSuggestion>()
        val evaluatedIds = linkedSetOf<String>()
        var skippedByQuota = false
        val batches = inputs.chunked(maxBatchSize)

        for (batch in batches) {
            val userPrompt = buildUserPrompt(batch)
            val estimatedPromptTokens = estimateTokens(SYSTEM_PROMPT) + estimateTokens(userPrompt) + 64
            val estimatedCompletionTokens = batch.size * ESTIMATED_OUTPUT_TOKENS_PER_ITEM
            val estimatedTotalTokens = estimatedPromptTokens + estimatedCompletionTokens

            val reservedDateKey: String? = synchronized(budgetLock) {
                rolloverBudgetIfNeededLocked()
                if (budgetState.isExhausted || budgetState.usedTokens + estimatedTotalTokens > budgetState.dailyLimitTokens) {
                    budgetState = budgetState.copy(skippedBatchCount = budgetState.skippedBatchCount + 1)
                    null
                } else {
                    budgetState = budgetState.copy(
                        usedTokens = budgetState.usedTokens + estimatedTotalTokens
                    )
                    budgetState.dateKey
                }
            }

            if (reservedDateKey == null) {
                skippedByQuota = true
                logger?.log(TAG, "AI 每日 Token 预算已达上限，自动跳过本批次（共 ${batch.size} 项）")
                break
            }

            var reconciled = false
            try {
                val (batchResult, actualTokens, succeeded) = executeSingleBatch(
                    config = config,
                    userPrompt = userPrompt,
                    estimatedPromptTokens = estimatedPromptTokens
                )
                if (actualTokens != null) {
                    synchronized(budgetLock) {
                        rolloverBudgetIfNeededLocked()
                        budgetState = if (budgetState.dateKey == reservedDateKey) {
                            budgetState.copy(
                                usedTokens = (budgetState.usedTokens - estimatedTotalTokens + actualTokens).coerceAtLeast(0),
                                requestCount = budgetState.requestCount + 1
                            )
                        } else {
                            budgetState.copy(
                                usedTokens = budgetState.usedTokens + actualTokens,
                                requestCount = budgetState.requestCount + 1
                            )
                        }
                        reconciled = true
                    }
                }
                if (succeeded) {
                    batch.forEach { input ->
                        if (input.id.isNotBlank()) {
                            evaluatedIds += input.id
                        }
                    }
                }
                batchResult.forEach { suggestion ->
                    if (suggestion.id.isNotBlank() && suggestion.title.isNotBlank()) {
                        aggregated[suggestion.id] = suggestion
                    }
                }
            } finally {
                if (!reconciled) {
                    synchronized(budgetLock) {
                        rolloverBudgetIfNeededLocked()
                        if (budgetState.dateKey == reservedDateKey) {
                            budgetState = budgetState.copy(
                                usedTokens = (budgetState.usedTokens - estimatedTotalTokens).coerceAtLeast(0)
                            )
                        }
                    }
                }
            }
        }

        return AiBatchInferenceResult(
            suggestions = aggregated,
            evaluatedIds = evaluatedIds,
            skippedByQuota = skippedByQuota
        )
    }

    private suspend fun executeSingleBatch(
        config: AiClientConfig,
        userPrompt: String,
        estimatedPromptTokens: Int
    ): Triple<List<AiParsedSuggestion>, Int?, Boolean> {
        val endpointUrl = resolveCompletionsEndpoint(config.baseUrl)
        val payload = json.encodeToString(
            ChatCompletionsRequest(
                model = config.model.trim(),
                temperature = 0.1f,
                messages = listOf(
                    ChatMessage(role = "system", content = SYSTEM_PROMPT),
                    ChatMessage(role = "user", content = userPrompt)
                )
            )
        )

        val responseText = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(endpointUrl)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer ${config.apiKey.trim()}")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .build()
            val call = okHttpClient.newCall(request)
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        logger?.log(TAG, "AI 兜底接口返回非成功状态码 status=${response.code}，已自动降级")
                        return@withContext null
                    }
                    readBoundedUtf8(response.body, MAX_JSON_RESPONSE_BYTES)
                }
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                if (e is CancellationException) throw e
                logger?.log(TAG, "AI 兜底网络请求失败，已自动降级", e)
                null
            } finally {
                cancelHandle?.dispose()
            }
        } ?: return Triple(emptyList(), null, false)

        return try {
            val parsedResponse = json.decodeFromString<ChatCompletionsResponse>(responseText)
            val content = parsedResponse.choices.firstOrNull()?.message?.content.orEmpty()
            val actualTokens = parsedResponse.usage?.totalTokens?.takeIf { it > 0 }
                ?: (estimatedPromptTokens + estimateTokens(content))

            Triple(parseSuggestionsFromContent(content), actualTokens, true)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger?.log(TAG, "AI 兜底响应 JSON 解析失败，已自动降级", e)
            Triple(emptyList(), null, false)
        }
    }

    private fun readBoundedUtf8(body: ResponseBody?, maxBytes: Long): String {
        if (body == null) return ""
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw IOException("AI 响应体积超出安全上限（$declaredLength > $maxBytes 字节）")
        }
        val stream = body.byteStream()
        val initialCap = if (declaredLength in 1L..65536L) declaredLength.toInt() else 8192
        val output = ByteArrayOutputStream(initialCap)
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IOException("AI 响应体积超出安全上限（>$maxBytes 字节）")
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /**
     * 剥离 Markdown 代码块围栏（如 ```json ... ```）并提取严格 JSON 数组。
     */
    internal fun parseSuggestionsFromContent(rawContent: String): List<AiParsedSuggestion> {
        val cleaned = stripMarkdownCodeFence(rawContent)
        if (cleaned.isBlank()) return emptyList()

        // 1. 直接按 JSON 数组解析
        runCatching {
            return json.decodeFromString<List<AiParsedSuggestion>>(cleaned)
        }

        // 2. 兼容部分模型包裹为 {"items":[...]} 或 {"results":[...]} 的对象结构
        runCatching {
            val element = json.parseToJsonElement(cleaned)
            if (element is JsonObject) {
                val arrayNode = element.values.firstOrNull { it is JsonArray } as? JsonArray
                if (arrayNode != null) {
                    return json.decodeFromJsonElement<List<AiParsedSuggestion>>(arrayNode)
                }
            }
        }

        // 3. 容错提取文本中首个 `[` 至最后一个 `]` 之间的 JSON 数组片段
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start >= 0 && end > start) {
            val slice = cleaned.substring(start, end + 1)
            runCatching {
                return json.decodeFromString<List<AiParsedSuggestion>>(slice)
            }
        }

        return emptyList()
    }

    private fun buildUserPrompt(batch: List<AiFallbackInput>): String {
        val itemsJson = json.encodeToString(batch)
        return "请识别以下媒体路径对应的准确影视片名、原名、发行年份、类型与季集，并严格仅输出 JSON 数组：\n$itemsJson"
    }

    private fun resolveCompletionsEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun rolloverBudgetIfNeededLocked() {
        val today = currentDateKey()
        if (budgetState.dateKey != today) {
            budgetState = AiTokenBudgetState(
                dateKey = today,
                usedTokens = 0,
                dailyLimitTokens = budgetState.dailyLimitTokens,
                requestCount = 0,
                skippedBatchCount = 0
            )
        }
    }

    private fun currentDateKey(): String = LocalDate.now(clock).toString()

    companion object {
        private const val TAG = "AiMetadataFallbackClient"
        const val DEFAULT_MAX_BATCH_SIZE = 15
        const val UNCONFIGURED_MODEL_LABEL = "未配置"
        private const val REDACTED_MODEL_LABEL = "自定义模型"
        private const val MAX_MODEL_LABEL_LENGTH = 48
        private const val ESTIMATED_OUTPUT_TOKENS_PER_ITEM = 60
        private const val MAX_JSON_RESPONSE_BYTES = 16L * 1024L * 1024L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val CODE_FENCE_REGEX = Regex(
            """^\s*```(?:json|JSON)?\s*\r?\n?(.*?)\r?\n?\s*```\s*$""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )

        private const val SYSTEM_PROMPT = """你是一个影视媒体库片名识别助手。
输入是一个包含媒体相对路径与目录上下文的 JSON 数组。
请为每一项推断其准确的影视作品信息，并严格仅返回一个合法的 JSON 数组（禁止输出任何额外说明或 Markdown 围栏）。
数组中每个对象必须包含以下字段：
- "id": 原样返回输入中的 id 字符串
- "title": 最准确的标准中文片名（若无通用中文译名则使用原片名）
- "original_title": 原语言片名或英文片名（未知时为 null）
- "year": 4 位发行/首播年份整数（未知时为 null）
- "media_type": "movie" 或 "tv"
- "season": 季数整数（电影为 null）
- "episode": 集数整数（电影为 null）
- "confidence": 0.0 到 1.0 之间的置信度浮点数"""

        internal fun stripMarkdownCodeFence(raw: String): String {
            val trimmed = raw.trim()
            val match = CODE_FENCE_REGEX.matchEntire(trimmed)
            return match?.groupValues?.get(1)?.trim() ?: trimmed
        }

        /**
         * 轻量级 Token 估算器（兼顾中文字符与英文 ASCII 字符密度）。
         */
        fun estimateTokens(text: String): Int {
            if (text.isEmpty()) return 0
            var cjkCount = 0
            var otherCount = 0
            for (ch in text) {
                if (ch.code >= 0x2E80) {
                    cjkCount++
                } else {
                    otherCount++
                }
            }
            return ((cjkCount * 1.5) + (otherCount / 4.0)).toInt().coerceAtLeast(1)
        }
    }
}
