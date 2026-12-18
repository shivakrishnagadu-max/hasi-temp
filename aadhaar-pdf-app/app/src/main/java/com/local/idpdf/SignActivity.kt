package com.local.idpdf

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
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
import java.util.Calendar
import java.util.Locale

/**
 * The customer signs the stamp with a finger. The operator picks the date (defaults to today),
 * which is printed onto the stamp and can be dragged to the "Dt....." line. Positions are remembered.
 */
class SignActivity : AppCompatActivity() {

    private lateinit var b: ActivitySignBinding
    private val cal: Calendar = Calendar.getInstance()
    private val fmt = SimpleDateFormat("dd-MM-yyyy", Locale.US)
    private val prefs by lazy { getSharedPreferences("stamp", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySignBinding.inflate(layoutInflater)
        setContentView(b.root)
        title = "Customer signature"

        val tf = Store.template(this)
        val template = try { ImageTools.loadFile(tf) } catch (_: Exception) {
            Toast.makeText(this, "Set up the stamp template first", Toast.LENGTH_LONG).show()
            finish(); return
        }
        b.pad.setTemplate(template)
        b.pad.dateX = prefs.getFloat("dateX", b.pad.dateX)
        b.pad.dateY = prefs.getFloat("dateY", b.pad.dateY)
        b.pad.dateSize = prefs.getFloat("dateSize", b.pad.dateSize)

        val who = Store.cardName(this)?.let { "Ask $it" } ?: "Ask the customer"
        b.hint.text = "$who to sign on the stamp with a finger. Drag the date onto the \"Dt…\" line if needed."

        b.btnUndo.setOnClickListener { b.pad.undo() }
        b.btnClear.setOnClickListener { b.pad.clearSignature() }
        b.btnDate.setOnClickListener { askDate() }
        b.btnSmaller.setOnClickListener { b.pad.dateSize = (b.pad.dateSize / 1.12f).coerceAtLeast(0.03f); b.pad.invalidate() }
        b.btnBigger.setOnClickListener { b.pad.dateSize = (b.pad.dateSize * 1.12f).coerceAtMost(0.25f); b.pad.invalidate() }
        b.btnDone.setOnClickListener { done() }

        if (savedInstanceState == null) askDate()
    }

    private fun askDate() {
        DatePickerDialog(this, { _, y, m, d ->
            cal.set(y, m, d)
            b.pad.dateText = fmt.format(cal.time)
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply {
            setTitle("Date to write on the stamp")
            setOnCancelListener { if (b.pad.dateText.isEmpty()) b.pad.dateText = fmt.format(cal.time) }
        }.show()
    }

    private fun done() {
        if (!b.pad.hasSignature()) {
            AlertDialog.Builder(this)
                .setMessage("The customer hasn't signed yet. Hand the phone to the customer to sign on the stamp.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        if (b.pad.dateText.isEmpty()) { askDate(); return }
        prefs.edit()
            .putFloat("dateX", b.pad.dateX)
            .putFloat("dateY", b.pad.dateY)
            .putFloat("dateSize", b.pad.dateSize)
            .apply()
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
