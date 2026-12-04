package com.example.core.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * Hardware-accelerated OpenGL ES 2.0 [SurfaceProcessor] wrapped in a [CameraEffect] targeting
 * both [CameraEffect.PREVIEW] and [CameraEffect.VIDEO_CAPTURE].
 *
 * Applies both Filters/Beauty ([CameraFilterUniforms]) and real-time Motion & Visual Effects
 * ([CameraEffectUniforms]) in upright screen-space UVs so Front & Back cameras and recorded MP4s
 * stay synchronized and artifact-free at full framerate.
 */
class BladeCameraFilterProcessor(
    private val deferInit: Boolean = false,
    private val onUnrecoverableError: (Throwable) -> Unit = {},
    private val onShaderUnavailable: () -> Unit = {}
) : SurfaceProcessor {

    private class OutputTarget(
        val output: SurfaceOutput,
        val eglSurface: EGLSurface,
        val size: Size
    )

    private class BladeCameraEffect(
        targets: Int,
        executor: Executor,
        processor: SurfaceProcessor,
        errorListener: Consumer<Throwable>
    ) : CameraEffect(targets, executor, processor, errorListener)

    @Volatile
    private var uniforms: CameraFilterUniforms = CameraFilterUniforms(isIdentity = true)

    @Volatile
    private var effectUniforms: CameraEffectUniforms = CameraEffectUniforms()

    @Volatile
    private var isReleased = false

    @Volatile
    var isOperational = true
        private set

    @Volatile
    var isFullShaderOperational = true
        private set

    @Volatile
    var isFullShaderCompiled = false
        private set

    @Volatile
    var hasRenderedFrame = false
        private set

    private val glThread = HandlerThread("BladeCameraFilterGL", Process.THREAD_PRIORITY_DISPLAY).apply {
        start()
    }
    private val glHandler = Handler(glThread.looper)
    private val glExecutor = Executor { runnable ->
        if (!isReleased) {
            glHandler.post(runnable)
        }
    }

    val cameraEffect: CameraEffect by lazy {
        BladeCameraEffect(
            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
            glExecutor,
            this,
            Consumer { err ->
                Log.e(TAG, "CameraEffect error", err)
                isOperational = false
                onUnrecoverableError(err)
            }
        )
    }

    // GL-thread-only state
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var dummyPbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglReady = false
    private var eglInitAttempted = false

    private var passthroughProgram = 0
    private var pPositionLoc = -1
    private var pTexCoordLoc = -1
    private var pTexMatrixLoc = -1

    private var glProgram = 0
    private var fullProgramAttempted = false
    private var historyProgramAttempted = false
    private var oesTexId = 0
    private var dummy2DTexId = 0

    // Main program locations
    private var aPositionLoc = -1
    private var aTexCoordLoc = -1
    private var uTexMatrixLoc = -1
    private var uHistoryTexLoc = -1
    private var uTexelSizeLoc = -1
    private var uBrightnessLoc = -1
    private var uContrastLoc = -1
    private var uSaturationLoc = -1
    private var uWarmthLoc = -1
    private var uSharpnessLoc = -1
    private var uSmoothAmountLoc = -1
    private var uSoftGlowLoc = -1
    private var uHdrBoostLoc = -1
    private var uTintColorLoc = -1
    private var uVignetteLoc = -1
    private var uGrayscaleLoc = -1
    private var uSepiaLoc = -1
    private var uFadeLiftLoc = -1
    private var uBeautyGlowLoc = -1
    private var uIsIdentityLoc = -1
    private var uEffectCodeLoc = -1
    private var uEffectIntensityLoc = -1
    private var uTimeSecLoc = -1
    private var uHasHistoryLoc = -1

    // Offscreen temporal ping-pong FBO for Motion Trail, Afterimage, Ghost Trail, Echo, Freeze Frame
    private var historyProgram = 0
    private var hPosLoc = -1
    private var hTexCoordLoc = -1
    private var hTexMatrixLoc = -1
    private var hHistoryTexLoc = -1
    private var hHasHistoryLoc = -1
    private var hEffectCodeLoc = -1
    private var hEffectIntensityLoc = -1
    private var hTimeSecLoc = -1
    private val historyFbos = IntArray(2)
    private val historyTexs = IntArray(2)
    private var historyAllocated = false
    private var historyIndex = 0
    private var hasHistoryFrame = false
    private var lastTemporalEffectCode = EffectShaderCode.NONE

    private var inputWidth = 720
    private var inputHeight = 1280
    private var firstTimestampNs = 0L
    private var lastSubmittedTimestampNs = 0L
    private var activeInputSurfaceTexture: SurfaceTexture? = null
    private var activeInputSurface: Surface? = null
    private val outputs = LinkedHashMap<SurfaceOutput, OutputTarget>()

    private val sensorTransform = FloatArray(16)
    private val outputTransform = FloatArray(16)

    private val quadVertices: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )
    )
    private val quadTexCoords: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
    )

    init {
        if (!deferInit) {
            glHandler.post { initGlOnThread() }
        }
    }

    fun warmUpAsync() {
        if (isReleased) return
        glHandler.post {
            if (isReleased) return@post
            if (!eglReady && !eglInitAttempted) {
                initGlOnThread()
            }
            if (eglReady && !fullProgramAttempted) {
                ensureFullProgramCompiled()
            }
        }
    }

    fun updateUniforms(next: CameraFilterUniforms) {
        uniforms = next
    }

    fun updateEffectUniforms(next: CameraEffectUniforms) {
        effectUniforms = next
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (isReleased) {
            request.willNotProvideSurface()
            return
        }
        glExecutor.execute {
            if (!isReleased && !eglReady && !eglInitAttempted) {
                initGlOnThread()
            }
            if (isReleased || !eglReady) {
                request.willNotProvideSurface()
                return@execute
            }

            releaseActiveInput()
            firstTimestampNs = 0L
            lastSubmittedTimestampNs = 0L
            hasHistoryFrame = false

            val res = request.resolution
            inputWidth = res.width.coerceAtLeast(1)
            inputHeight = res.height.coerceAtLeast(1)

            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(inputWidth, inputHeight)
                setOnFrameAvailableListener({ surfaceTex ->
                    renderFrame(surfaceTex)
                }, glHandler)
            }
            val surface = Surface(st)
            activeInputSurfaceTexture = st
            activeInputSurface = surface

            request.provideSurface(surface, glExecutor) { _ ->
                if (activeInputSurface === surface) {
                    activeInputSurface = null
                }
                if (activeInputSurfaceTexture === st) {
                    activeInputSurfaceTexture = null
                }
                runCatching { st.setOnFrameAvailableListener(null) }
                runCatching { surface.release() }
                runCatching { st.release() }
            }
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (isReleased) {
            surfaceOutput.close()
            return
        }
        glExecutor.execute {
            if (!isReleased && !eglReady && !eglInitAttempted) {
                initGlOnThread()
            }
            if (isReleased || !eglReady) {
                surfaceOutput.close()
                return@execute
            }

            val outSurface = runCatching {
                surfaceOutput.getSurface(glExecutor) { _ ->
                    removeOutput(surfaceOutput)
                }
            }.getOrNull()

            if (outSurface == null || !outSurface.isValid) {
                surfaceOutput.close()
                return@execute
            }

            val cfg = eglConfig ?: run {
                surfaceOutput.close()
                return@execute
            }
            val eglSurf = runCatching {
                EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    cfg,
                    outSurface,
                    intArrayOf(EGL14.EGL_NONE),
                    0
                )
            }.getOrNull()

            if (eglSurf == null || eglSurf == EGL14.EGL_NO_SURFACE) {
                Log.e(TAG, "eglCreateWindowSurface failed for output surface")
                surfaceOutput.close()
                onUnrecoverableError(IllegalStateException("eglCreateWindowSurface failed"))
                return@execute
            }

            outputs[surfaceOutput] = OutputTarget(surfaceOutput, eglSurf, surfaceOutput.size)
        }
    }

    private fun removeOutput(surfaceOutput: SurfaceOutput) {
        val target = outputs.remove(surfaceOutput)
        if (target != null && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (dummyPbuffer != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
            }
            EGL14.eglDestroySurface(eglDisplay, target.eglSurface)
        }
        runCatching { surfaceOutput.close() }
    }

    private fun releaseActiveInput() {
        val st = activeInputSurfaceTexture
        val s = activeInputSurface
        activeInputSurfaceTexture = null
        activeInputSurface = null
        runCatching { st?.setOnFrameAvailableListener(null) }
        runCatching { s?.release() }
        runCatching { st?.release() }
    }

    private fun renderFrame(surfaceTexture: SurfaceTexture) {
        if (isReleased || !eglReady || surfaceTexture !== activeInputSurfaceTexture) return
        if (dummyPbuffer == EGL14.EGL_NO_SURFACE || eglContext == EGL14.EGL_NO_CONTEXT) return

        if (!EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)) return
        val updated = runCatching {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(sensorTransform)
            true
        }.getOrDefault(false)
        if (!updated) return

        if (outputs.isEmpty()) return

        val rawTimestampNs = surfaceTexture.timestamp
        val timestampNs = when {
            rawTimestampNs > 0L && rawTimestampNs > lastSubmittedTimestampNs -> rawTimestampNs
            lastSubmittedTimestampNs > 0L -> lastSubmittedTimestampNs + 1_000_000L
            else -> System.nanoTime().coerceAtLeast(1L)
        }
        if (firstTimestampNs == 0L) {
            firstTimestampNs = timestampNs
        }
        lastSubmittedTimestampNs = timestampNs
        val timeSec = ((timestampNs - firstTimestampNs).coerceAtLeast(0L) / 1_000_000_000.0).toFloat()

        val cfg = uniforms
        val fx = effectUniforms
        val wantsShaderEffects = !cfg.isIdentity || fx.effectCode != EffectShaderCode.NONE
        if (wantsShaderEffects && glProgram == 0 && !fullProgramAttempted) {
            ensureFullProgramCompiled()
        }
        val useFullProgram = wantsShaderEffects && glProgram != 0
        val targetsSnapshot = outputs.values.toList()

        // Manage optional temporal ping-pong FBO only when needed
        if (useFullProgram && fx.needsTemporalBuffer && fx.effectCode != EffectShaderCode.NONE) {
            if (historyProgram == 0 && !historyProgramAttempted) {
                ensureHistoryProgramCompiled()
            }
            if (lastTemporalEffectCode != fx.effectCode) {
                hasHistoryFrame = false
                lastTemporalEffectCode = fx.effectCode
            }
            ensureHistoryBuffers()
            if (historyAllocated && historyProgram != 0 && targetsSnapshot.isNotEmpty()) {
                targetsSnapshot.first().output.updateTransformMatrix(outputTransform, sensorTransform)
                updateTemporalHistoryPass(
                    effectCode = fx.effectCode,
                    intensity = fx.intensity,
                    timeSec = timeSec
                )
            }
        } else {
            hasHistoryFrame = false
            lastTemporalEffectCode = EffectShaderCode.NONE
        }

        val activeHistoryTex = if (hasHistoryFrame && historyAllocated) historyTexs[historyIndex] else dummy2DTexId
        val hasHistFloat = if (hasHistoryFrame && historyAllocated) 1f else 0f

        for (target in targetsSnapshot) {
            if (!outputs.containsKey(target.output)) continue
            target.output.updateTransformMatrix(outputTransform, sensorTransform)
            if (!EGL14.eglMakeCurrent(eglDisplay, target.eglSurface, target.eglSurface, eglContext)) {
                continue
            }

            GLES20.glViewport(0, 0, target.size.width.coerceAtLeast(1), target.size.height.coerceAtLeast(1))
            if (!useFullProgram && passthroughProgram != 0) {
                GLES20.glUseProgram(passthroughProgram)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)

                GLES20.glEnableVertexAttribArray(pPositionLoc)
                quadVertices.position(0)
                GLES20.glVertexAttribPointer(pPositionLoc, 2, GLES20.GL_FLOAT, false, 0, quadVertices)

                GLES20.glEnableVertexAttribArray(pTexCoordLoc)
                quadTexCoords.position(0)
                GLES20.glVertexAttribPointer(pTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)

                GLES20.glUniformMatrix4fv(pTexMatrixLoc, 1, false, outputTransform, 0)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                GLES20.glDisableVertexAttribArray(pPositionLoc)
                GLES20.glDisableVertexAttribArray(pTexCoordLoc)
            } else {
                GLES20.glUseProgram(glProgram)

                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)

                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, activeHistoryTex)
                GLES20.glUniform1i(uHistoryTexLoc, 1)

                GLES20.glEnableVertexAttribArray(aPositionLoc)
                quadVertices.position(0)
                GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, quadVertices)

                GLES20.glEnableVertexAttribArray(aTexCoordLoc)
                quadTexCoords.position(0)
                GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)

                GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, outputTransform, 0)
                GLES20.glUniform2f(uTexelSizeLoc, 1f / inputWidth.toFloat(), 1f / inputHeight.toFloat())

                GLES20.glUniform1f(uIsIdentityLoc, if (cfg.isIdentity) 1f else 0f)
                if (!cfg.isIdentity) {
                    GLES20.glUniform1f(uBrightnessLoc, cfg.brightness)
                    GLES20.glUniform1f(uContrastLoc, cfg.contrast)
                    GLES20.glUniform1f(uSaturationLoc, cfg.saturation)
                    GLES20.glUniform1f(uWarmthLoc, cfg.warmth)
                    GLES20.glUniform1f(uSharpnessLoc, cfg.sharpness)
                    GLES20.glUniform1f(uSmoothAmountLoc, cfg.smoothAmount)
                    GLES20.glUniform1f(uSoftGlowLoc, cfg.softGlow)
                    GLES20.glUniform1f(uHdrBoostLoc, cfg.hdrBoost)
                    GLES20.glUniform4f(uTintColorLoc, cfg.tintR, cfg.tintG, cfg.tintB, cfg.tintAlpha)
                    GLES20.glUniform1f(uVignetteLoc, cfg.vignette)
                    GLES20.glUniform1f(uGrayscaleLoc, cfg.grayscale)
                    GLES20.glUniform1f(uSepiaLoc, cfg.sepia)
                    GLES20.glUniform1f(uFadeLiftLoc, cfg.fadeLift)
                    GLES20.glUniform1f(uBeautyGlowLoc, cfg.beautyGlow)
                }

                GLES20.glUniform1i(uEffectCodeLoc, fx.effectCode)
                GLES20.glUniform1f(uEffectIntensityLoc, fx.intensity)
                GLES20.glUniform1f(uTimeSecLoc, timeSec)
                GLES20.glUniform1f(uHasHistoryLoc, hasHistFloat)

                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                GLES20.glDisableVertexAttribArray(aPositionLoc)
                GLES20.glDisableVertexAttribArray(aTexCoordLoc)
            }

            EGLExt.eglPresentationTimeANDROID(eglDisplay, target.eglSurface, timestampNs)
            if (EGL14.eglSwapBuffers(eglDisplay, target.eglSurface)) {
                hasRenderedFrame = true
            }
        }

        EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
    }

    private fun updateTemporalHistoryPass(
        effectCode: Int,
        intensity: Float,
        timeSec: Float
    ) {
        val readIdx = historyIndex
        val writeIdx = 1 - historyIndex

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbos[writeIdx])
        GLES20.glViewport(0, 0, HISTORY_WIDTH, HISTORY_HEIGHT)
        GLES20.glUseProgram(historyProgram)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (hasHistoryFrame) historyTexs[readIdx] else dummy2DTexId)
        GLES20.glUniform1i(hHistoryTexLoc, 1)

        GLES20.glEnableVertexAttribArray(hPosLoc)
        quadVertices.position(0)
        GLES20.glVertexAttribPointer(hPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadVertices)

        GLES20.glEnableVertexAttribArray(hTexCoordLoc)
        quadTexCoords.position(0)
        GLES20.glVertexAttribPointer(hTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)

        GLES20.glUniformMatrix4fv(hTexMatrixLoc, 1, false, outputTransform, 0)
        GLES20.glUniform1f(hHasHistoryLoc, if (hasHistoryFrame) 1f else 0f)
        GLES20.glUniform1i(hEffectCodeLoc, effectCode)
        GLES20.glUniform1f(hEffectIntensityLoc, intensity)
        GLES20.glUniform1f(hTimeSecLoc, timeSec)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(hPosLoc)
        GLES20.glDisableVertexAttribArray(hTexCoordLoc)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        historyIndex = writeIdx
        hasHistoryFrame = true
    }

    private fun ensureHistoryBuffers() {
        if (historyAllocated) return
        GLES20.glGenFramebuffers(2, historyFbos, 0)
        GLES20.glGenTextures(2, historyTexs, 0)
        for (i in 0 until 2) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTexs[i])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                HISTORY_WIDTH,
                HISTORY_HEIGHT,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                null
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, historyFbos[i])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                historyTexs[i],
                0
            )
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        historyAllocated = true
    }

    private fun initGlOnThread() {
        if (eglInitAttempted) return
        eglInitAttempted = true
        runCatching {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) error("EGL_NO_DISPLAY")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) error("eglInitialize failed")
            eglDisplay = display

            val config = chooseEglConfig(display) ?: error("No suitable EGLConfig")
            eglConfig = config

            val context = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0
            )
            if (context == null || context == EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed")
            eglContext = context

            val pbuffer = EGL14.eglCreatePbufferSurface(
                display,
                config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
                0
            )
            if (pbuffer == null || pbuffer == EGL14.EGL_NO_SURFACE) error("eglCreatePbufferSurface failed")
            dummyPbuffer = pbuffer

            if (!EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) error("eglMakeCurrent failed")

            val passProg = buildProgram(VERTEX_SHADER, PASSTHROUGH_FRAGMENT_SHADER)
            if (passProg == 0) error("Passthrough GL program link failed")
            passthroughProgram = passProg
            pPositionLoc = GLES20.glGetAttribLocation(passProg, "aPosition")
            pTexCoordLoc = GLES20.glGetAttribLocation(passProg, "aTexCoord")
            pTexMatrixLoc = GLES20.glGetUniformLocation(passProg, "uTexMatrix")

            val texIds = IntArray(2)
            GLES20.glGenTextures(2, texIds, 0)
            oesTexId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

            dummy2DTexId = texIds[1]
            val pixel = ByteBuffer.allocateDirect(4).apply {
                put(byteArrayOf(0, 0, 0, -1))
                position(0)
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dummy2DTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

            eglReady = true
            isOperational = true
        }.onFailure { err ->
            Log.e(TAG, "Failed to initialize GL camera filter processor", err)
            eglReady = false
            isOperational = false
            onUnrecoverableError(err)
        }
    }

    private fun ensureFullProgramCompiled() {
        if (fullProgramAttempted || !eglReady) return
        fullProgramAttempted = true
        if (dummyPbuffer != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
        }
        val prog = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (prog == 0) {
            Log.w(TAG, "Full filter shader failed to link; notifying fallback engine")
            isFullShaderOperational = false
            isFullShaderCompiled = false
            onShaderUnavailable()
            return
        }
        isFullShaderOperational = true
        isFullShaderCompiled = true
        glProgram = prog
        aPositionLoc = GLES20.glGetAttribLocation(prog, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(prog, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(prog, "uTexMatrix")
        uHistoryTexLoc = GLES20.glGetUniformLocation(prog, "sHistoryTex")
        uTexelSizeLoc = GLES20.glGetUniformLocation(prog, "uTexelSize")
        uBrightnessLoc = GLES20.glGetUniformLocation(prog, "uBrightness")
        uContrastLoc = GLES20.glGetUniformLocation(prog, "uContrast")
        uSaturationLoc = GLES20.glGetUniformLocation(prog, "uSaturation")
        uWarmthLoc = GLES20.glGetUniformLocation(prog, "uWarmth")
        uSharpnessLoc = GLES20.glGetUniformLocation(prog, "uSharpness")
        uSmoothAmountLoc = GLES20.glGetUniformLocation(prog, "uSmoothAmount")
        uSoftGlowLoc = GLES20.glGetUniformLocation(prog, "uSoftGlow")
        uHdrBoostLoc = GLES20.glGetUniformLocation(prog, "uHdrBoost")
        uTintColorLoc = GLES20.glGetUniformLocation(prog, "uTintColor")
        uVignetteLoc = GLES20.glGetUniformLocation(prog, "uVignette")
        uGrayscaleLoc = GLES20.glGetUniformLocation(prog, "uGrayscale")
        uSepiaLoc = GLES20.glGetUniformLocation(prog, "uSepia")
        uFadeLiftLoc = GLES20.glGetUniformLocation(prog, "uFadeLift")
        uBeautyGlowLoc = GLES20.glGetUniformLocation(prog, "uBeautyGlow")
        uIsIdentityLoc = GLES20.glGetUniformLocation(prog, "uIsIdentity")
        uEffectCodeLoc = GLES20.glGetUniformLocation(prog, "uEffectCode")
        uEffectIntensityLoc = GLES20.glGetUniformLocation(prog, "uEffectIntensity")
        uTimeSecLoc = GLES20.glGetUniformLocation(prog, "uTimeSec")
        uHasHistoryLoc = GLES20.glGetUniformLocation(prog, "uHasHistory")
    }

    private fun ensureHistoryProgramCompiled() {
        if (historyProgramAttempted || !eglReady) return
        historyProgramAttempted = true
        val hProg = buildProgram(VERTEX_SHADER, HISTORY_FRAGMENT_SHADER)
        if (hProg != 0) {
            historyProgram = hProg
            hPosLoc = GLES20.glGetAttribLocation(hProg, "aPosition")
            hTexCoordLoc = GLES20.glGetAttribLocation(hProg, "aTexCoord")
            hTexMatrixLoc = GLES20.glGetUniformLocation(hProg, "uTexMatrix")
            hHistoryTexLoc = GLES20.glGetUniformLocation(hProg, "sHistoryTex")
            hHasHistoryLoc = GLES20.glGetUniformLocation(hProg, "uHasHistory")
            hEffectCodeLoc = GLES20.glGetUniformLocation(hProg, "uEffectCode")
            hEffectIntensityLoc = GLES20.glGetUniformLocation(hProg, "uEffectIntensity")
            hTimeSecLoc = GLES20.glGetUniformLocation(hProg, "uTimeSec")
        }
    }

    private fun chooseEglConfig(display: EGLDisplay): EGLConfig? {
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val recordableAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        if (EGL14.eglChooseConfig(display, recordableAttrs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            return configs[0]
        }
        val fallbackAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        if (EGL14.eglChooseConfig(display, fallbackAttrs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            return configs[0]
        }
        return null
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        glHandler.post {
            releaseActiveInput()
            outputs.keys.toList().forEach { removeOutput(it) }

            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                if (dummyPbuffer != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
                }
                if (historyAllocated) {
                    GLES20.glDeleteFramebuffers(2, historyFbos, 0)
                    GLES20.glDeleteTextures(2, historyTexs, 0)
                    historyAllocated = false
                }
                if (oesTexId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                    oesTexId = 0
                }
                if (dummy2DTexId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(dummy2DTexId), 0)
                    dummy2DTexId = 0
                }
                if (passthroughProgram != 0) {
                    GLES20.glDeleteProgram(passthroughProgram)
                    passthroughProgram = 0
                }
                if (glProgram != 0) {
                    GLES20.glDeleteProgram(glProgram)
                    glProgram = 0
                }
                if (historyProgram != 0) {
                    GLES20.glDeleteProgram(historyProgram)
                    historyProgram = 0
                }
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                if (dummyPbuffer != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, dummyPbuffer)
                    dummyPbuffer = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            eglReady = false
            glThread.quitSafely()
        }
    }

    private fun buildProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
        if (fs == 0) {
            GLES20.glDeleteShader(vs)
            return 0
        }
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }

    companion object {
        private const val TAG = "BladeCameraFilterGL"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val HISTORY_WIDTH = 360
        private const val HISTORY_HEIGHT = 640

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            varying vec2 vScreenUv;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord.xy, 0.0, 1.0)).xy;
                vScreenUv = aTexCoord.xy;
            }
        """

        private const val PASSTHROUGH_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = vec4(texture2D(sTexture, vTexCoord).rgb, 1.0);
            }
        """

        private const val HISTORY_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            uniform sampler2D sHistoryTex;
            uniform mat4 uTexMatrix;
            uniform float uHasHistory;
            uniform int uEffectCode;
            uniform float uEffectIntensity;
            uniform float uTimeSec;
            varying vec2 vTexCoord;
            varying vec2 vScreenUv;

            void main() {
                vec3 liveCol = texture2D(sTexture, vTexCoord).rgb;
                if (uHasHistory < 0.5) {
                    gl_FragColor = vec4(liveCol, 1.0);
                    return;
                }
                if (uEffectCode == 77) {
                    float phase = mod(uTimeSec, 2.2);
                    vec3 prevFreeze = texture2D(sHistoryTex, vScreenUv).rgb;
                    gl_FragColor = vec4(phase > 0.75 ? prevFreeze : liveCol, 1.0);
                    return;
                }
                vec2 histUv = vScreenUv;
                float decay = 0.84 * clamp(uEffectIntensity, 0.25, 1.0);
                if (uEffectCode == 43) {
                    histUv = (vScreenUv - 0.5) * 0.985 + 0.5;
                    decay = 0.87 * clamp(uEffectIntensity, 0.25, 1.0);
                } else if (uEffectCode == 44) {
                    histUv = (vScreenUv - 0.5) * 0.96 + 0.5;
                    decay = 0.78 * clamp(uEffectIntensity, 0.25, 1.0);
                } else if (uEffectCode == 42) {
                    histUv = vScreenUv + vec2(0.008, 0.0);
                    decay = 0.82 * clamp(uEffectIntensity, 0.25, 1.0);
                }
                vec3 prev = texture2D(sHistoryTex, clamp(histUv, 0.0, 1.0)).rgb;
                gl_FragColor = vec4(mix(liveCol, prev, decay), 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            uniform sampler2D sHistoryTex;
            uniform mat4 uTexMatrix;
            uniform vec2 uTexelSize;
            uniform float uBrightness;
            uniform float uContrast;
            uniform float uSaturation;
            uniform float uWarmth;
            uniform float uSharpness;
            uniform float uSmoothAmount;
            uniform float uSoftGlow;
            uniform float uHdrBoost;
            uniform vec4 uTintColor;
            uniform float uVignette;
            uniform float uGrayscale;
            uniform float uSepia;
            uniform float uFadeLift;
            uniform float uBeautyGlow;
            uniform float uIsIdentity;
            uniform int uEffectCode;
            uniform float uEffectIntensity;
            uniform float uTimeSec;
            uniform float uHasHistory;
            varying vec2 vTexCoord;
            varying vec2 vScreenUv;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec2 wrapSafeUv(vec2 uv) {
                vec2 m = mod(abs(uv), 2.0);
                return mix(m, 2.0 - m, step(1.0, m));
            }

            vec3 sampleCameraScreen(vec2 screenUv) {
                vec2 safe = wrapSafeUv(screenUv);
                vec2 mapped = (uTexMatrix * vec4(safe, 0.0, 1.0)).xy;
                return texture2D(sTexture, mapped).rgb;
            }

            vec2 rotatePoint(vec2 p, float angle) {
                float c = cos(angle);
                float s = sin(angle);
                return vec2(p.x * c - p.y * s, p.x * s + p.y * c);
            }

            vec2 computeEffectScreenUv(vec2 uv, int code, float amt, float t) {
                vec2 centered = uv - 0.5;
                if (code == 1) { // Smooth Motion
                    vec2 sway = vec2(sin(t * 1.6) * 0.015, cos(t * 1.2) * 0.015) * amt;
                    return centered * 0.96 + sway + 0.5;
                } else if (code == 8) { // Camera Shake
                    vec2 sh = vec2(sin(t * 28.0) * 0.024, cos(t * 34.0) * 0.022) * amt;
                    return centered * 0.93 + sh + 0.5;
                } else if (code == 9) { // Micro Shake
                    vec2 sh = vec2(sin(t * 44.0) * 0.009, cos(t * 51.0) * 0.008) * amt;
                    return centered * 0.97 + sh + 0.5;
                } else if (code == 10) { // Handheld Shake
                    vec2 sh = vec2(sin(t * 5.2) * 0.018 + sin(t * 13.0) * 0.007, cos(t * 4.3) * 0.020) * amt;
                    return rotatePoint(centered * 0.94, sin(t * 3.1) * 0.025 * amt) + sh + 0.5;
                } else if (code == 11 || code == 16) { // Zoom In / Dolly In
                    float p = fract(t * 0.35);
                    float scale = mix(1.0, 0.62, p * amt);
                    return centered * scale + 0.5;
                } else if (code == 12 || code == 17) { // Zoom Out / Dolly Out
                    float p = fract(t * 0.35);
                    float scale = mix(0.65, 1.0, p * amt + (1.0 - amt));
                    return centered * scale + 0.5;
                } else if (code == 13) { // Dynamic Zoom
                    float scale = 0.84 - 0.16 * sin(t * 2.4) * amt;
                    return centered * scale + 0.5;
                } else if (code == 14) { // Punch Zoom
                    float f14 = max(0.0, 1.0 - fract(t * 1.6) * 2.2);
                    float beat = f14 * f14;
                    float scale = 1.0 - 0.24 * beat * amt;
                    return centered * scale + 0.5;
                } else if (code == 15 || code == 36) { // Zoom Shake / Shake Zoom
                    float beat = 0.88 - 0.12 * sin(t * 3.5) * amt;
                    vec2 sh = vec2(sin(t * 32.0) * 0.022, cos(t * 37.0) * 0.022) * amt;
                    return centered * beat + sh + 0.5;
                } else if (code == 18) { // Pan Left
                    float p = fract(t * 0.35) * 0.28 * amt;
                    return vec2(centered.x * 0.80 + 0.10 - p, centered.y * 0.80) + 0.5;
                } else if (code == 19) { // Pan Right
                    float p = fract(t * 0.35) * 0.28 * amt;
                    return vec2(centered.x * 0.80 - 0.10 + p, centered.y * 0.80) + 0.5;
                } else if (code == 20) { // Pan Up
                    float p = fract(t * 0.35) * 0.28 * amt;
                    return vec2(centered.x * 0.80, centered.y * 0.80 + 0.10 - p) + 0.5;
                } else if (code == 21) { // Pan Down
                    float p = fract(t * 0.35) * 0.28 * amt;
                    return vec2(centered.x * 0.80, centered.y * 0.80 - 0.10 + p) + 0.5;
                } else if (code == 22) { // Tilt Up
                    float tilt = -0.18 * sin(t * 1.8) * amt;
                    vec2 p = centered * 0.86;
                    p.x /= (1.0 + p.y * tilt);
                    p.y += sin(t * 1.8) * 0.06 * amt;
                    return p + 0.5;
                } else if (code == 23) { // Tilt Down
                    float tilt = 0.18 * sin(t * 1.8) * amt;
                    vec2 p = centered * 0.86;
                    p.x /= (1.0 + p.y * tilt);
                    p.y -= sin(t * 1.8) * 0.06 * amt;
                    return p + 0.5;
                } else if (code == 24) { // Spin
                    return rotatePoint(centered * 0.82, t * 2.6 * amt) + 0.5;
                } else if (code == 25) { // Rotate
                    return rotatePoint(centered * 0.88, sin(t * 1.8) * 0.35 * amt) + 0.5;
                } else if (code == 26) { // 3D Rotate
                    float a = t * 1.8;
                    float tiltX = cos(a) * 0.24 * amt;
                    float tiltY = sin(a) * 0.24 * amt;
                    vec2 p = centered * 0.84;
                    float denom = max(0.55, 1.0 + p.x * tiltX + p.y * tiltY);
                    return rotatePoint(p / denom, sin(a) * 0.14 * amt) + 0.5;
                } else if (code == 27) { // Bounce
                    float b = abs(sin(t * 4.5)) * 0.08 * amt;
                    return vec2(centered.x * 0.90, centered.y * 0.90 + b - 0.04 * amt) + 0.5;
                } else if (code == 28) { // Pulse
                    float s28 = abs(sin(t * 3.8));
                    float beat = 1.0 - 0.14 * (s28 * s28 * s28) * amt;
                    return centered * beat + 0.5;
                } else if (code == 29) { // Wiggle
                    vec2 w = vec2(sin(t * 9.0 + uv.y * 8.0) * 0.022, cos(t * 7.5 + uv.x * 6.0) * 0.015) * amt;
                    return centered * 0.94 + w + 0.5;
                } else if (code == 30) { // Swing
                    return rotatePoint(centered * 0.90, sin(t * 2.8) * 0.18 * amt) + 0.5;
                } else if (code == 31) { // Jitter
                    vec2 j = vec2(hash12(vec2(floor(t * 24.0), 1.0)) - 0.5, hash12(vec2(floor(t * 24.0), 7.0)) - 0.5) * 0.045 * amt;
                    return centered * 0.95 + j + 0.5;
                } else if (code == 32) { // Vibrate
                    vec2 v = vec2(sin(t * 70.0) * 0.016, cos(t * 82.0) * 0.016) * amt;
                    return centered * 0.96 + v + 0.5;
                } else if (code == 33) { // Floating Motion
                    vec2 fl = vec2(sin(t * 1.4) * 0.035, cos(t * 1.1) * 0.045) * amt;
                    return rotatePoint(centered * 0.90, sin(t * 0.9) * 0.05 * amt) + fl + 0.5;
                } else if (code == 34) { // Wave Motion
                    vec2 wv = vec2(sin(uv.y * 14.0 + t * 5.0) * 0.026, cos(uv.x * 10.0 + t * 4.0) * 0.016) * amt;
                    return centered * 0.95 + wv + 0.5;
                } else if (code == 35) { // Elastic Motion
                    float p = fract(t * 1.2);
                    float elastic = sin(p * 12.0) * exp(-p * 3.5) * 0.18 * amt;
                    return vec2(centered.x * (1.0 - elastic), centered.y * (1.0 + elastic * 0.7)) + 0.5;
                } else if (code == 37) { // Spin Zoom
                    float sc = 0.84 - 0.16 * abs(sin(t * 2.2)) * amt;
                    return rotatePoint(centered * sc, t * 2.2 * amt) + 0.5;
                } else if (code == 75) { // Mirror
                    return vec2(0.5 - abs(uv.x - 0.5), uv.y);
                } else if (code == 76) { // Kaleidoscope
                    float r = length(centered);
                    float baseAng = (dot(centered, centered) > 0.00001) ? atan(centered.y, centered.x) : 0.0;
                    float a = baseAng + t * 0.45 * amt;
                    float seg = 1.0471975; // 60 degrees
                    a = mod(a, seg);
                    a = abs(a - seg * 0.5);
                    return vec2(cos(a), sin(a)) * r + 0.5;
                }
                return uv;
            }

            vec3 thermalPalette(float lum) {
                vec3 c0 = vec3(0.08, 0.04, 0.35);
                vec3 c1 = vec3(0.68, 0.06, 0.56);
                vec3 c2 = vec3(0.96, 0.38, 0.05);
                vec3 c3 = vec3(1.00, 0.92, 0.25);
                vec3 c4 = vec3(1.00, 1.00, 0.96);
                if (lum < 0.25) return mix(c0, c1, lum * 4.0);
                if (lum < 0.50) return mix(c1, c2, (lum - 0.25) * 4.0);
                if (lum < 0.75) return mix(c2, c3, (lum - 0.50) * 4.0);
                return mix(c3, c4, (lum - 0.75) * 4.0);
            }

            void main() {
                if (uEffectCode == 0 && uIsIdentity > 0.5) {
                    gl_FragColor = vec4(texture2D(sTexture, vTexCoord).rgb, 1.0);
                    return;
                }

                float amt = clamp(uEffectIntensity, 0.0, 1.0);
                vec2 fxUv = (uEffectCode == 0)
                    ? vScreenUv
                    : computeEffectScreenUv(vScreenUv, uEffectCode, amt, uTimeSec);

                // Glitch horizontal line displacement
                if (uEffectCode == 61 && amt > 0.01) {
                    float band = floor(fxUv.y * 18.0);
                    float trig = step(0.72, hash12(vec2(band, floor(uTimeSec * 14.0))));
                    float shift = (hash12(vec2(floor(uTimeSec * 19.0), band)) - 0.5) * 0.14 * amt * trig;
                    fxUv.x += shift;
                } else if (uEffectCode == 60 && amt > 0.01) { // VHS tape jitter
                    float bar = smoothstep(0.06, 0.0, abs(fract(uTimeSec * 0.35) - fxUv.y));
                    fxUv.x += (sin(fxUv.y * 80.0 + uTimeSec * 40.0) * 0.005 + bar * 0.025) * amt;
                }

                vec3 center;
                if (uEffectCode == 0) {
                    center = texture2D(sTexture, vTexCoord).rgb;
                } else {
                    center = sampleCameraScreen(fxUv);
                }

                // Multi-tap Blur / Bokeh / RGB Shift / Double Vision / Temporal Trails
                if (uEffectCode == 2 || uEffectCode == 38 || uEffectCode == 39) { // Motion Blur / Blur Motion / Directional
                    vec2 dir = (uEffectCode == 39)
                        ? vec2(0.018, -0.008) * amt
                        : vec2(cos(uTimeSec * 3.0) * 0.016, sin(uTimeSec * 3.0) * 0.010) * amt;
                    vec3 acc = center;
                    acc += sampleCameraScreen(fxUv + dir * 0.4);
                    acc += sampleCameraScreen(fxUv - dir * 0.4);
                    acc += sampleCameraScreen(fxUv + dir);
                    acc += sampleCameraScreen(fxUv - dir);
                    center = acc * 0.2;
                } else if (uEffectCode == 40) { // Radial Motion Blur
                    vec2 d = (fxUv - 0.5) * 0.065 * amt;
                    vec3 acc = center;
                    acc += sampleCameraScreen(fxUv - d * 0.33);
                    acc += sampleCameraScreen(fxUv - d * 0.66);
                    acc += sampleCameraScreen(fxUv + d * 0.33);
                    acc += sampleCameraScreen(fxUv + d * 0.66);
                    center = acc * 0.2;
                } else if (uEffectCode == 54 || uEffectCode == 55 || uEffectCode == 56) { // Bokeh / Background Blur / Focus Blur
                    float distCenter = length(fxUv - 0.5);
                    float blurMask = (uEffectCode == 54) ? 1.0 : smoothstep(0.18, 0.52, distCenter);
                    float rad = (uEffectCode == 54 ? 0.015 : 0.020) * amt * blurMask;
                    if (rad > 0.001) {
                        vec3 acc = center;
                        acc += sampleCameraScreen(fxUv + vec2(rad, 0.0));
                        acc += sampleCameraScreen(fxUv + vec2(-rad, 0.0));
                        acc += sampleCameraScreen(fxUv + vec2(0.0, rad));
                        acc += sampleCameraScreen(fxUv + vec2(0.0, -rad));
                        acc += sampleCameraScreen(fxUv + vec2(rad * 0.7, rad * 0.7));
                        acc += sampleCameraScreen(fxUv + vec2(-rad * 0.7, -rad * 0.7));
                        acc += sampleCameraScreen(fxUv + vec2(-rad * 0.7, rad * 0.7));
                        acc += sampleCameraScreen(fxUv + vec2(rad * 0.7, -rad * 0.7));
                        center = acc / 9.0;
                    }
                } else if (uEffectCode == 45) { // Double Vision
                    vec2 sep = vec2(0.026 * sin(uTimeSec * 3.2) + 0.018, 0.012 * cos(uTimeSec * 2.5)) * amt;
                    vec3 ghost = sampleCameraScreen(fxUv + sep);
                    center = mix(center, ghost, 0.45);
                } else if (uEffectCode == 61 || uEffectCode == 62) { // Glitch / RGB Shift
                    float split = (uEffectCode == 61 ? 0.016 : 0.014) * amt;
                    float r = sampleCameraScreen(fxUv + vec2(split, 0.0)).r;
                    float b = sampleCameraScreen(fxUv - vec2(split, 0.0)).b;
                    center = vec3(r, center.g, b);
                } else if (uEffectCode == 63 || uEffectCode == 68) { // Chromatic Aberration / Prism
                    vec2 dir = (fxUv - 0.5) * (0.045 * amt);
                    float r = sampleCameraScreen(fxUv + dir).r;
                    float b = sampleCameraScreen(fxUv - dir).b;
                    center = vec3(r, center.g, b);
                } else if (uEffectCode == 60) { // VHS chroma bleed
                    float r = sampleCameraScreen(fxUv + vec2(0.009 * amt, 0.0)).r;
                    float b = sampleCameraScreen(fxUv - vec2(0.009 * amt, 0.0)).b;
                    center = vec3(r, center.g, b);
                } else if (uEffectCode == 51 && amt > 0.01) { // Neon Glow (Sobel luminance edge neon)
                    vec2 e = vec2(0.004, 0.004);
                    vec3 lumaK = vec3(0.299, 0.587, 0.114);
                    float cL = dot(sampleCameraScreen(fxUv - vec2(e.x, 0.0)), lumaK);
                    float cR = dot(sampleCameraScreen(fxUv + vec2(e.x, 0.0)), lumaK);
                    float cU = dot(sampleCameraScreen(fxUv - vec2(0.0, e.y)), lumaK);
                    float cD = dot(sampleCameraScreen(fxUv + vec2(0.0, e.y)), lumaK);
                    float edge = clamp((abs(cR - cL) + abs(cD - cU)) * 5.0 * amt, 0.0, 1.0);
                    vec3 neonCol = vec3(0.15 + 0.85 * sin(uTimeSec * 2.0 + fxUv.y * 4.0) * 0.5 + 0.4, 0.9, 1.0);
                    center = clamp(center * 0.9 + neonCol * edge * 0.85, 0.0, 1.0);
                }

                // Temporal buffer composite (Motion Trail, Afterimage, Ghost Trail, Echo, Freeze Frame)
                if (uHasHistory > 0.5) {
                    if (uEffectCode == 77) { // Freeze Frame
                        float phase = mod(uTimeSec, 2.2);
                        if (phase > 0.75) {
                            center = texture2D(sHistoryTex, clamp(fxUv, 0.0, 1.0)).rgb;
                        }
                    } else if (uEffectCode == 41 || uEffectCode == 42 || uEffectCode == 43 || uEffectCode == 44) {
                        vec3 hist = texture2D(sHistoryTex, clamp(vScreenUv, 0.0, 1.0)).rgb;
                        if (uEffectCode == 42) { // Afterimage slight tint
                            center = mix(center, hist * vec3(1.08, 0.92, 1.12), 0.52 * amt);
                        } else if (uEffectCode == 43) { // Ghost Trail
                            center = max(center, hist * (0.92 * amt));
                        } else {
                            center = mix(center, hist, 0.50 * amt);
                        }
                    }
                }

                vec3 color = center;

                // Apply Filter/Beauty shader pipeline when non-identity
                if (uIsIdentity < 0.5) {
                    if (uSmoothAmount > 0.01 || uSharpness > 0.01 || uSoftGlow > 0.01) {
                        vec2 stepUv = uTexelSize * (1.2 + uSmoothAmount * 1.4);
                        vec2 baseTex = (uEffectCode == 0) ? vTexCoord : (uTexMatrix * vec4(wrapSafeUv(fxUv), 0.0, 1.0)).xy;
                        vec3 n0 = texture2D(sTexture, clamp(baseTex + vec2(-stepUv.x, -stepUv.y), 0.0, 1.0)).rgb;
                        vec3 n1 = texture2D(sTexture, clamp(baseTex + vec2( stepUv.x, -stepUv.y), 0.0, 1.0)).rgb;
                        vec3 n2 = texture2D(sTexture, clamp(baseTex + vec2(-stepUv.x,  stepUv.y), 0.0, 1.0)).rgb;
                        vec3 n3 = texture2D(sTexture, clamp(baseTex + vec2( stepUv.x,  stepUv.y), 0.0, 1.0)).rgb;

                        if (uSmoothAmount > 0.01) {
                            float k = 32.0;
                            vec3 d0 = n0 - color; float w0 = exp(-dot(d0, d0) * k);
                            vec3 d1 = n1 - color; float w1 = exp(-dot(d1, d1) * k);
                            vec3 d2 = n2 - color; float w2 = exp(-dot(d2, d2) * k);
                            vec3 d3 = n3 - color; float w3 = exp(-dot(d3, d3) * k);
                            float wSum = 1.0 + w0 + w1 + w2 + w3;
                            vec3 denoised = (color + n0 * w0 + n1 * w1 + n2 * w2 + n3 * w3) / wSum;
                            float skinLikeness = clamp((color.r - color.b) * 3.2 + 0.35, 0.35, 1.0);
                            color = mix(color, denoised, clamp(uSmoothAmount * skinLikeness, 0.0, 0.78));
                        }

                        vec3 avgNeighbor = (n0 + n1 + n2 + n3) * 0.25;
                        if (uSharpness > 0.01) {
                            vec3 detail = clamp(color - avgNeighbor, vec3(-0.18), vec3(0.18));
                            color = clamp(color + detail * (uSharpness * 1.35), 0.0, 1.0);
                        }

                        if (uSoftGlow > 0.01) {
                            float lumN = dot(avgNeighbor, vec3(0.299, 0.587, 0.114));
                            vec3 bloom = max(avgNeighbor - vec3(0.38), vec3(0.0)) * 1.35;
                            color = clamp(color + bloom * (uSoftGlow * (0.55 + 0.45 * lumN)), 0.0, 1.0);
                        }
                    }

                    float lum = dot(color, vec3(0.299, 0.587, 0.114));
                    if (uHdrBoost > 0.01) {
                        float invL = max(0.0, 1.0 - lum);
                        float shadowWeight = invL * invL;
                        color = color + color * (shadowWeight * uHdrBoost * 0.95);
                        color = color / (1.0 + max(color - vec3(0.75), vec3(0.0)) * (uHdrBoost * 0.45));
                    }
                    if (uBeautyGlow > 0.01) {
                        float faceLumBoost = (1.0 - smoothstep(0.55, 0.95, lum)) * uBeautyGlow * 0.24;
                        color = clamp(color + vec3(faceLumBoost * 1.02, faceLumBoost * 0.99, faceLumBoost * 0.95), 0.0, 1.0);
                    }

                    color = clamp(color + vec3(uBrightness), 0.0, 1.0);
                    if (uFadeLift > 0.001) {
                        color = mix(vec3(uFadeLift), vec3(1.0 - uFadeLift * 0.25), color);
                    }
                    color = clamp((color - 0.5) * uContrast + 0.5, 0.0, 1.0);

                    if (abs(uWarmth) > 0.005) {
                        color.r = clamp(color.r * (1.0 + uWarmth * 0.24), 0.0, 1.0);
                        color.g = clamp(color.g * (1.0 + uWarmth * 0.04), 0.0, 1.0);
                        color.b = clamp(color.b * (1.0 - uWarmth * 0.24), 0.0, 1.0);
                    }

                    float grayLum = dot(color, vec3(0.299, 0.587, 0.114));
                    color = clamp(mix(vec3(grayLum), color, uSaturation), 0.0, 1.0);

                    if (uGrayscale > 0.01) {
                        float m = dot(color, vec3(0.299, 0.587, 0.114));
                        color = mix(color, vec3(m), uGrayscale);
                    }
                    if (uSepia > 0.01) {
                        vec3 sep = vec3(
                            dot(color, vec3(0.393, 0.769, 0.189)),
                            dot(color, vec3(0.349, 0.686, 0.168)),
                            dot(color, vec3(0.272, 0.534, 0.131))
                        );
                        color = mix(color, clamp(sep, 0.0, 1.0), uSepia);
                    }
                    if (uTintColor.a > 0.005) {
                        color = mix(color, uTintColor.rgb, uTintColor.a);
                    }
                    if (uVignette > 0.01) {
                        vec2 vc = vScreenUv - 0.5;
                        float dist = dot(vc, vc) * 2.4;
                        float vig = clamp(1.0 - dist * uVignette, 0.55, 1.0);
                        color *= vig;
                    }
                }

                // Visual Effects Pass (post-filter overlays & stylization)
                if (uEffectCode != 0 && amt > 0.01) {
                    if (uEffectCode == 46) { // Flash
                        float fp = max(0.0, 1.0 - fract(uTimeSec * 1.25) * 3.0);
                        float pulse = (fp * fp) * 0.72 * amt;
                        color = clamp(color + vec3(pulse), 0.0, 1.0);
                    } else if (uEffectCode == 47) { // Strobe
                        float st = step(0.5, fract(uTimeSec * 8.0));
                        color = clamp(color * mix(0.75, 1.38, st * amt) + vec3(st * 0.18 * amt), 0.0, 1.0);
                    } else if (uEffectCode == 48) { // Light Leak
                        float sweep = 0.5 + 0.5 * sin(uTimeSec * 1.4);
                        vec2 lp = vec2(0.15 + 0.7 * sweep, 0.25);
                        float d = exp(-dot(vScreenUv - lp, vScreenUv - lp) * 3.8);
                        vec3 leak = mix(vec3(1.0, 0.45, 0.15), vec3(1.0, 0.85, 0.35), vScreenUv.x);
                        color = clamp(color + leak * (d * 0.58 * amt), 0.0, 1.0);
                    } else if (uEffectCode == 49) { // Lens Flare
                        vec2 src = vec2(0.25 + 0.25 * sin(uTimeSec * 0.9), 0.22);
                        float orb = exp(-dot(vScreenUv - src, vScreenUv - src) * 18.0);
                        float streak = exp(-abs(vScreenUv.y - src.y) * 38.0) * exp(-abs(vScreenUv.x - src.x) * 3.5);
                        vec2 sec = 1.0 - src;
                        float ghostRing = exp(-abs(length(vScreenUv - sec) - 0.12) * 42.0) * 0.45;
                        color = clamp(color + vec3(1.0, 0.92, 0.72) * ((orb + streak * 0.75 + ghostRing) * 0.75 * amt), 0.0, 1.0);
                    } else if (uEffectCode == 50 || uEffectCode == 70 || uEffectCode == 69) { // Glow / Soft Glow / Dream
                        float strength = (uEffectCode == 69) ? 0.38 : 0.30;
                        float l = dot(color, vec3(0.299, 0.587, 0.114));
                        vec3 halo = max(color - vec3(0.45), vec3(0.0)) * 1.2 + vec3(0.06, 0.04, 0.08);
                        color = clamp(color + halo * (strength * amt * (0.5 + l)), 0.0, 1.0);
                        if (uEffectCode == 69) {
                            color = mix(color, color * 0.95 + vec3(0.07, 0.03, 0.09), 0.45 * amt);
                        }
                    } else if (uEffectCode == 52 || uEffectCode == 53) { // Sparkle / Glitter
                        vec2 cell = floor(vScreenUv * (uEffectCode == 53 ? 22.0 : 12.0));
                        vec2 f = fract(vScreenUv * (uEffectCode == 53 ? 22.0 : 12.0)) - 0.5;
                        float rnd = hash12(cell);
                        float sp = max(0.0, sin(uTimeSec * (3.0 + rnd * 5.0) + rnd * 12.0));
                        float sp2 = sp * sp;
                        float tw = sp2 * sp2 * sp2;
                        float star = exp(-(abs(f.x) * abs(f.y)) * 110.0) * exp(-dot(f, f) * 12.0);
                        if (rnd > 0.65) {
                            color = clamp(color + vec3(1.0, 0.96, 0.85) * (star * tw * 1.8 * amt), 0.0, 1.0);
                        }
                    } else if (uEffectCode == 57) { // Vignette
                        vec2 vc = vScreenUv - 0.5;
                        float v = clamp(1.0 - dot(vc, vc) * 2.5 * amt, 0.25, 1.0);
                        color *= v;
                    } else if (uEffectCode == 58) { // Film Grain
                        float grain = (hash12(vScreenUv * 420.0 + fract(uTimeSec * 29.0) * 100.0) - 0.5) * 0.20 * amt;
                        color = clamp(color + vec3(grain), 0.0, 1.0);
                    } else if (uEffectCode == 59 || uEffectCode == 72) { // Retro Film / Vintage
                        float grain = (hash12(vScreenUv * 320.0 + fract(uTimeSec * 24.0) * 70.0) - 0.5) * 0.14 * amt;
                        vec3 sep = vec3(
                            dot(color, vec3(0.393, 0.769, 0.189)),
                            dot(color, vec3(0.349, 0.686, 0.168)),
                            dot(color, vec3(0.272, 0.534, 0.131))
                        );
                        color = mix(color, clamp(sep + vec3(0.04, 0.02, 0.0), 0.0, 1.0), 0.42 * amt);
                        color = clamp(color + vec3(grain), 0.0, 1.0);
                    } else if (uEffectCode == 60) { // VHS scanlines + timestamp grit
                        float scan = 0.92 + 0.08 * sin(vScreenUv.y * 480.0);
                        float grain = (hash12(vScreenUv * 260.0 + fract(uTimeSec * 30.0) * 90.0) - 0.5) * 0.10 * amt;
                        color = clamp(color * scan + vec3(grain), 0.0, 1.0);
                    } else if (uEffectCode == 64) { // Color Flicker
                        vec3 shift = vec3(
                            1.0 + 0.24 * sin(uTimeSec * 14.0),
                            1.0 + 0.24 * sin(uTimeSec * 14.0 + 2.094),
                            1.0 + 0.24 * sin(uTimeSec * 14.0 + 4.188)
                        );
                        color = clamp(mix(color, color * shift, amt), 0.0, 1.0);
                    } else if (uEffectCode == 65 || uEffectCode == 66) { // Screen Flicker / Light Flicker
                        float fl = 1.0 + (sin(uTimeSec * 38.0) * 0.18 + sin(uTimeSec * 17.0) * 0.10) * amt;
                        color = clamp(color * fl, 0.0, 1.0);
                    } else if (uEffectCode == 67 || uEffectCode == 68) { // Rainbow / Prism
                        float p = vScreenUv.x + vScreenUv.y * 0.5 + uTimeSec * 0.25;
                        vec3 rb = 0.5 + 0.5 * cos(6.28318 * (p + vec3(0.0, 0.33, 0.67)));
                        float w = (uEffectCode == 67) ? 0.34 : 0.22;
                        color = clamp(mix(color, clamp(color + rb * 0.45, 0.0, 1.0), w * amt), 0.0, 1.0);
                    } else if (uEffectCode == 71) { // Cinematic
                        float lumC = dot(color, vec3(0.299, 0.587, 0.114));
                        vec3 tealOrange = mix(vec3(0.04, 0.20, 0.28), vec3(1.0, 0.72, 0.48), lumC);
                        color = mix(color, clamp((color - 0.5) * 1.22 + 0.5, 0.0, 1.0) * 0.85 + tealOrange * 0.18, 0.65 * amt);
                        vec2 vc = vScreenUv - 0.5;
                        color *= clamp(1.0 - dot(vc, vc) * 1.2 * amt, 0.5, 1.0);
                    } else if (uEffectCode == 73) { // Thermal
                        float lumT = dot(color, vec3(0.299, 0.587, 0.114));
                        color = mix(color, thermalPalette(lumT), amt);
                    } else if (uEffectCode == 74) { // Negative
                        color = mix(color, 1.0 - color, amt);
                    } else if (uEffectCode == 78 || uEffectCode == 79) { // Particle Effect / Dust
                        vec2 uvP = vScreenUv + vec2(uTimeSec * 0.04, -uTimeSec * 0.07);
                        vec2 cell = floor(uvP * 14.0);
                        vec2 f = fract(uvP * 14.0) - 0.5;
                        float rnd = hash12(cell);
                        if (rnd > 0.68) {
                            float dotGlow = exp(-dot(f, f) * (uEffectCode == 78 ? 28.0 : 52.0));
                            vec3 pCol = (uEffectCode == 78) ? vec3(1.0, 0.90, 0.55) : vec3(0.95, 0.92, 0.88);
                            color = clamp(color + pCol * (dotGlow * 0.85 * amt), 0.0, 1.0);
                        }
                    } else if (uEffectCode == 3) { // Slow Motion visual shimmer
                        float wave = 0.04 * sin(vScreenUv.y * 6.0 - uTimeSec * 1.5) * amt;
                        color = clamp(color + vec3(0.0, wave, wave * 1.4), 0.0, 1.0);
                    } else if (uEffectCode == 4 || uEffectCode == 5 || uEffectCode == 6 || uEffectCode == 7) { // Speed effects radial speed lines
                        vec2 d = vScreenUv - 0.5;
                        float r = length(d);
                        float ang = (dot(d, d) > 0.00001) ? atan(d.y, d.x) : 0.0;
                        float sl = max(0.0, sin(ang * 24.0 + uTimeSec * 16.0));
                        float sl2 = sl * sl;
                        float sl4 = sl2 * sl2;
                        float lines = (sl4 * sl4) * smoothstep(0.30, 0.62, r);
                        color = clamp(color + vec3(lines * 0.22 * amt), 0.0, 1.0);
                    }
                }

                gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
        """
    }
}
