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

    /** Score of upright text in [b], plus the upright text itself. */
    private fun read(b: Bitmap): Pair<Double, String> {
        val text = try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)))
        } catch (_: Exception) { return 0.0 to "" }
        var s = 0.0
        val sb = StringBuilder()
        for (block in text.textBlocks) for (line in block.lines) {
            // ML Kit can read rotated text too; only count text that is upright in this rotation.
            if (abs(line.angle) > 30f) continue
            sb.append(line.text).append('\n')
            for (el in line.elements) {
                val chars = el.text.count { it.isLetterOrDigit() }
                val conf = el.confidence.toDouble().takeIf { it > 0 } ?: 0.5
                s += chars * conf
                val word = el.text.lowercase().filter { it.isLetter() }
                if (word in KEYWORDS) s += 15
            }
        }
        return s to sb.toString()
    }

    private fun score(b: Bitmap) = read(b).first

    /** Best clockwise rotation of a whole photo (0/90/180/270) and the upright text read at it. */
    fun analyze(src: Bitmap): Pair<Int, String> {
        val small = ImageTools.scaleToMax(src, 1280)
        var best = 0; var bestScore = -1.0; var bestText = ""
        for (deg in listOf(0, 90, 270, 180)) {
            val r = ImageTools.rotate(small, deg)
            val (sc, t) = read(r)
            if (r != small) r.recycle()
            if (sc > bestScore + 1e-6) { bestScore = sc; best = deg; bestText = t }
        }
        if (small != src) small.recycle()
        return if (bestScore <= 0.0) 0 to "" else best to bestText
    }

    private val FRONT_WORDS = listOf("dob", "d0b", "date of birth", "year of birth", "yob", "male", "female", "government of india")
    private val BACK_WORDS = listOf("address", "unique identification", "authority of india", "uidai", "help@", "s/o", "d/o", "w/o", "c/o", "1947")
    private val STAMP_WORDS = listOf("accept", "terms", "conditions", "subscriber", "agreement", "form dt", "i/we")

    // Words that only one side of the card carries - both together mean both sides are in one picture.
    private val STRONG_FRONT = Regex("\\b(dob|d0b|date of birth|year of birth|yob|male|female)\\b")
    private val STRONG_BACK = Regex("(address|unique identification|uidai|help@|\\b1947\\b)")

    /** True when one picture shows both sides of the Aadhaar (e-Aadhaar letter, both sides in one photo). */
    fun isBothSides(text: String): Boolean {
        val t = text.lowercase()
        return STRONG_FRONT.containsMatchIn(t) && STRONG_BACK.containsMatchIn(t)
    }

    /**
     * Which picture is this, judging by its text? null when it is not clear.
     * A picture with both sides counts as the front (it is used on its own).
     */
    fun classify(text: String): Slot? {
        val t = text.lowercase()
        if (isBothSides(t)) return Slot.FRONT
        val f = FRONT_WORDS.count { t.contains(it) }
        val b = BACK_WORDS.count { t.contains(it) }
        val s = STAMP_WORDS.count { t.contains(it) }
        val best = maxOf(f, maxOf(b, s))
        if (best == 0) return null
        val winners = listOf(Slot.FRONT to f, Slot.BACK to b, Slot.SIGN to s).filter { it.second == best }
        return winners.singleOrNull()?.first
    }

    private val DOB = Regex("(dob|d0b|date of birth|year of birth|yob|birth)", RegexOption.IGNORE_CASE)
    private val NAME = Regex("^[A-Za-z][A-Za-z .]{2,40}$")
    private val NOT_NAME = Regex("(government|india|unique|authority|identification|male|female|aadhaar)", RegexOption.IGNORE_CASE)

    /**
     * Reads the holder's name (English line just above the DOB / Year of Birth line) from the
     * upright, cropped front of the card. Used only for the file name and the signing prompt.
     */
    fun cardName(front: Bitmap): String? {
        val small = ImageTools.scaleToMax(front, 1600)
        val text = try { Tasks.await(recognizer.process(InputImage.fromBitmap(small, 0))) } catch (_: Exception) { return null }
        val lines = text.textBlocks.flatMap { it.lines }
            .filter { abs(it.angle) < 30f && it.boundingBox != null }
            .sortedBy { it.boundingBox!!.top }
        val dobIdx = lines.indexOfFirst { DOB.containsMatchIn(it.text) }
        if (dobIdx <= 0) return null
        for (i in dobIdx - 1 downTo maxOf(0, dobIdx - 3)) {
            val t = lines[i].text.trim()
            if (NAME.matches(t) && !NOT_NAME.containsMatchIn(t) && t.count { it.isLetter() } >= 3) {
                return t.split(Regex("\\s+")).joinToString(" ") { w ->
                    w.lowercase().replaceFirstChar { it.uppercase() }
                }
            }
        }
        return null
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
