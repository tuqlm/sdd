package com.example.fastscreentranslator

import android.graphics.Bitmap
import android.util.LruCache

class TranslationCache(maxEntries: Int = 2500) {

    // Tầng 1: Cache câu tiếng Trung -> tiếng Việt trong RAM (< 1ms)
    private val textCache = LruCache<String, String>(maxEntries)

    // Tầng 2: Chữ ký khung hình để nhận diện màn hình đứng yên (0.05ms)
    private var lastFrameSignature: Long = 0L

    fun get(chineseText: String): String? {
        return textCache.get(normalize(chineseText))
    }

    fun put(chineseText: String, vietnameseText: String) {
        textCache.put(normalize(chineseText), vietnameseText)
    }

    private fun normalize(text: String): String {
        return text.replace("\\s+".toRegex(), "").trim()
    }

    fun hasFrameChanged(bitmap: Bitmap): Boolean {
        var signature = 1125899906842597L
        val stepX = (bitmap.width / 8).coerceAtLeast(1)
        val stepY = (bitmap.height / 8).coerceAtLeast(1)

        var x = stepX / 2
        while (x < bitmap.width) {
            var y = stepY / 2
            while (y < bitmap.height) {
                signature = 31L * signature + bitmap.getPixel(x, y)
                y += stepY
            }
            x += stepX
        }

        if (signature == lastFrameSignature) {
            return false
        }
        lastFrameSignature = signature
        return true
    }

    fun resetFrameState() {
        lastFrameSignature = 0L
    }
}
