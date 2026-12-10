package com.charoverlay.demo

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/** 一段 OCR 文字在拼接全文里的区间，以及它在屏幕上的位置 */
data class OcrSpan(val start: Int, val end: Int, val rect: Rect)

class OcrResult(val text: String, val spans: List<OcrSpan>) {

    /**
     * 命中区间 [start,end) 的矩形。
     * 中文 OCR 经常把整行切成一个 element，直接取 element 的框会把一个人名撑成一整行，
     * 所以按字符比例在 element 内部切出真正的那几个字。
     */
    fun rectFor(start: Int, end: Int): Rect? {
        var out: Rect? = null
        for (s in spans) {
            val a = maxOf(start, s.start)
            val b = minOf(end, s.end)
            if (a >= b) continue
            val len = (s.end - s.start).coerceAtLeast(1)
            val l = s.rect.left + s.rect.width() * (a - s.start) / len
            val r = s.rect.left + s.rect.width() * (b - s.start) / len
            val piece = Rect(l, s.rect.top, r, s.rect.bottom)
            out = if (out == null) piece else Rect(out).apply { union(piece) }
        }
        return out
    }
}

object Ocr {

    private val client by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    fun run(bitmap: Bitmap, onDone: (OcrResult?) -> Unit) {
        val image = InputImage.fromBitmap(bitmap, 0)
        client.process(image)
            .addOnSuccessListener { onDone(build(it)) }
            .addOnFailureListener { onDone(null) }
    }

    private fun build(v: Text): OcrResult {
        val sb = StringBuilder()
        val spans = ArrayList<OcrSpan>()
        for (block in v.textBlocks) {
            for (line in block.lines) {
                for (el in line.elements) {
                    val t = el.text
                    if (t.isBlank()) continue
                    val s = sb.length
                    sb.append(t)
                    val box = el.boundingBox
                    if (box != null) spans.add(OcrSpan(s, sb.length, box))
                }
                // 行间插入换行，避免跨行拼出人名造成误匹配
                sb.append('\n')
            }
        }
        return OcrResult(sb.toString(), spans)
    }
}
