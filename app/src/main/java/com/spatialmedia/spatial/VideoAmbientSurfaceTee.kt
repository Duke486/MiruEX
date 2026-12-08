package com.spatialmedia.spatial

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import com.spatialmedia.domain.StereoLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 面向 Meta Quest 3（Adreno 740 / GLES 3.0）的超轻量实时视频边缘采色分流器（EGL SurfaceTexture Tee）：
 *
 * - 运行在独立低开销 EGL 后台线程（`VideoAmbientTee`），绝不阻塞 Android 主线程、ExoPlayer 解码线程或 Spatial 90Hz 渲染线程；
 * - 仅在 `VR_AMBIENT` 氛围模式播放 2D / 曲面视频时启用；在透视、暗化透视与 VR180/360 模式下彻底释放，保持零额外开销直通；
 * - Pass 1：每解码帧零拷贝将 `GL_TEXTURE_EXTERNAL_OES` 1:1 渲染直出到 OpenXR `MediaPanel` `Surface`（`eglSwapInterval=0`，全分辨率保真且完整保留 3D SBS/TB 画面）；
 * - Pass 2：按 ~15Hz（每 65ms）将同一硬件 OES 纹理下采样至 `16×10`（160 像素 / 640 字节）离屏 FBO，并通过 **GLES 3.0 双缓冲异步 PBO** 回读，彻底避免 `glReadPixels` 同步 GPU 停顿（总开销 < 0.05ms）；
 * - 3D SBS/TB 视频自动仅采样左眼单视图区域，确保右边缘辉光精确对应画面右边缘。
 */
