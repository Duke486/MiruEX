package com.spatialmedia.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * 面向 Meta Quest 空间面板的原生 `libass` 实时字幕渲染视图：
 * - 严格按 [AssHandler.computeRenderSize]（默认 1080p = 2,073,600 px 封顶）控制 `libass` 内部画布尺寸，
 *   即使播放 2160p（4K）高码率影片叠加重度 `\blur` 或全屏 OP/ED 特效，也不会以 4K 分辨率光栅化，杜绝掉帧与显存暴涨；
 * - 内部维护独立单线程 `spatial-libass-render` 与原子合并队列（最新帧覆盖旧帧），将 `setFrameSize` /
 *   `setFontScale` / `renderFrame` 全部串行在该后台线程执行，绝不在主线程或 ExoPlayer 播放线程抢占
 *   `AssRender` 的 `ReentrantLock`，彻底消除竞态与 `RejectedExecutionException` 崩溃；
 * - 同步追踪 `assHandler.track` 引用与代际令牌 `renderGeneration`，对抗上游 `AssHandler.updateTrack()`
 *   将 `frameSize` 覆写为 `(-1, -1)` 的缺陷，确保暂停态切 ASS 轨、Seek 后调字号均即时正确重绘且无旧帧残留。
 */
@OptIn(UnstableApi::class)
class SpatialLibassSubtitleView(
    context: Context,
    private val assHandler: AssHandler
) : View(context) {

    private data class PendingRenderRequest(
        val render: AssRender,
        val presentationTimeUs: Long,
        val generation: Long,
        val forceRedraw: Boolean
    )

    private inner class AttachmentWorker(
        val epoch: Long,
        val executor: ExecutorService
    ) {
        val drainScheduled = AtomicBoolean(false)

        val drainRunnable = Runnable {
            try {
                while (!isDetached && attachEpoch.get() == epoch) {
                    val request = pendingRequest.getAndSet(null) ?: break
                    executeRenderRequestOnWorker(request, expectedEpoch = epoch)
                }
            } finally {
                drainScheduled.set(false)
                // 防止清空队列与复位 drainScheduled 之间抵达的新请求被遗漏
                if (!isDetached && attachEpoch.get() == epoch && pendingRequest.get() != null) {
                    scheduleDrainIfNeeded(this)
                }
            }
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()
    private val executorLock = Any()
    // 串行保护跨 detach/re-attach 新旧后台工作线程对 worker 状态与 libass 渲染调用的互斥访问；主线程绝不获取此锁
    private val workerStateLock = Any()
    // 极轻量互斥锁（仅保护 currentFrame 写/清与代际令牌检查，绝不跨越 JNI 渲染）
    private val frameLock = Any()

    @Volatile
    private var activeWorker: AttachmentWorker? = null
    @Volatile
    private var isDetached: Boolean = true
    @Volatile
    private var activeRender: AssRender? = null
    @Volatile
    private var targetRenderSize: Size = Size.ZERO
    @Volatile
    private var appliedRenderSize: Size = Size.ZERO
    @Volatile
    private var targetFontScale: Float = 1.0f
    @Volatile
    private var currentFrame: AssFrame? = null
    @Volatile
    private var lastRequestedTimeUs: Long = -1L

    private val attachEpoch = AtomicLong(0L)
    private val renderGeneration = AtomicLong(0L)
    private val pendingRequest = AtomicReference<PendingRenderRequest?>(null)
    private val forceConfigResync = AtomicBoolean(true)

    // 仅在 workerStateLock 持锁期间读写，防止快速 detach->re-attach 时旧工作线程与新工作线程并发竞争
    private var lastSyncedRender: AssRender? = null
    private var lastSyncedTrack: AssTrack? = null
    private var lastSyncedSurfaceSize: Size = Size.ZERO
    private var lastAppliedSizeOnWorker: Size = Size.ZERO
    private var lastAppliedFontScaleOnWorker: Float = Float.NaN

    // 主线程追踪选轨变化，避免 Compose 重组重复清屏
    private var hasRecordedSelectedTrack: Boolean = false
    private var lastSelectedTrackId: String? = null

    private val invalidateRunnable = Runnable { invalidate() }

    init {
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            targetRenderSize = assHandler.computeRenderSize(w, h)
            forceConfigResync.set(true)
            requestImmediateRenderIfReady(forceRedraw = true)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val attachedEpoch = synchronized(executorLock) {
            val nextEpoch = attachEpoch.incrementAndGet()
            isDetached = false
            val existing = activeWorker
            if (existing == null || existing.executor.isShutdown || existing.epoch != nextEpoch) {
                existing?.executor?.shutdownNow()
                activeWorker = AttachmentWorker(
                    epoch = nextEpoch,
                    executor = createRenderExecutor()
                )
            }
            nextEpoch
        }
        attachRender(assHandler.render)
        assHandler.renderCallback = { newRender ->
            post {
                if (!isDetached && attachEpoch.get() == attachedEpoch) {
                    attachRender(newRender)
                    requestImmediateRenderIfReady(forceRedraw = true)
                }
            }
        }
        assHandler.videoTimeCallback = { presentationTimeUs ->
            requestRender(presentationTimeUs)
        }
        requestImmediateRenderIfReady(forceRedraw = true)
    }

    override fun onDetachedFromWindow() {
        assHandler.videoTimeCallback = null
        assHandler.renderCallback = null
        synchronized(executorLock) {
            attachEpoch.incrementAndGet()
            isDetached = true
            val worker = activeWorker
            activeWorker = null
            worker?.executor?.shutdownNow()
        }
        detachRender()
        removeCallbacks(invalidateRunnable)
        synchronized(frameLock) {
            renderGeneration.incrementAndGet()
            pendingRequest.set(null)
            currentFrame = null
        }
        hasRecordedSelectedTrack = false
        lastSelectedTrackId = null
        super.onDetachedFromWindow()
    }

    fun clearFrame() {
        synchronized(frameLock) {
            renderGeneration.incrementAndGet()
            pendingRequest.set(null)
            currentFrame = null
        }
        post(invalidateRunnable)
    }

    /**
     * 实时更新 `libass` 字体缩放倍率（0.5×..2.0×），暂停态拖拽滑块亦可立即在后台线程同步并重绘生效。
     */
    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.5f, 2.0f)
        if (abs(clamped - targetFontScale) < 0.005f) return
        targetFontScale = clamped
        forceConfigResync.set(true)
        if (activeRender != null) {
            requestImmediateRenderIfReady(forceRedraw = true)
        }
    }

    /**
     * 供 Compose 层在选中字幕轨 ID 变更时调用：
     * 递增代际令牌立即拦截旧轨在途帧、清空当前画面、置脏配置同步标志并按当前时间戳即时重绘，
     * 彻底修复暂停态切换 ASS 轨时的旧帧残留与 `AssHandler.updateTrack()` 尺寸归零问题。
     */
    fun onSelectedTrackChanged(trackId: String?) {
        if (hasRecordedSelectedTrack && lastSelectedTrackId == trackId) return
        val switchingFromPrevious = hasRecordedSelectedTrack
        hasRecordedSelectedTrack = true
        lastSelectedTrackId = trackId

        forceConfigResync.set(true)
        if (switchingFromPrevious || trackId == null) {
            synchronized(frameLock) {
                renderGeneration.incrementAndGet()
                pendingRequest.set(null)
                currentFrame = null
            }
            post(invalidateRunnable)
        } else {
            renderGeneration.incrementAndGet()
            pendingRequest.set(null)
        }
        if (trackId != null) {
            requestImmediateRenderIfReady(forceRedraw = true)
        }
    }

    fun requestRender(presentationTimeUs: Long) {
        requestRenderInternal(presentationTimeUs, forceRedraw = false)
    }

    private fun requestRenderInternal(presentationTimeUs: Long, forceRedraw: Boolean) {
        if (isDetached || presentationTimeUs < 0L) return
        lastRequestedTimeUs = presentationTimeUs
        val render = activeRender ?: return
        if (render.released) return

        if (targetRenderSize.width <= 0 || targetRenderSize.height <= 0) {
            if (width > 0 && height > 0) {
                targetRenderSize = assHandler.computeRenderSize(width, height)
            } else {
                return
            }
        }
        enqueueRenderRequest(render, presentationTimeUs, forceRedraw)
    }

    private fun attachRender(render: AssRender?) {
        if (activeRender === render) {
            if (render != null && width > 0 && height > 0) {
                targetRenderSize = assHandler.computeRenderSize(width, height)
                forceConfigResync.set(true)
            }
            return
        }
        detachRender()
        activeRender = render
        if (render != null) {
            if (width > 0 && height > 0) {
                targetRenderSize = assHandler.computeRenderSize(width, height)
            }
            forceConfigResync.set(true)
        } else {
            synchronized(frameLock) {
                currentFrame = null
            }
            post(invalidateRunnable)
        }
    }

    private fun detachRender() {
        renderGeneration.incrementAndGet()
        pendingRequest.set(null)
        activeRender = null
        appliedRenderSize = Size.ZERO
        lastRequestedTimeUs = -1L
        forceConfigResync.set(true)
    }

    private fun requestImmediateRenderIfReady(forceRedraw: Boolean = false) {
        if (isDetached) return
        val currentTimeUs = lastRequestedTimeUs.takeIf { it >= 0L } ?: assHandler.videoTime
        if (currentTimeUs >= 0L) {
            requestRenderInternal(currentTimeUs, forceRedraw = forceRedraw)
        }
    }

    private fun enqueueRenderRequest(
        render: AssRender,
        presentationTimeUs: Long,
        forceRedraw: Boolean
    ) {
        if (isDetached || render.released) return
        val gen = renderGeneration.get()
        while (true) {
            val prev = pendingRequest.get()
            val mergedForce = forceRedraw || (prev != null && prev.generation == gen && prev.forceRedraw)
            val next = PendingRenderRequest(
                render = render,
                presentationTimeUs = presentationTimeUs,
                generation = gen,
                forceRedraw = mergedForce
            )
            if (pendingRequest.compareAndSet(prev, next)) break
        }
        scheduleDrainIfNeeded()
    }

    private fun scheduleDrainIfNeeded(targetWorker: AttachmentWorker? = activeWorker) {
        if (isDetached) return
        val worker = targetWorker ?: return
        if (attachEpoch.get() != worker.epoch) return
        if (!worker.drainScheduled.compareAndSet(false, true)) return
        val executor = worker.executor
        if (executor.isShutdown || isDetached || attachEpoch.get() != worker.epoch) {
            worker.drainScheduled.set(false)
            return
        }
        try {
            executor.execute(worker.drainRunnable)
        } catch (_: RejectedExecutionException) {
            worker.drainScheduled.set(false)
        }
    }

    private fun executeRenderRequestOnWorker(
        request: PendingRenderRequest,
        expectedEpoch: Long
    ) {
        synchronized(workerStateLock) {
            if (isDetached || attachEpoch.get() != expectedEpoch) return
            if (request.generation != renderGeneration.get()) return
            val render = request.render
            if (render !== activeRender || render.released) return

            val target = targetRenderSize
            if (target.width <= 0 || target.height <= 0) return

            val currentTrack = assHandler.track
            val handlerSurface = assHandler.surfaceSize
            val desiredFontScale = targetFontScale
            val renderChanged = lastSyncedRender !== render
            val trackChanged = lastSyncedTrack !== currentTrack
            val forcedResync = forceConfigResync.getAndSet(false)

            if (renderChanged) {
                lastSyncedRender = render
                lastSyncedTrack = null
                lastSyncedSurfaceSize = Size.ZERO
                lastAppliedSizeOnWorker = Size.ZERO
                lastAppliedFontScaleOnWorker = Float.NaN
            }

            val needFrameSizeSync = forcedResync ||
                trackChanged ||
                lastAppliedSizeOnWorker != target ||
                lastSyncedSurfaceSize != handlerSurface
            if (needFrameSizeSync) {
                render.setFrameSize(target.width, target.height)
                lastAppliedSizeOnWorker = target
                appliedRenderSize = target
                lastSyncedSurfaceSize = handlerSurface
            }

            val needFontScaleSync = forcedResync ||
                trackChanged ||
                lastAppliedFontScaleOnWorker.isNaN() ||
                abs(lastAppliedFontScaleOnWorker - desiredFontScale) >= 0.005f
            if (needFontScaleSync) {
                render.setFontScale(desiredFontScale)
                lastAppliedFontScaleOnWorker = desiredFontScale
            }
            lastSyncedTrack = currentTrack

            if (isDetached || attachEpoch.get() != expectedEpoch ||
                request.generation != renderGeneration.get() ||
                render !== activeRender || render.released
            ) {
                return
            }

            val frame = try {
                // libass AssRender.renderFrame 接收毫秒时间戳（对齐上游 AssTask.run 中的 presentationTimeUs / 1000）
                render.renderFrame(request.presentationTimeUs / 1_000L, AssTexType.BITMAP_ALPHA)
            } catch (_: Throwable) {
                return
            }

            if (isDetached || attachEpoch.get() != expectedEpoch ||
                request.generation != renderGeneration.get() ||
                render !== activeRender
            ) {
                return
            }

            val mustApply = request.forceRedraw ||
                trackChanged ||
                needFrameSizeSync ||
                needFontScaleSync ||
                currentFrame == null
            if (frame != null && frame.changed == 0 && !mustApply) {
                return
            }

            frame?.images?.forEach { tex ->
                tex.bitmap?.prepareToDraw()
            }

            val applied = synchronized(frameLock) {
                if (isDetached || attachEpoch.get() != expectedEpoch ||
                    request.generation != renderGeneration.get() ||
                    render !== activeRender
                ) {
                    false
                } else {
                    currentFrame = frame
                    true
                }
            }
            if (applied) {
                post(invalidateRunnable)
            }
        }
    }

    private fun createRenderExecutor(): ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "spatial-libass-render").apply {
                isDaemon = true
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val frame = currentFrame ?: return
        val images = frame.images ?: return
        if (images.isEmpty() || width <= 0 || height <= 0) return

        val refSize = appliedRenderSize.takeIf { it.width > 0 && it.height > 0 }
            ?: targetRenderSize.takeIf { it.width > 0 && it.height > 0 }
            ?: return

        val scaleX = width.toFloat() / refSize.width.toFloat()
        val scaleY = height.toFloat() / refSize.height.toFloat()

        for (tex in images) {
            val bitmap = tex.bitmap ?: continue
            if (bitmap.isRecycled) continue
            val r = (tex.color ushr 24) and 0xFF
            val g = (tex.color ushr 16) and 0xFF
            val b = (tex.color ushr 8) and 0xFF
            val a = (0xFF - (tex.color and 0xFF)).coerceIn(0, 255)
            if (a == 0) continue
            paint.color = (a shl 24) or (r shl 16) or (g shl 8) or b

            if (scaleX == 1f && scaleY == 1f) {
                canvas.drawBitmap(bitmap, tex.x.toFloat(), tex.y.toFloat(), paint)
            } else {
                dstRect.set(
                    tex.x * scaleX,
                    tex.y * scaleY,
                    (tex.x + bitmap.width) * scaleX,
                    (tex.y + bitmap.height) * scaleY
                )
                canvas.drawBitmap(bitmap, null, dstRect, paint)
            }
        }
    }
}
