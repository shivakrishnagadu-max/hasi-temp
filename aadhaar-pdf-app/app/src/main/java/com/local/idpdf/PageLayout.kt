package com.local.idpdf

/**
 * A4 portrait layout, top to bottom: front card, back card (same size), signature - or, when a
 * single full Aadhaar picture is used, that picture (as large as fits) followed by the signature.
 * All values in PDF points (1/72 inch), origin top-left. Pure Kotlin for unit tests.
 */
object PageLayout {
    const val MM = 72.0 / 25.4

    class Box(val x: Double, val y: Double, val w: Double, val h: Double)
    class Result(val front: Box?, val back: Box?, val sign: Box?, val full: Box? = null)

    private const val TOP = 20 * MM
    private const val BOTTOM = 15 * MM
    private const val GAP_CARDS = 6 * MM
    private const val GAP_SIGN = 9 * MM

    private fun signBox(signAspect: Double?, maxW: Double, y: Double, pageW: Double): Box? {
        if (signAspect == null || signAspect <= 0) return null
        val maxH = 42 * MM
        var w = maxW
        var h = w / signAspect
        if (h > maxH) { h = maxH; w = h * signAspect }
        return Box((pageW - w) / 2, y, w, h)
    }

    /**
     * @param cardWidthMm printed width of each card
     * @param frontAspect width/height of the cropped front card (both cards use it)
     * @param signAspect width/height of the signed stamp image, or null if none
     * @param fullAspect width/height of a single full-Aadhaar picture; when given, front/back are ignored
     */
    fun compute(
        cardWidthMm: Double,
        frontAspect: Double?,
        hasFront: Boolean,
        hasBack: Boolean,
        signAspect: Double?,
        fullAspect: Double? = null,
        pageW: Double = PdfWriter.A4_W,
        pageH: Double = PdfWriter.A4_H,
    ): Result {
        if (fullAspect != null && fullAspect > 0) {
            val signMaxW = 95 * MM
            val probe = signBox(signAspect, signMaxW, 0.0, pageW)
            val reserved = if (probe != null) GAP_SIGN + probe.h else 0.0
            val maxW = 180 * MM
            val maxH = pageH - TOP - BOTTOM - reserved
            var w = maxW
            var h = w / fullAspect
            if (h > maxH) { h = maxH; w = h * fullAspect }
            val full = Box((pageW - w) / 2, TOP, w, h)
            val sign = signBox(signAspect, signMaxW, TOP + h + GAP_SIGN, pageW)
            return Result(null, null, sign, full)
        }

        val aspect = (frontAspect ?: 1.585).coerceIn(1.45, 1.75)
        val cw = cardWidthMm * MM
        val ch = cw / aspect
        val x = (pageW - cw) / 2
        var y = TOP

        var front: Box? = null
        var back: Box? = null
        if (hasFront) { front = Box(x, y, cw, ch); y += ch + GAP_CARDS }
        if (hasBack) { back = Box(x, y, cw, ch); y += ch }
        if (hasFront || hasBack) y += GAP_SIGN

        val sign = signBox(signAspect, (cw * 0.95).coerceAtMost(95 * MM), y, pageW)
        return Result(front, back, sign)
    }
}
