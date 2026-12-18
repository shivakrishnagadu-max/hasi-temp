package com.local.idpdf

/**
 * A4 portrait layout, top to bottom: front card, back card (same size), signed stamp.
 * All values in PDF points (1/72 inch), origin top-left. Pure Kotlin for unit tests.
 */
object PageLayout {
    const val MM = 72.0 / 25.4

    class Box(val x: Double, val y: Double, val w: Double, val h: Double)
    class Result(val front: Box?, val back: Box?, val sign: Box?)

    /** Largest size of the signed stamp on the page. */
    const val SIGN_MAX_W_MM = 70.0
    const val SIGN_MAX_H_MM = 30.0

    /**
     * @param cardWidthMm printed width of each card
     * @param frontAspect width/height of the cropped front card (both cards use it)
     * @param signAspect width/height of the signed stamp image, or null if none
     */
    fun compute(
        cardWidthMm: Double,
        frontAspect: Double?,
        hasFront: Boolean,
        hasBack: Boolean,
        signAspect: Double?,
        pageW: Double = PdfWriter.A4_W,
    ): Result {
        val aspect = (frontAspect ?: 1.585).coerceIn(1.45, 1.75)
        val cw = cardWidthMm * MM
        val ch = cw / aspect
        val x = (pageW - cw) / 2
        var y = 20 * MM
        val gapCards = 6 * MM
        val gapSign = 9 * MM

        var front: Box? = null
        var back: Box? = null
        if (hasFront) { front = Box(x, y, cw, ch); y += ch + gapCards }
        if (hasBack) { back = Box(x, y, cw, ch); y += ch }
        if (hasFront || hasBack) y += gapSign

        var sign: Box? = null
        if (signAspect != null && signAspect > 0) {
            val maxW = (SIGN_MAX_W_MM * MM).coerceAtMost(cw)
            val maxH = SIGN_MAX_H_MM * MM
            var w = maxW
            var h = w / signAspect
            if (h > maxH) { h = maxH; w = h * signAspect }
            sign = Box((pageW - w) / 2, y, w, h)
        }
        return Result(front, back, sign)
    }
}
