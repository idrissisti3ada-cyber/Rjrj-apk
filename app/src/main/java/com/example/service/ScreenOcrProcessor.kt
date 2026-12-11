package com.example.service

import android.graphics.Bitmap
import com.example.domain.AppCaseMode
import com.example.domain.CodeExtractor
import com.example.domain.NormalizedRegion
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

object ScreenOcrProcessor {
    private const val MAX_OCR_WIDTH = 960

    private val warmupExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var recognizerInstance: TextRecognizer? = null

    private fun getRecognizer(): TextRecognizer {
        return recognizerInstance ?: synchronized(this) {
            recognizerInstance ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                recognizerInstance = it
            }
        }
    }

    fun warmup() {
        if (recognizerInstance != null) return
        warmupExecutor.execute {
            runCatching { getRecognizer() }
        }
    }

    fun cropToNormalizedRegion(
        source: Bitmap,
        region: NormalizedRegion?
    ): Bitmap {
        if (region == null || !region.isValid() || source.isRecycled) return source
        val w = source.width
        val h = source.height
        if (w <= 2 || h <= 2) return source

        val rect = region.toPixelRect(w, h)
        val x = rect.left.coerceIn(0, w - 1)
        val y = rect.top.coerceIn(0, h - 1)
        val cropW = (rect.width()).coerceIn(1, w - x)
        val cropH = (rect.height()).coerceIn(1, h - y)

        return try {
            Bitmap.createBitmap(source, x, y, cropW, cropH)
        } catch (_: Throwable) {
            source
        }
    }

    fun extractCodesFromBitmap(
        sourceBitmap: Bitmap,
        mode: AppCaseMode = AppCaseMode.GARENA_CODE,
        region: NormalizedRegion? = null,
        recycleSource: Boolean = true,
        onResult: (List<String>) -> Unit
    ) {
        processBitmapLines(
            sourceBitmap = sourceBitmap,
            region = region,
            recycleSource = recycleSource
        ) { blocks, fullText ->
            val found = LinkedHashSet<String>()
            for (blockText in blocks) {
                if (blockText.isNotBlank()) {
                    found.addAll(CodeExtractor.extractCodes(blockText, mode))
                }
            }
            if (found.isEmpty() && fullText.isNotBlank()) {
                found.addAll(CodeExtractor.extractCodes(fullText, mode))
            }
            onResult(found.toList())
        }
    }

    fun extractTeamCodesFromBitmap(
        sourceBitmap: Bitmap,
        region: NormalizedRegion? = null,
        recycleSource: Boolean = true,
        onResult: (List<String>) -> Unit
    ) {
        processBitmapLines(
            sourceBitmap = sourceBitmap,
            region = region,
            recycleSource = recycleSource
        ) { blocks, fullText ->
            val found = LinkedHashSet<String>()
            for (blockText in blocks) {
                if (blockText.isNotBlank()) {
                    found.addAll(CodeExtractor.extractTeamCodes(blockText))
                }
            }
            if (found.isEmpty() && fullText.isNotBlank()) {
                found.addAll(CodeExtractor.extractTeamCodes(fullText))
            }
            onResult(found.toList())
        }
    }

    private fun processBitmapLines(
        sourceBitmap: Bitmap,
        region: NormalizedRegion?,
        recycleSource: Boolean,
        onParsed: (List<String>, String) -> Unit
    ) {
        if (sourceBitmap.isRecycled) {
            onParsed(emptyList(), "")
            return
        }

        val workingBitmap = try {
            val cropped = cropToNormalizedRegion(sourceBitmap, region)
            if (recycleSource && cropped !== sourceBitmap && !sourceBitmap.isRecycled) {
                sourceBitmap.recycle()
            }
            if (cropped.width > MAX_OCR_WIDTH) {
                val ratio = MAX_OCR_WIDTH.toFloat() / cropped.width.toFloat()
                val targetH = (cropped.height * ratio).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(cropped, MAX_OCR_WIDTH, targetH, false)
                if (scaled !== cropped && !cropped.isRecycled) {
                    cropped.recycle()
                }
                scaled
            } else {
                cropped
            }
        } catch (_: Throwable) {
            if (recycleSource && !sourceBitmap.isRecycled) sourceBitmap.recycle()
            onParsed(emptyList(), "")
            return
        }

        val image = try {
            InputImage.fromBitmap(workingBitmap, 0)
        } catch (_: Throwable) {
            if ((recycleSource || workingBitmap !== sourceBitmap) && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
            onParsed(emptyList(), "")
            return
        }

        try {
            getRecognizer().process(image)
                .addOnSuccessListener { visionText ->
                    val blocks = visionText.textBlocks.mapNotNull { block ->
                        block.text.takeIf { it.isNotBlank() }
                    }
                    val full = visionText.text.orEmpty()
                    if ((recycleSource || workingBitmap !== sourceBitmap) && !workingBitmap.isRecycled) {
                        workingBitmap.recycle()
                    }
                    onParsed(blocks, full)
                }
                .addOnFailureListener {
                    if ((recycleSource || workingBitmap !== sourceBitmap) && !workingBitmap.isRecycled) {
                        workingBitmap.recycle()
                    }
                    onParsed(emptyList(), "")
                }
        } catch (_: Throwable) {
            if ((recycleSource || workingBitmap !== sourceBitmap) && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
            onParsed(emptyList(), "")
        }
    }
}
