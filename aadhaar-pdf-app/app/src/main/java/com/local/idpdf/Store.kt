package com.local.idpdf

import android.content.Context
import android.graphics.PointF
import java.io.File

/** The images the PDF is made of: front + back of the card and the signed stamp. */
enum class Slot(val title: String, val kind: Kind) {
    FRONT("Aadhaar card – front", Kind.CARD),
    BACK("Aadhaar card – back", Kind.CARD),
    SIGN("Stamp & signature", Kind.SIGN);

    enum class Kind { CARD, SIGN }

    val isCard get() = kind == Kind.CARD
}

/**
 * Working files live in the app's private cache (never shared, wiped on uninstall).
 * The blank stamp template is kept in private files so it survives cache clean-ups.
 */
object Store {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "work").apply { mkdirs() }
    private fun keep(ctx: Context) = File(ctx.filesDir, "stamp").apply { mkdirs() }

    /** Upright source photo (before cropping). */
    fun source(ctx: Context, s: Slot) = File(dir(ctx), "src_${s.name}.jpg")
    /** Final cropped / cleaned image used in the PDF. */
    fun result(ctx: Context, s: Slot) = File(dir(ctx), "res_${s.name}.png")
    fun quadFile(ctx: Context, s: Slot) = File(dir(ctx), "quad_${s.name}.txt")

    /** Blank stamp template (one-time setup). */
    fun templateSource(ctx: Context) = File(keep(ctx), "template_src.jpg")
    fun templateQuad(ctx: Context) = File(keep(ctx), "template_quad.txt")
    fun template(ctx: Context) = File(keep(ctx), "template.png")

    /** Name read from the front of the card (used for the file name and the signing screen). */
    fun nameFile(ctx: Context) = File(dir(ctx), "card_name.txt")
    /** Marker: the front picture shows both sides (e-Aadhaar etc.), so no separate back is needed. */
    fun bothSidesFlag(ctx: Context) = File(dir(ctx), "front_both_sides")

    fun cardName(ctx: Context): String? =
        nameFile(ctx).takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }

    fun saveQuad(f: File, q: Array<PointF>) {
        f.writeText(q.joinToString(";") { "${it.x},${it.y}" })
    }

    fun loadQuad(f: File): Array<PointF>? = try {
        val parts = f.readText().split(";")
        if (parts.size != 4) null else Array(4) {
            val (x, y) = parts[it].split(",")
            PointF(x.toFloat(), y.toFloat())
        }
    } catch (_: Exception) { null }

    fun saveQuad(ctx: Context, s: Slot, q: Array<PointF>) = saveQuad(quadFile(ctx, s), q)
    fun loadQuad(ctx: Context, s: Slot) = loadQuad(quadFile(ctx, s))

    fun clear(ctx: Context, s: Slot) {
        source(ctx, s).delete(); result(ctx, s).delete(); quadFile(ctx, s).delete()
        if (s == Slot.FRONT) { nameFile(ctx).delete(); bothSidesFlag(ctx).delete() }
    }

    fun outDir(ctx: Context) = File(ctx.cacheDir, "out").apply { mkdirs() }
}
