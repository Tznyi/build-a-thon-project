package com.nyi.buildathonuninaviapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector

/**
 * The teammate's computer-vision model (MediaPipe EfficientDet-Lite0, from the
 * buildathon-project "compvisphone" app), adapted to feed the navigation screen.
 * Same model file, same allow-list and threshold; results go to VisionBridge.publish().
 */
object FriendVision {
    private var detector: ObjectDetector? = null

    fun install(context: Context) {
        if (detector != null) return
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0_int8.tflite").build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setScoreThreshold(0.5f)
            .setMaxResults(5)
            .setCategoryAllowlist(
                listOf(
                    "person", "chair", "dining table", "couch", "potted plant", "backpack", "suitcase", "bench",
                    "bicycle", "car", "motorcycle", "bus", "truck", "traffic light", "stop sign", "fire hydrant", "dog",
                )
            )
            .setResultListener { result, input ->
                val frame = input.width.toFloat() * input.height.toFloat()
                VisionBridge.publish(result.detections().mapNotNull { d ->
                    val c = d.categories().firstOrNull() ?: return@mapNotNull null
                    val b = d.boundingBox()
                    Detection(
                        label = c.categoryName(),
                        confidence = c.score(),
                        centerX = b.centerX() / input.width.toFloat(),
                        coverage = (b.width() * b.height()) / frame,
                        bottom = b.bottom / input.height.toFloat(),
                    )
                })
            }
            .setErrorListener { e -> Log.e("FriendVision", "MediaPipe error: ${e.message}") }
            .build()
        detector = try {
            ObjectDetector.createFromOptions(context.applicationContext, options)
        } catch (e: Exception) {
            Log.e("FriendVision", "Could not load model (is efficientdet_lite0_int8.tflite in assets?)", e)
            null
        }

        VisionBridge.analyzer = ImageAnalysis.Analyzer { imageProxy ->
            try {
                val bitmap = imageProxy.toBitmap()
                val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()
                val upright = if (rotation != 0f) {
                    Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation) }, true)
                } else bitmap
                detector?.detectAsync(BitmapImageBuilder(upright).build(), SystemClock.uptimeMillis())
            } catch (e: Exception) {
                Log.e("FriendVision", "frame failed", e)
            } finally {
                imageProxy.close()
            }
        }
    }

    fun close() {
        VisionBridge.analyzer = null
        detector?.close()
        detector = null
    }
}
