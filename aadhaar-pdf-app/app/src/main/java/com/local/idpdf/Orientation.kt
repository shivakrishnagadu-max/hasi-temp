package com.local.idpdf

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

/**
 * Works out which way is up by reading the text (on-device ML Kit model, no network).
 * Each candidate rotation is scored by how much confident, upright English text it yields,
 * with a bonus for words that appear on ID cards / the declaration stamp.
 */
object Orientation {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val KEYWORDS = setOf(
        "government", "india", "unique", "identification", "authority", "address", "dob", "male", "female",
        "year", "birth", "vid", "accept", "terms", "conditions", "subscriber", "agreement", "form", "online",
        "found", "help", "uidai", "gov", "www", "aadhaar",
    )

    private fun score(b: Bitmap): Double {
        val text = try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)))
        } catch (_: Exception) { return 0.0 }
        var s = 0.0
        for (block in text.textBlocks) for (line in block.lines) {
            // ML Kit can read rotated text too; only count text that is upright in this rotation.
            if (abs(line.angle) > 30f) continue
            for (el in line.elements) {
                val chars = el.text.count { it.isLetterOrDigit() }
                val conf = el.confidence.toDouble().takeIf { it > 0 } ?: 0.5
                s += chars * conf
                val word = el.text.lowercase().filter { it.isLetter() }
                if (word in KEYWORDS) s += 15
            }
        }
        return s
    }

    /**
     * Returns the clockwise rotation (one of [candidates]) that makes [src] upright.
     * Falls back to the first candidate if no text is found.
     */
    fun bestRotation(src: Bitmap, candidates: List<Int>): Int {
        val small = ImageTools.scaleToMax(src, 1280)
        var best = candidates.first()
        var bestScore = -1.0
        for (deg in candidates) {
            val r = ImageTools.rotate(small, deg)
            val sc = score(r)
            if (r != small) r.recycle()
            if (sc > bestScore + 1e-6) { bestScore = sc; best = deg }
        }
        if (small != src) small.recycle()
        return if (bestScore <= 0.0) candidates.first() else best
    }
}
