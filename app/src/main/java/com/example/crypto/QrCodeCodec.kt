package com.example.crypto

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.nio.ByteBuffer

object QrCodeCodec {

    /**
     * Generates a high-contrast, crisp QR code with large scannable modules (EC level L
     * gives the lowest QR version / biggest dots for instant scanning on any phone camera).
     */
    fun generateQrBitmap(
        content: String,
        sizePx: Int = 800,
        foregroundColor: Int = Color.BLACK,
        backgroundColor: Int = Color.WHITE
    ): Bitmap? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 2,
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L
            )
            val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (bitMatrix[x, y]) foregroundColor else backgroundColor
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        }.getOrNull()
    }

    /**
     * Properly extracts tightly packed Y luminance from CameraX YUV_420_888 respecting rowStride
     * and pixelStride (fixes diagonal shear on Snapdragon/MediaTek/Exynos phones!), then attempts
     * centered crop, full frame, and 90-degree rotated decode passes.
     */
    fun decodeQrFromYuvPlane(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): String? {
        return runCatching {
            val packed = extractTightYPlane(buffer, width, height, rowStride, pixelStride)
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8"
            )
            val reader = MultiFormatReader().apply { setHints(hints) }

            // Pass 1: Center square crop (fastest & highest focus accuracy)
            val cropSize = (minOf(width, height) * 0.8f).toInt().coerceAtLeast(120)
            val left = ((width - cropSize) / 2).coerceAtLeast(0)
            val top = ((height - cropSize) / 2).coerceAtLeast(0)
            val centerSource = PlanarYUVLuminanceSource(
                packed, width, height, left, top, cropSize, cropSize, false
            )
            tryDecode(reader, centerSource)?.let { return@runCatching it }

            // Pass 2: Full frame unrotated
            val fullSource = PlanarYUVLuminanceSource(
                packed, width, height, 0, 0, width, height, false
            )
            tryDecode(reader, fullSource)?.let { return@runCatching it }

            // Pass 3: 90-degree rotated center crop (handles portrait CameraX sensor orientation)
            val rotated = rotate90(packed, width, height)
            val rotSource = PlanarYUVLuminanceSource(
                rotated, height, width, 0, 0, height, width, false
            )
            tryDecode(reader, rotSource)
        }.getOrNull()
    }

    private fun tryDecode(reader: MultiFormatReader, source: LuminanceSource): String? {
        runCatching {
            reader.reset()
            return reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        }
        runCatching {
            reader.reset()
            return reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
        }
        return null
    }

    private fun extractTightYPlane(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): ByteArray {
        val dup = buffer.duplicate()
        dup.rewind()
        val out = ByteArray(width * height)
        if (rowStride == width && pixelStride == 1 && dup.remaining() >= out.size) {
            dup.get(out)
            return out
        }
        val rowBuf = ByteArray(rowStride)
        for (row in 0 until height) {
            val remaining = dup.remaining()
            if (remaining <= 0) break
            val toRead = minOf(rowStride, remaining)
            dup.get(rowBuf, 0, toRead)
            val dstOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowBuf, 0, out, dstOffset, minOf(width, toRead))
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx < toRead) out[dstOffset + col] = rowBuf[srcIdx]
                }
            }
        }
        return out
    }

    private fun rotate90(src: ByteArray, width: Int, height: Int): ByteArray {
        val dst = ByteArray(src.size)
        for (y in 0 until height) {
            val srcRow = y * width
            for (x in 0 until width) {
                dst[x * height + (height - 1 - y)] = src[srcRow + x]
            }
        }
        return dst
    }
}
