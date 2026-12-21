package com.example.capabilities.hands

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Servicio de accesibilidad que da "manos" a MUR (Fase 3.10): lectura de la
 * estructura de la pantalla, captura visual puntual bajo demanda (API 30+,
 * solo en memoria, sin guardar en disco) y ejecución de toques, escrituras y
 * deslizamientos.
 *
 * Idea portada de nanoMuse, reescrita y acotada:
 *  - la pantalla es el **último** escalón (antes: skill → MCP → navegador);
 *  - por defecto lee el árbol de accesibilidad (barato y sin modelo de visión)
 *    y solo toma captura visual cuando la persona lo pide o la interfaz no
 *    expone elementos claros;
 *  - toda acción pasa por el guard de MUR y por la tarjeta de aprobación.
 */
class MurHandsService : AccessibilityService() {

    /** Elemento visible accionable, numerado para que el modelo lo referencie. */
    data class HandsElement(
        val index: Int,
        val role: String,
        val label: String,
        val centerX: Int,
        val centerY: Int,
        val clickable: Boolean,
    )

    /** Captura JPEG comprimida en memoria (nunca persistida en disco). */
    data class ScreenCaptureFrame(
        val jpegBytes: ByteArray,
        val width: Int,
        val height: Int,
        val activePackage: String,
        val timestampMs: Long = System.currentTimeMillis(),
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _enabled.value = true
        serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            notificationTimeout = 100
        }
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // No se procesan eventos: la lectura es bajo demanda desde la tool.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        _enabled.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        _enabled.value = false
        super.onDestroy()
    }

    /**
     * Toma una única captura visual de la pantalla actual bajo demanda (Android 11+ / API 30+).
     * Se comprime a JPEG en memoria y jamás se guarda en disco.
     */
    suspend fun captureScreenJpeg(
        maxWidth: Int = 1024,
        quality: Int = 78,
    ): Result<ScreenCaptureFrame> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(
                UnsupportedOperationException(
                    "La captura visual de pantalla requiere Android 11 o superior; seguiré usando el árbol de accesibilidad.",
                ),
            )
        }
        val pkg = activeAppPackage()
        val firstAttempt = takeScreenshotOnce(maxWidth, quality, pkg)
        if (firstAttempt.isSuccess) return firstAttempt

        val err = firstAttempt.exceptionOrNull()
        if (err is IntervalTooShortException) {
            delay(1_100L)
            return takeScreenshotOnce(maxWidth, quality, pkg)
        }
        return firstAttempt
    }

    private class IntervalTooShortException(message: String) : Exception(message)

    private suspend fun takeScreenshotOnce(
        maxWidth: Int,
        quality: Int,
        activePackage: String,
    ): Result<ScreenCaptureFrame> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(UnsupportedOperationException("Requiere Android 11+."))
        }
        val rawResult = withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine<Result<ScreenshotResult>> { cont ->
                runCatching {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                if (cont.isActive) cont.resume(Result.success(screenshot))
                                else runCatching { screenshot.hardwareBuffer.close() }
                            }

                            override fun onFailure(errorCode: Int) {
                                val ex = when (errorCode) {
                                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                                        IntervalTooShortException("Espera un instante antes de volver a capturar la pantalla.")
                                    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                                        IllegalStateException("El servicio Manos no tiene permiso de captura (reabre Ajustes > Accesibilidad > MUR Manos).")
                                    ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                                        IllegalStateException("No se encontró una pantalla válida para capturar.")
                                    6 -> // ERROR_TAKE_SCREENSHOT_SECURE_WINDOW (API 33+)
                                        SecurityException("Esta app protege su contenido (FLAG_SECURE) y bloquea capturas de pantalla.")
                                    else ->
                                        IllegalStateException("Android no permitió capturar la pantalla (código $errorCode).")
                                }
                                if (cont.isActive) cont.resume(Result.failure(ex))
                            }
                        },
                    )
                }.onFailure { err ->
                    if (cont.isActive) cont.resume(Result.failure(err))
                }
            }
        } ?: return Result.failure(IllegalStateException("La captura de pantalla tardó demasiado y se canceló."))

        val screenshot = rawResult.getOrElse { return Result.failure(it) }
        return withContext(Dispatchers.IO) {
            val buffer = screenshot.hardwareBuffer
            var hwBitmap: Bitmap? = null
            var swBitmap: Bitmap? = null
            var scaledBitmap: Bitmap? = null
            try {
                hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    ?: return@withContext Result.failure(IllegalStateException("No se pudo leer el buffer de imagen de la pantalla."))
                swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: return@withContext Result.failure(IllegalStateException("No se pudo convertir la captura de pantalla."))
                val targetWidth = maxWidth.coerceIn(320, 1440)
                val finalBitmap = if (swBitmap.width > targetWidth) {
                    val ratio = targetWidth.toFloat() / swBitmap.width.toFloat()
                    val targetHeight = (swBitmap.height * ratio).roundToInt().coerceAtLeast(1)
                    scaledBitmap = Bitmap.createScaledBitmap(swBitmap, targetWidth, targetHeight, true)
                    scaledBitmap
                } else {
                    swBitmap
                }
                val out = ByteArrayOutputStream()
                val compressed = finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(45, 92), out)
                if (!compressed) {
                    return@withContext Result.failure(IllegalStateException("No se pudo comprimir la captura de pantalla."))
                }
                Result.success(
                    ScreenCaptureFrame(
                        jpegBytes = out.toByteArray(),
                        width = finalBitmap.width,
                        height = finalBitmap.height,
                        activePackage = activePackage,
                    ),
                )
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                if (scaledBitmap != null && scaledBitmap !== swBitmap) runCatching { scaledBitmap.recycle() }
                runCatching { swBitmap?.recycle() }
                runCatching { hwBitmap?.recycle() }
                runCatching { buffer.close() }
            }
        }
    }

    /**
     * Recorre la ventana activa y devuelve los elementos accionables o con
     * texto, numerados y con su centro en pantalla. Se limita a [maxElements]
     * para no inundar el prompt (nanoMuse usa ~60).
     */
    fun screenElements(maxElements: Int = 60): List<HandsElement> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<HandsElement>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && out.size < maxElements && guard < 500) {
            guard++
            val node = queue.removeFirst()
            val label = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
            val clickable = node.isClickable
            val role = roleOf(node.className?.toString().orEmpty())
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if ((label.isNotEmpty() || clickable) && bounds.width() > 0 && bounds.height() > 0) {
                out += HandsElement(
                    index = out.size + 1,
                    role = role,
                    label = label.ifBlank { role },
                    centerX = bounds.centerX(),
                    centerY = bounds.centerY(),
                    clickable = clickable,
                )
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return out
    }

    /** Paquete de la app en primer plano (para saber dónde estamos). */
    fun activeAppPackage(): String =
        rootInActiveWindow?.packageName?.toString().orEmpty()

    fun tap(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()); lineTo(x + 1f, y + 1f) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return dispatch(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun tapElement(element: HandsElement): Boolean = tap(element.centerX, element.centerY)

    /** Escribe en el campo con foco (ACTION_SET_TEXT). */
    fun type(text: String): Boolean {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        focused.recycle()
        return ok
    }

    fun swipe(direction: String): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val cx = w / 2
        val cy = h / 2
        val from: Pair<Int, Int>
        val to: Pair<Int, Int>
        when (direction.lowercase()) {
            "up" -> {
                from = cx to (h * 0.70).toInt()
                to = cx to (h * 0.30).toInt()
            }

            "down" -> {
                from = cx to (h * 0.30).toInt()
                to = cx to (h * 0.70).toInt()
            }

            "left" -> {
                from = (w * 0.75).toInt() to cy
                to = (w * 0.25).toInt() to cy
            }

            else -> {
                from = (w * 0.25).toInt() to cy
                to = (w * 0.75).toInt() to cy
            }
        }
        val path = Path().apply {
            moveTo(from.first.toFloat(), from.second.toFloat())
            lineTo(to.first.toFloat(), to.second.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        return dispatch(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    private fun dispatch(gesture: GestureDescription): Boolean {
        val handler = Handler(Looper.getMainLooper())
        return runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {}
                    override fun onCancelled(gestureDescription: GestureDescription?) {}
                },
                handler,
            )
        }.getOrDefault(false)
    }

    private fun roleOf(className: String): String = when {
        className.contains("Button") -> "botón"
        className.contains("Edit") || className.contains("Input") -> "campo de texto"
        className.contains("Switch") || className.contains("CheckBox") -> "interruptor"
        className.contains("Tab") -> "pestaña"
        className.contains("Text") || className.contains("Label") -> "texto"
        className.contains("Image") || className.contains("Icon") -> "imagen"
        className.contains("Scroll") -> "lista desplazable"
        else -> "elemento"
    }

    companion object {
        private val _enabled = MutableStateFlow(false)
        val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

        @Volatile
        var instance: MurHandsService? = null
            private set

        fun isReady(): Boolean = instance != null

        fun isScreenshotSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    }
}
