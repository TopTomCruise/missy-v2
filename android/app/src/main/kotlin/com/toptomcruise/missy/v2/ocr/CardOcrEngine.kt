package com.toptomcruise.missy.v2.ocr

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.toptomcruise.missy.v2.ocr.paddle.EngineConfig
import com.toptomcruise.missy.v2.ocr.paddle.PaddleOCR
import com.toptomcruise.missy.v2.ocr.paddle.PaddleOCRConfig
import com.toptomcruise.missy.v2.ocr.paddle.model.OCRError
import com.toptomcruise.missy.v2.ocr.paddle.util.OpenCVUtils
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Device-local card OCR. The first [recognize] loads PP-OCRv6_small; later calls reuse the
 * sessions. Calls are serialized because one ONNX session is not safe for concurrent inference.
 *
 * All work runs on Dispatchers.IO. Cancellation while waiting for or after inference is
 * recoverable; the engine stays initialized. Call [release] when the OCR screen leaves if the
 * process should not retain the model sessions.
 */
object CardOcrEngine {
    private const val DET_ASSET = "ocr/small/det/inference.onnx"
    private const val REC_ASSET = "ocr/small/rec/inference.onnx"
    private const val REC_CONFIG_ASSET = "ocr/small/rec/inference.yml"

    private val mutex = Mutex()
    private var engine: PaddleOCR? = null
    private var loadMs: Long = 0

    suspend fun recognize(context: Context, uri: Uri): CardOcrResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val started = System.nanoTime()
        val bitmap: Bitmap = CardImageLoader.decode(appContext, uri)
        try {
            val (ocrResult, engineLoadMs) = mutex.withLock {
                val ocr = ensureEngine(appContext)
                ocr.recognize(bitmap) to loadMs
            }
            val lines = ocrResult.results.map { CardOcrLine(it.text, it.confidence) }
            CardOcrResult(
                lines = lines,
                fields = CardFieldParser.parse(lines),
                elapsedMs = (System.nanoTime() - started) / 1_000_000,
                engineLoadMs = engineLoadMs,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (e: CardOcrException) {
            throw e
        } catch (e: OCRError) {
            throw cardError(e)
        } catch (e: Exception) {
            throw CardOcrException(CardOcrErrorCode.INFERENCE_FAILED, "Card OCR failed", e)
        } finally {
            bitmap.recycle()
        }
    }

    /** Releases native sessions; a later [recognize] loads them again. Safe to call repeatedly. */
    suspend fun release() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = engine
            try {
                // Closing native sessions must finish even if the caller's Job is cancelled.
                withContext(NonCancellable) {
                    current?.release()
                }
            } finally {
                // If close already ran, never leave a released object in the singleton slot.
                if (engine === current) {
                    engine = null
                    loadMs = 0
                }
            }
        }
    }

    private suspend fun ensureEngine(context: Context): PaddleOCR {
        engine?.let { return it }
        if (!OpenCVUtils.init(context)) {
            throw CardOcrException(CardOcrErrorCode.MODEL_UNAVAILABLE, "OpenCV native library is unavailable")
        }
        // Ownership handoff: if the caller is cancelled after the sessions are created, finish
        // publishing them to the singleton so a retry can close the same sessions.
        return withContext(NonCancellable) {
            val created = PaddleOCR.create(
                context = context,
                config = PaddleOCRConfig(
                    detMaxSideLimit = CardImageLoader.MAX_DIMENSION,
                    recBatchSize = 1,
                ),
                engineConfig = EngineConfig(
                    numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
                ),
                detModelAssetPath = DET_ASSET,
                recModelAssetPath = REC_ASSET,
                recConfigAssetPath = REC_CONFIG_ASSET,
            )
            loadMs = created.coldLoadTimeMs
            engine = created
            created
        }
    }

    private fun cardError(error: OCRError): CardOcrException = when (error) {
        is OCRError.InvalidImage -> CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Card image is invalid", error)
        is OCRError.ModelNotFound,
        is OCRError.ModelLoadFailed,
        is OCRError.ConfigParseFailed -> CardOcrException(CardOcrErrorCode.MODEL_UNAVAILABLE, "Card OCR model is unavailable", error)
        is OCRError.InferenceFailed,
        is OCRError.DecodeError -> CardOcrException(CardOcrErrorCode.INFERENCE_FAILED, "Card OCR inference failed", error)
    }
}
