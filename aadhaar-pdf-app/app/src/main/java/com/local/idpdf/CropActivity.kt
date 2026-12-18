package com.local.idpdf

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.PointF
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.local.idpdf.databinding.ActivityCropBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Adjust the crop of one image, then produce the final cropped/cleaned picture. */
class CropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SLOT = "slot"
        /** Crop the one-time stamp template instead of a slot. */
        const val EXTRA_TEMPLATE = "template"
        /** With EXTRA_TEMPLATE: erase old coloured pen marks from the stamp photo. */
        const val EXTRA_REMOVE_INK = "removeInk"
    }

    private enum class Kind { CARD, DOC, SIGN, TEMPLATE }

    private lateinit var b: ActivityCropBinding
    private lateinit var kind: Kind
    private lateinit var srcFile: File
    private lateinit var quadFile: File
    private lateinit var resultFile: File
    private var removeInk = false
    private var src: Bitmap? = null
    private var busy = false
    private var rotated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCropBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (intent.getBooleanExtra(EXTRA_TEMPLATE, false)) {
            kind = Kind.TEMPLATE
            removeInk = intent.getBooleanExtra(EXTRA_REMOVE_INK, false)
            srcFile = Store.templateSource(this)
            quadFile = Store.templateQuad(this)
            resultFile = Store.template(this)
            title = "Stamp template"
            b.hint.text = "Drag the frame around the printed stamp text only. The paper will be turned pure white" +
                if (removeInk) " and old pen marks removed." else "."
        } else {
            val slot = Slot.valueOf(intent.getStringExtra(EXTRA_SLOT) ?: Slot.FRONT.name)
            kind = when (slot.kind) {
                Slot.Kind.CARD -> Kind.CARD
                Slot.Kind.DOC -> Kind.DOC
                Slot.Kind.SIGN -> Kind.SIGN
            }
            srcFile = Store.source(this, slot)
            quadFile = Store.quadFile(this, slot)
            resultFile = Store.result(this, slot)
            title = if (kind == Kind.DOC) "Full Aadhaar" else slot.title
            b.hint.text = when (kind) {
                Kind.CARD -> "Drag the corners onto the edges of the card. Use the magnifier for a tight crop."
                Kind.DOC -> "Drag the corners onto the edges of the Aadhaar (both sides). Use the magnifier for a tight crop."
                else -> "Drag the frame around the stamp text and signature. The paper will be turned pure white."
            }
        }

        val bmp = try { ImageTools.loadFile(srcFile) } catch (e: Exception) {
            Toast.makeText(this, "Image not found – please pick it again", Toast.LENGTH_LONG).show()
            finish(); return
        }
        src = bmp
        val q = Store.loadQuad(quadFile) ?: ImageTools.insetRect(bmp.width, bmp.height, 0.03f)
        b.cropView.setImage(bmp, q)

        b.btnRotL.setOnClickListener { rotate(270) }
        b.btnRotR.setOnClickListener { rotate(90) }
        b.btnFull.setOnClickListener {
            val s = src ?: return@setOnClickListener
            b.cropView.setQuad(ImageTools.insetRect(s.width, s.height, 0f))
        }
        b.btnAuto.setOnClickListener { autoDetect() }
        b.btnDone.setOnClickListener { finishCrop() }
    }

    private fun setBusy(v: Boolean) {
        busy = v
        b.progress.visibility = if (v) View.VISIBLE else View.GONE
        listOf(b.btnRotL, b.btnRotR, b.btnAuto, b.btnFull, b.btnDone).forEach { it.isEnabled = !v }
    }

    private fun rotate(deg: Int) {
        val s = src ?: return
        if (busy) return
        val q = ImageTools.rotatePoints(b.cropView.quad, s.width, s.height, deg)
        val r = ImageTools.rotate(s, deg)
        src = r
        rotated = true
        b.cropView.setImage(r, ImageTools.order(q))
        if (r != s) s.recycle()
    }

    private fun autoDetect() {
        val s = src ?: return
        setBusy(true)
        lifecycleScope.launch {
            val q = withContext(Dispatchers.Default) {
                when (kind) {
                    Kind.CARD -> CardDetector.detect(s)
                    Kind.DOC -> CardDetector.detect(s, card = false)
                    else -> SignatureCleaner.suggestCrop(s)
                }
            }
            b.cropView.setQuad(q)
            setBusy(false)
        }
    }

    private fun finishCrop() {
        val s = src ?: return
        val quad = b.cropView.quad.map { PointF(it.x, it.y) }.toTypedArray()
        setBusy(true)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val warped = CardDetector.warp(s, quad)
                    val out = when (kind) {
                        Kind.CARD, Kind.DOC -> warped
                        Kind.SIGN -> SignatureCleaner.clean(warped)
                        Kind.TEMPLATE -> SignatureCleaner.makeTemplate(warped, removeInk)
                    }
                    ImageTools.savePng(out, resultFile)
                    if (out != warped) warped.recycle()
                    out.recycle()
                    // Keep the re-rotated source and the frame so the crop can be edited again.
                    if (rotated) ImageTools.saveJpeg(s, srcFile)
                    Store.saveQuad(quadFile, quad)
                }
                setResult(Activity.RESULT_OK)
                finish()
            } catch (e: Throwable) {
                setBusy(false)
                Toast.makeText(this@CropActivity, "Could not crop: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