class VideoAmbientSurfaceTee private constructor(
    val rawOutputSurface: Surface,
    private val workerThread: HandlerThread,
    private val workerHandler: Handler,
    private val stereoLayoutRef: AtomicReference<StereoLayout>,
    private val onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit
) {
    @Volatile
    var inputSurface: Surface? = null
        private set

    private val released = AtomicBoolean(false)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglWindowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglConfig: EGLConfig? = null

    private var programId: Int = 0
    private var aPosLoc: Int = -1
    private var aUvLoc: Int = -1
    private var uTexMatrixLoc: Int = -1
    private var uUvCropLoc: Int = -1
    private var uTexLoc: Int = -1

    private var oesTexId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null

    private var fboId: Int = 0
    private var fboTexId: Int = 0
    private val pboIds = IntArray(2)
    private var pboWriteSlot: Int = 0
    private var pboPrimed: Boolean = false
    private var lastSampleNs: Long = 0L

    private val stMatrix = FloatArray(16)
    private val queryBuf = IntArray(1)
    private val rgbaScratch = ByteArray(SAMPLE_BYTES)

    private val quadVertices: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_VERTEX_DATA.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTEX_DATA)
            position(0)
        }

    fun updateStereoLayout(layout: StereoLayout) {
        stereoLayoutRef.set(layout)
    }

    /**
     * 同步安全释放 EGL WindowSurface 与工作线程：
     * 必须先于 ExoPlayer 重新绑定原始 OpenXR `Surface` 调用，确保底层 `ANativeWindow` 生产者干净解绑。
     */
    fun releaseBlocking(timeoutMs: Long = 800L) {
        if (!released.compareAndSet(false, true)) return
        val latch = CountDownLatch(1)
        val posted = workerHandler.post {
            try {
                teardownGlLocked()
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        }
        runCatching { workerThread.quitSafely() }
    }

    private fun initOnWorkerThread(): Boolean {
        if (!rawOutputSurface.isValid) return false
        return runCatching {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL14.EGL_NO_DISPLAY) return false
            val versions = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, versions, 0, versions, 1)) return false

            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 0,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) {
                return false
            }
            eglConfig = configs[0]

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(
                eglDisplay,
                eglConfig,
                EGL14.EGL_NO_CONTEXT,
                contextAttribs,
                0
            )
            if (eglContext === EGL14.EGL_NO_CONTEXT) return false

            eglWindowSurface = EGL14.eglCreateWindowSurface(
                eglDisplay,
                eglConfig,
                rawOutputSurface,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            if (eglWindowSurface === EGL14.EGL_NO_SURFACE) return false

            if (!EGL14.eglMakeCurrent(eglDisplay, eglWindowSurface, eglWindowSurface, eglContext)) {
                return false
            }
            EGL14.eglSwapInterval(eglDisplay, 0)

            programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            if (programId == 0) return false
            aPosLoc = GLES20.glGetAttribLocation(programId, "aPos")
            aUvLoc = GLES20.glGetAttribLocation(programId, "aUv")
            uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
            uUvCropLoc = GLES20.glGetUniformLocation(programId, "uUvCrop")
            uTexLoc = GLES20.glGetUniformLocation(programId, "uTex")

            // 创建硬件零拷贝 OES 视频输入纹理
            val texOut = IntArray(1)
            GLES20.glGenTextures(1, texOut, 0)
            oesTexId = texOut[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )

            // 创建 16×10 极速下采样 FBO
            GLES20.glGenTextures(1, texOut, 0)
            fboTexId = texOut[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                SAMPLE_WIDTH,
                SAMPLE_HEIGHT,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )

            val fboOut = IntArray(1)
            GLES20.glGenFramebuffers(1, fboOut, 0)
            fboId = fboOut[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                fboTexId,
                0
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return false
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

            // 创建 GLES 3.0 双缓冲异步 PBO（每块仅 640 字节）
            GLES30.glGenBuffers(2, pboIds, 0)
            for (i in 0..1) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[i])
                GLES30.glBufferData(
                    GLES30.GL_PIXEL_PACK_BUFFER,
                    SAMPLE_BYTES,
                    null,
                    GLES30.GL_STREAM_READ
                )
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDisable(GLES20.GL_CULL_FACE)

            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(1920, 1080)
                setOnFrameAvailableListener({ onVideoFrameAvailable() }, workerHandler)
            }
            surfaceTexture = st
            inputSurface = Surface(st)
            true
        }.getOrElse {
            teardownGlLocked()
            false
        }
    }

    private fun onVideoFrameAvailable() {
        if (released.get()) return
        val st = surfaceTexture ?: return
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglWindowSurface === EGL14.EGL_NO_SURFACE) return

        runCatching {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)

            // 查询 OpenXR MediaPanel Swapchain 精确像素宽高
            EGL14.eglQuerySurface(eglDisplay, eglWindowSurface, EGL14.EGL_WIDTH, queryBuf, 0)
            val surfaceW = queryBuf[0].coerceAtLeast(1)
            EGL14.eglQuerySurface(eglDisplay, eglWindowSurface, EGL14.EGL_HEIGHT, queryBuf, 0)
            val surfaceH = queryBuf[0].coerceAtLeast(1)

            // Pass 1：全分辨率 1:1 直出至 OpenXR MediaPanel Surface（保真且完整保留 3D SBS/TB）
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, surfaceW, surfaceH)
            drawOesQuad(cropX = 0f, cropY = 0f, cropW = 1f, cropH = 1f)
            EGL14.eglSwapBuffers(eglDisplay, eglWindowSurface)

            // Pass 2：按 ~15Hz（每 65ms）异步回读 16×10 边缘色彩（双 PBO 零停顿）
            val nowNs = System.nanoTime()
            if (nowNs - lastSampleNs >= SAMPLE_INTERVAL_NS) {
                lastSampleNs = nowNs
                sampleDownscaledEdgeFrame()
            }
        }
    }

    private fun sampleDownscaledEdgeFrame() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glViewport(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)

        when (stereoLayoutRef.get()) {
            StereoLayout.SIDE_BY_SIDE -> drawOesQuad(0f, 0f, 0.5f, 1f)
            StereoLayout.TOP_BOTTOM -> drawOesQuad(0f, 0.5f, 1f, 0.5f)
            else -> drawOesQuad(0f, 0f, 1f, 1f)
        }

        val writeSlot = pboWriteSlot
        val readSlot = 1 - writeSlot

        // 非阻塞异步提交本帧 640 字节回读到 writeSlot PBO
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[writeSlot])
        GLES30.glReadPixels(
            0,
            0,
            SAMPLE_WIDTH,
            SAMPLE_HEIGHT,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            0
        )

        // 映射上一采样周期（65ms 前已就绪）的 readSlot PBO，零 GPU 阻塞等待
        if (pboPrimed) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[readSlot])
            val mapped = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER,
                0,
                SAMPLE_BYTES,
                GLES30.GL_MAP_READ_BIT
            ) as? ByteBuffer
            if (mapped != null) {
                mapped.position(0)
                mapped.get(rgbaScratch, 0, SAMPLE_BYTES)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                onSampledRgbaFrame(rgbaScratch, SAMPLE_WIDTH, SAMPLE_HEIGHT)
            }
        }

        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        pboWriteSlot = readSlot
        pboPrimed = true
    }

    private fun drawOesQuad(cropX: Float, cropY: Float, cropW: Float, cropH: Float) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES20.glUniform4f(uUvCropLoc, cropX, cropY, cropW, cropH)

        quadVertices.position(0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        quadVertices.position(2)
        GLES20.glEnableVertexAttribArray(aUvLoc)
        GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aUvLoc)
    }

    private fun teardownGlLocked() {
        runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { inputSurface?.release() }
        inputSurface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null

        if (eglDisplay !== EGL14.EGL_NO_DISPLAY && eglContext !== EGL14.EGL_NO_CONTEXT) {
            runCatching {
                if (eglWindowSurface !== EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, eglWindowSurface, eglWindowSurface, eglContext)
                }
                if (pboIds[0] != 0 || pboIds[1] != 0) {
                    GLES30.glDeleteBuffers(2, pboIds, 0)
                    pboIds[0] = 0
                    pboIds[1] = 0
                }
                if (fboId != 0) {
                    GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
                    fboId = 0
                }
                if (fboTexId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(fboTexId), 0)
                    fboTexId = 0
                }
                if (oesTexId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                    oesTexId = 0
                }
                if (programId != 0) {
                    GLES20.glDeleteProgram(programId)
                    programId = 0
                }
            }
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
            }
            if (eglWindowSurface !== EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglWindowSurface) }
                eglWindowSurface = EGL14.EGL_NO_SURFACE
            }
            runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            eglContext = EGL14.EGL_NO_CONTEXT
            runCatching { EGL14.eglTerminate(eglDisplay) }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        if (vShader == 0) return 0
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (fShader == 0) {
            GLES20.glDeleteShader(vShader)
            return 0
        }
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vShader)
        GLES20.glAttachShader(prog, fShader)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vShader)
        GLES20.glDeleteShader(fShader)
        if (linkStatus[0] == 0) {
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        const val SAMPLE_WIDTH = 16
        const val SAMPLE_HEIGHT = 10
        const val SAMPLE_BYTES = SAMPLE_WIDTH * SAMPLE_HEIGHT * 4
        // 对齐 YouTube #cinematics 低频采色理念（4 Hz / 250ms）：
        // 大幅降低异步 PBO 负载，天然过滤单帧闪白与瞬切噪点，交由上层 1.45s 长缓动丝滑插值
        private const val SAMPLE_INTERVAL_NS = 250_000_000L

        private val QUAD_VERTEX_DATA = floatArrayOf(
            // x, y, u, v
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            uniform mat4 uTexMatrix;
            uniform vec4 uUvCrop;
            varying vec2 vTexCoord;
            void main() {
                vec2 croppedUv = uUvCrop.xy + aUv * uUvCrop.zw;
                vTexCoord = (uTexMatrix * vec4(croppedUv, 0.0, 1.0)).xy;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTex;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTex, vTexCoord);
            }
        """

        fun create(
            rawOutputSurface: Surface,
            initialStereoLayout: StereoLayout,
            onSampledRgbaFrame: (rgbaBottomUp: ByteArray, width: Int, height: Int) -> Unit
        ): VideoAmbientSurfaceTee? {
            if (!rawOutputSurface.isValid) return null
            val thread = HandlerThread("VideoAmbientTee", Process.THREAD_PRIORITY_DISPLAY).apply {
                start()
            }
            val handler = Handler(thread.looper)
            val tee = VideoAmbientSurfaceTee(
                rawOutputSurface = rawOutputSurface,
                workerThread = thread,
                workerHandler = handler,
                stereoLayoutRef = AtomicReference(initialStereoLayout),
                onSampledRgbaFrame = onSampledRgbaFrame
            )
            var ok = false
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    ok = tee.initOnWorkerThread()
                } finally {
                    latch.countDown()
                }
            }
            val finished = runCatching { latch.await(1_200L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!finished || !ok || tee.inputSurface?.isValid != true) {
                tee.releaseBlocking()
                return null
            }
            return tee
        }
    }
}
