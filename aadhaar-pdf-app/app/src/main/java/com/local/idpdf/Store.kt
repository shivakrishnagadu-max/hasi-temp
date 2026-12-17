package com.local.idpdf

import android.content.Context
import android.graphics.PointF
import java.io.File

/** The three images the PDF is made of. */
enum class Slot(val title: String, val isCard: Boolean) {
    FRONT("Aadhaar card – front", true),
    BACK("Aadhaar card – back", true),
    SIGN("Stamp & signature", false),
}

/** Working files live in the app's private cache (never shared, wiped on uninstall). */
object Store {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "work").apply { mkdirs() }

    /** Upright source photo (before cropping). */
    fun source(ctx: Context, s: Slot) = File(dir(ctx), "src_${s.name}.jpg")
    /** Final cropped / cleaned image used in the PDF. */
    fun result(ctx: Context, s: Slot) = File(dir(ctx), "res_${s.name}.png")
    private fun quadFile(ctx: Context, s: Slot) = File(dir(ctx), "quad_${s.name}.txt")

    fun saveQuad(ctx: Context, s: Slot, q: Array<PointF>) {
        quadFile(ctx, s).writeText(q.joinToString(";") { "${it.x},${it.y}" })
    }

    fun loadQuad(ctx: Context, s: Slot): Array<PointF>? = try {
        val parts = quadFile(ctx, s).readText().split(";")
        if (parts.size != 4) null else Array(4) {
            val (x, y) = parts[it].split(",")
            PointF(x.toFloat(), y.toFloat())
        }
    } catch (_: Exception) { null }

    fun clear(ctx: Context, s: Slot) {
        source(ctx, s).delete(); result(ctx, s).delete(); quadFile(ctx, s).delete()
    }

    fun outDir(ctx: Context) = File(ctx.cacheDir, "out").apply { mkdirs() }
}
