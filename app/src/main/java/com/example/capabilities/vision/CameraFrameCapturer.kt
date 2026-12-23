package com.example.capabilities.vision

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.math.abs

data class CapturedCameraFrame(
    val jpegBytes: ByteArray,
    val lensLabel: String,
    val width: Int,
    val height: Int,
)

/**
 * Capturador headless de un único fotograma JPEG mediante Camera2 + ImageReader:
 * - No requiere vista previa en pantalla ni guarda archivos en disco.
 * - Comprime y reescala en memoria a <= 640px (~40–100 KB) antes de enviar al modelo.
 * - Libera cámara, sesión, ImageReader y HandlerThread garantizado en `finally`.
 */
class CameraFrameCapturer(private val context: Context) {

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun availableLenses(): Set<String> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptySet()
        return runCatching {
            manager.cameraIdList.mapNotNull { id ->
                when (manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                    CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                    else -> null
                }
            }.toSet()
        }.getOrDefault(emptySet())
    }

    suspend fun captureSingleFrame(
        preference: CameraLensPreference,
        timeoutMs: Long = 4_800L,
    ): Result<CapturedCameraFrame> = withContext(Dispatchers.IO) {
        if (!hasCameraPermission()) {
            return@withContext Result.failure(IllegalStateException("Falta permiso de cámara."))
        }
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return@withContext Result.failure(IllegalStateException("El dispositivo no expone servicio de cámara."))

        val orderedTargets = when (preference) {
            CameraLensPreference.FRONT -> listOf(
                CameraCharacteristics.LENS_FACING_FRONT to "FRONT",
                CameraCharacteristics.LENS_FACING_BACK to "BACK",
            )
            CameraLensPreference.BACK -> listOf(
                CameraCharacteristics.LENS_FACING_BACK to "BACK",
                CameraCharacteristics.LENS_FACING_FRONT to "FRONT",
            )
            CameraLensPreference.AUTO -> listOf(
                CameraCharacteristics.LENS_FACING_FRONT to "FRONT",
                CameraCharacteristics.LENS_FACING_BACK to "BACK",
            )
        }

        val resolved = orderedTargets.firstNotNullOfOrNull { (facing, label) ->
            findCameraIdForFacing(manager, facing)?.let { it to label }
        } ?: manager.cameraIdList.firstOrNull()?.let { it to "CAMERA" }
            ?: return@withContext Result.failure(IllegalStateException("No hay cámaras físicas disponibles."))

        captureById(manager, resolved.first, resolved.second, timeoutMs)
    }

    private fun findCameraIdForFacing(manager: CameraManager, facing: Int): String? = runCatching {
        manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == facing
        }
    }.getOrNull()

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun captureById(
        manager: CameraManager,
        cameraId: String,
        lensLabel: String,
        timeoutMs: Long,
    ): Result<CapturedCameraFrame> {
        val thread = HandlerThread("mur_vision_cam").apply { start() }
        val handler = Handler(thread.looper)
        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var imageReader: ImageReader? = null

        return try {
            val characteristics = manager.getCameraCharacteristics(cameraId)
            val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val targetSize = pickCompactJpegSize(streamMap?.getOutputSizes(ImageFormat.JPEG))

            val reader = ImageReader.newInstance(targetSize.width, targetSize.height, ImageFormat.JPEG, 2)
            imageReader = reader

            val jpegDeferred = CompletableDeferred<ByteArray>()
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val buf = img.planes.firstOrNull()?.buffer
                    if (buf != null && !jpegDeferred.isCompleted) {
                        val raw = ByteArray(buf.remaining())
                        buf.get(raw)
                        jpegDeferred.complete(raw)
                    }
                } finally {
                    img.close()
                }
            }, handler)

            val openedDevice = withTimeoutOrNull(timeoutMs) {
                val devDeferred = CompletableDeferred<CameraDevice>()
                manager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            if (!devDeferred.complete(camera)) {
                                camera.close()
                            }
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            camera.close()
                            devDeferred.completeExceptionally(IllegalStateException("Cámara desconectada."))
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            camera.close()
                            devDeferred.completeExceptionally(
                                IllegalStateException("No se pudo abrir la cámara (código $error; puede estar restringida en segundo plano o en uso)."),
                            )
                        }
                    },
                    handler,
                )
                devDeferred.await()
            } ?: return Result.failure(IllegalStateException("Tiempo agotado al abrir la cámara."))

            cameraDevice = openedDevice

            val session = withTimeoutOrNull(timeoutMs) {
                val sesDeferred = CompletableDeferred<CameraCaptureSession>()
                openedDevice.createCaptureSession(
                    listOf(reader.surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (!sesDeferred.complete(session)) {
                                session.close()
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                            sesDeferred.completeExceptionally(IllegalStateException("Falló la configuración de captura de cámara."))
                        }
                    },
                    handler,
                )
                sesDeferred.await()
            } ?: return Result.failure(IllegalStateException("Tiempo agotado al configurar la cámara."))

            captureSession = session

            val captureBuilder = openedDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.JPEG_QUALITY, 80.toByte())
            }
            session.capture(captureBuilder.build(), null, handler)

            val rawBytes = withTimeoutOrNull(timeoutMs) { jpegDeferred.await() }
                ?: return Result.failure(IllegalStateException("No llegó imagen de la cámara a tiempo."))

            val normalized = normalizeAndCompressJpeg(rawBytes, sensorOrientation, maxDimension = 640)
            Result.success(
                CapturedCameraFrame(
                    jpegBytes = normalized.first,
                    lensLabel = lensLabel,
                    width = normalized.second,
                    height = normalized.third,
                ),
            )
        } catch (e: SecurityException) {
            Result.failure(IllegalStateException("Sin permiso activo para usar la cámara.", e))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { imageReader?.close() }
            runCatching { thread.quitSafely() }
        }
    }

    private fun pickCompactJpegSize(sizes: Array<Size>?): Size {
        if (sizes.isNullOrEmpty()) return Size(640, 480)
        val candidates = sizes.filter { maxOf(it.width, it.height) in 480..1280 }
        val pool = candidates.ifEmpty { sizes.toList() }
        return pool.minByOrNull { abs(maxOf(it.width, it.height) - 640) } ?: Size(640, 480)
    }

    private fun normalizeAndCompressJpeg(
        rawBytes: ByteArray,
        sensorOrientation: Int,
        maxDimension: Int,
    ): Triple<ByteArray, Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcMax = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sampleSize = 1
        while (srcMax / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: return Triple(rawBytes, bounds.outWidth.coerceAtLeast(640), bounds.outHeight.coerceAtLeast(480))

        var oriented = decoded
        try {
            val longest = maxOf(decoded.width, decoded.height).coerceAtLeast(1)
            val scale = if (longest > maxDimension) maxDimension.toFloat() / longest.toFloat() else 1f
            val rotation = (sensorOrientation % 360).let { if (it < 0) it + 360 else it }
            if (rotation != 0 || scale < 0.99f) {
                val matrix = Matrix().apply {
                    if (rotation != 0) postRotate(rotation.toFloat())
                    if (scale < 0.99f) postScale(scale, scale)
                }
                oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            }
            val out = ByteArrayOutputStream()
            oriented.compress(Bitmap.CompressFormat.JPEG, 74, out)
            return Triple(out.toByteArray(), oriented.width, oriented.height)
        } finally {
            if (oriented !== decoded) {
                oriented.recycle()
            }
            decoded.recycle()
        }
    }

    /**
     * Captura puntual y ultraligera de la cámara frontal en `RGB_565` (<= [maxDimension]px)
     * para detección local de rostro (`android.media.FaceDetector`) sin vista previa,
     * sin disco y cerrando el hardware inmediatamente en `finally`.
     */
    suspend fun captureCompactFrontBitmap(
        maxDimension: Int = 240,
        timeoutMs: Long = 2_800L,
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        if (!hasCameraPermission()) {
            return@withContext Result.failure(IllegalStateException("Falta permiso de cámara."))
        }
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return@withContext Result.failure(IllegalStateException("Servicio de cámara no disponible."))
        val frontId = findCameraIdForFacing(manager, CameraCharacteristics.LENS_FACING_FRONT)
            ?: return@withContext Result.failure(IllegalStateException("No hay cámara frontal disponible."))

        captureCompactBitmapById(manager, frontId, maxDimension, timeoutMs)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun captureCompactBitmapById(
        manager: CameraManager,
        cameraId: String,
        maxDimension: Int,
        timeoutMs: Long,
    ): Result<Bitmap> {
        val thread = HandlerThread("mur_gaze_cam").apply { start() }
        val handler = Handler(thread.looper)
        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var imageReader: ImageReader? = null

        return try {
            val characteristics = manager.getCameraCharacteristics(cameraId)
            val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val targetSize = pickSmallestJpegSize(streamMap?.getOutputSizes(ImageFormat.JPEG), maxDimension)

            val reader = ImageReader.newInstance(targetSize.width, targetSize.height, ImageFormat.JPEG, 2)
            imageReader = reader

            val jpegDeferred = CompletableDeferred<ByteArray>()
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val buf = img.planes.firstOrNull()?.buffer
                    if (buf != null && !jpegDeferred.isCompleted) {
                        val raw = ByteArray(buf.remaining())
                        buf.get(raw)
                        jpegDeferred.complete(raw)
                    }
                } finally {
                    img.close()
                }
            }, handler)

            val openedDevice = withTimeoutOrNull(timeoutMs) {
                val devDeferred = CompletableDeferred<CameraDevice>()
                manager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            if (!devDeferred.complete(camera)) camera.close()
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            camera.close()
                            devDeferred.completeExceptionally(IllegalStateException("Cámara desconectada."))
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            camera.close()
                            devDeferred.completeExceptionally(IllegalStateException("Error de cámara ($error)."))
                        }
                    },
                    handler,
                )
                devDeferred.await()
            } ?: return Result.failure(IllegalStateException("Tiempo agotado al abrir la cámara frontal."))

            cameraDevice = openedDevice

            val session = withTimeoutOrNull(timeoutMs) {
                val sesDeferred = CompletableDeferred<CameraCaptureSession>()
                openedDevice.createCaptureSession(
                    listOf(reader.surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (!sesDeferred.complete(session)) session.close()
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                            sesDeferred.completeExceptionally(IllegalStateException("No se pudo configurar la sesión de cámara."))
                        }
                    },
                    handler,
                )
                sesDeferred.await()
            } ?: return Result.failure(IllegalStateException("Tiempo agotado al configurar la cámara."))

            captureSession = session

            val captureBuilder = openedDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.JPEG_QUALITY, 55.toByte())
            }
            session.capture(captureBuilder.build(), null, handler)

            val rawBytes = withTimeoutOrNull(timeoutMs) { jpegDeferred.await() }
                ?: return Result.failure(IllegalStateException("No llegó imagen frontal a tiempo."))

            val bitmap = decodeRgb565Upright(rawBytes, sensorOrientation, maxDimension)
                ?: return Result.failure(IllegalStateException("No se pudo decodificar el fotograma frontal."))

            Result.success(bitmap)
        } catch (e: SecurityException) {
            Result.failure(IllegalStateException("Sin permiso de cámara.", e))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { imageReader?.close() }
            runCatching { thread.quitSafely() }
        }
    }

    private fun pickSmallestJpegSize(sizes: Array<Size>?, minTarget: Int): Size {
        if (sizes.isNullOrEmpty()) return Size(320, 240)
        val eligible = sizes.filter { minOf(it.width, it.height) >= minTarget }
        val pool = eligible.ifEmpty { sizes.toList() }
        return pool.minByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(320, 240)
    }

    private fun decodeRgb565Upright(
        rawBytes: ByteArray,
        sensorOrientation: Int,
        maxDimension: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcMax = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sampleSize = 1
        while (srcMax / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        var rotated = decoded
        try {
            val longest = maxOf(decoded.width, decoded.height).coerceAtLeast(1)
            val scale = if (longest > maxDimension) maxDimension.toFloat() / longest.toFloat() else 1f
            val rotation = (sensorOrientation % 360).let { if (it < 0) it + 360 else it }
            if (rotation != 0 || scale < 0.99f || decoded.config != Bitmap.Config.RGB_565) {
                val matrix = Matrix().apply {
                    if (rotation != 0) postRotate(rotation.toFloat())
                    if (scale < 0.99f) postScale(scale, scale)
                }
                val tmp = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                rotated = if (tmp.config == Bitmap.Config.RGB_565) {
                    tmp
                } else {
                    val converted = tmp.copy(Bitmap.Config.RGB_565, false)
                    tmp.recycle()
                    converted ?: return null
                }
            }
            // android.media.FaceDetector requiere ancho par en algunos dispositivos.
            if (rotated.width % 2 != 0 && rotated.width > 2) {
                val evenBitmap = Bitmap.createBitmap(rotated, 0, 0, rotated.width - 1, rotated.height)
                if (rotated !== decoded) rotated.recycle()
                decoded.recycle()
                return evenBitmap
            }
            return if (rotated !== decoded) {
                decoded.recycle()
                rotated
            } else {
                decoded
            }
        } catch (_: Exception) {
            if (rotated !== decoded) rotated.recycle()
            decoded.recycle()
            return null
        }
    }
}
