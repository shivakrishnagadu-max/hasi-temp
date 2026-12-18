package com.local.idpdf

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.local.idpdf.databinding.ActivitySignBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The customer signs the stamp and writes the date by hand, with a finger. The app only shows
 * today's date as a reminder - it never writes on the stamp.
 * Two fingers zoom and move the stamp so the small "Dt....." line is easy to write on.
 */
class SignActivity : AppCompatActivity() {

    private lateinit var b: ActivitySignBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySignBinding.inflate(layoutInflater)
        setContentView(b.root)
        title = "Signature & date"

        val template = try { ImageTools.loadFile(Store.template(this)) } catch (_: Exception) {
            Toast.makeText(this, "Set up the stamp template first", Toast.LENGTH_LONG).show()
            finish(); return
        }
        b.pad.setTemplate(template)

        b.btnUndo.setOnClickListener { b.pad.undo() }
        b.btnClear.setOnClickListener { b.pad.clearInk() }
        b.btnZoomIn.setOnClickListener { b.pad.zoomAround(1.5f) }
        b.btnZoomOut.setOnClickListener { b.pad.zoomAround(1 / 1.5f) }
        b.btnFit.setOnClickListener { b.pad.fit() }
        b.btnDone.setOnClickListener { done() }

        val today = SimpleDateFormat("dd-MM-yyyy", Locale.US).format(Date())
        val who = Store.cardName(this) ?: "the customer"
        b.hint.text = "Hand the phone to $who: sign above the text and write today's date ($today) on the \"Dt…\" line. " +
            "Pinch with two fingers to zoom, drag with two fingers to move."
    }

    private fun done() {
        if (!b.pad.hasInk()) {
            AlertDialog.Builder(this)
                .setMessage("Nothing written yet. Hand the phone to the customer to sign and write the date on the stamp.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        b.btnDone.isEnabled = false
        val img = b.pad.render()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val trimmed = SignatureCleaner.trimWhite(img)
                    ImageTools.savePng(trimmed, Store.result(this@SignActivity, Slot.SIGN))
                    // Keep a source + full-frame crop so "Adjust" still works on this picture.
                    ImageTools.saveJpeg(trimmed, Store.source(this@SignActivity, Slot.SIGN))
                    Store.saveQuad(this@SignActivity, Slot.SIGN, ImageTools.insetRect(trimmed.width, trimmed.height, 0f))
                }
                setResult(Activity.RESULT_OK)
                finish()
            } catch (e: Throwable) {
                b.btnDone.isEnabled = true
                Toast.makeText(this@SignActivity, "Could not save: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
