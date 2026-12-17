package com.local.idpdf

import android.app.Activity
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.local.idpdf.databinding.ActivityCropBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adjust the crop of one image, then produce the final cropped/cleaned picture. */
class CropActivity : AppCompatActivity() {

    companion object { const val EXTRA_SLOT = "slot" }

    private lateinit var b: ActivityCropBinding
    private lateinit var slot: Slot
    private var src: Bitmap? = null
    private var busy = false
    private var rotated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCropBinding.inflate(layoutInflater)
        setContentView(b.root)
        slot = Slot.valueOf(intent.getStringExtra(EXTRA_SLOT) ?: Slot.FRONT.name)
        title = slot.title
        b.hint.text = if (slot.isCard)
            "Drag the corners onto the edges of the card. Use the magnifier for a tight crop."
        else
            "Drag the frame around the stamp text and signature. The paper will be turned pure white."

        val bmp = try { ImageTools.loadFile(Store.source(this, slot)) } catch (e: Exception) {
            Toast.makeText(this, "Image not found – please pick it again", Toast.LENGTH_LONG).show()
            finish(); return
        }
        src = bmp
        val q = Store.loadQuad(this, slot) ?: ImageTools.insetRect(bmp.width, bmp.height, 0.03f)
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
                if (slot.isCard) CardDetector.detect(s) else SignatureCleaner.suggestCrop(s)
            }
            b.cropView.setQuad(q)
            setBusy(false)
        }
    }

    private fun finishCrop() {
        val s = src ?: return
        val quad = b.cropView.quad.map { android.graphics.PointF(it.x, it.y) }.toTypedArray()
        setBusy(true)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    var out = CardDetector.warp(s, quad)
                    if (!slot.isCard) {
                        val cleaned = SignatureCleaner.clean(out)
                        if (cleaned != out) out.recycle()
                        out = cleaned
                    }
                    ImageTools.savePng(out, Store.result(this@CropActivity, slot))
                    out.recycle()
                    // Keep the re-rotated source and the frame so the crop can be edited again.
                    if (rotated) ImageTools.saveJpeg(s, Store.source(this@CropActivity, slot))
                    Store.saveQuad(this@CropActivity, slot, quad)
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
