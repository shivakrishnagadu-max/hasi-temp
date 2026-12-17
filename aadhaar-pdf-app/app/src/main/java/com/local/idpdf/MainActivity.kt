package com.local.idpdf

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.local.idpdf.databinding.ActivityMainBinding
import com.local.idpdf.databinding.ItemSlotBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val slotViews = HashMap<Slot, ItemSlotBinding>()
    private var pickingFor: Slot = Slot.FRONT
    private var lastPdf: File? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) processPicked(pickingFor, uri)
    }

    private val cameraFile by lazy { File(File(cacheDir, "work").apply { mkdirs() }, "camera.jpg") }
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && cameraFile.length() > 0) processPicked(pickingFor, Uri.fromFile(cameraFile))
    }

    private val cropLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshSlots()
        invalidateOutput()
    }

    private val storagePerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) saveToDownloads() else toast("Permission needed to save into Downloads – use Share instead")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (!OpenCVLoader.initLocal()) toast("Image engine failed to load")

        pickingFor = savedInstanceState?.getString("picking")?.let { Slot.valueOf(it) } ?: Slot.FRONT

        for (slot in Slot.values()) {
            val v = ItemSlotBinding.inflate(layoutInflater, b.slots, true)
            v.title.text = slot.title
            v.btnCamera.visibility = if (slot == Slot.SIGN) View.VISIBLE else View.GONE
            v.btnGallery.setOnClickListener {
                pickingFor = slot
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            v.btnCamera.setOnClickListener {
                pickingFor = slot
                cameraFile.delete()
                val uri = FileProvider.getUriForFile(this, "$packageName.files", cameraFile)
                try { takePhoto.launch(uri) } catch (_: ActivityNotFoundException) { toast("No camera app found") }
            }
            v.btnEdit.setOnClickListener { openCrop(slot) }
            v.thumb.setOnClickListener { if (Store.source(this, slot).exists()) openCrop(slot) }
            slotViews[slot] = v
        }

        b.fileName.setText("Aadhaar_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()))
        b.btnMake.setOnClickListener { makePdf() }
        b.btnSave.setOnClickListener { saveClicked() }
        b.btnShare.setOnClickListener { share() }
        b.btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("Delete all pictures and the generated PDF from this app?")
                .setPositiveButton("Delete") { _, _ ->
                    Slot.values().forEach { Store.clear(this, it) }
                    Store.outDir(this).listFiles()?.forEach { it.delete() }
                    refreshSlots(); invalidateOutput()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        refreshSlots()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("picking", pickingFor.name)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun busy(msg: String?) {
        b.busy.visibility = if (msg == null) View.GONE else View.VISIBLE
        b.busyText.text = msg ?: ""
    }

    private fun refreshSlots() {
        for ((slot, v) in slotViews) {
            val f = Store.result(this, slot)
            if (f.exists()) {
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                v.thumb.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath, o))
                v.empty.visibility = View.GONE
                v.btnEdit.isEnabled = true
            } else {
                v.thumb.setImageDrawable(null)
                v.empty.visibility = View.VISIBLE
                v.btnEdit.isEnabled = false
            }
        }
    }

    private fun invalidateOutput() {
        lastPdf = null
        b.preview.visibility = View.GONE
        b.outRow.visibility = View.GONE
        b.status.text = ""
    }

    private fun openCrop(slot: Slot) {
        if (!Store.source(this, slot).exists()) return
        cropLauncher.launch(Intent(this, CropActivity::class.java).putExtra(CropActivity.EXTRA_SLOT, slot.name))
    }

    /** Load -> find edges -> make upright -> save -> open the crop editor for a quick check. */
    private fun processPicked(slot: Slot, uri: Uri) {
        busy(if (slot.isCard) "Finding the card edges…" else "Cleaning the signature…")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val ctx = this@MainActivity
                    val raw = ImageTools.load(ctx, uri, if (slot.isCard) 3200 else 2600)
                    val upright: android.graphics.Bitmap
                    val quad: Array<PointF>
                    if (slot.isCard) {
                        val q0 = CardDetector.detect(raw)
                        val warped = CardDetector.warp(raw, q0)
                        val base = if (warped.height > warped.width) 90 else 0
                        val rot = Orientation.bestRotation(warped, listOf(base, base + 180))
                        warped.recycle()
                        upright = ImageTools.rotate(raw, rot)
                        quad = ImageTools.order(ImageTools.rotatePoints(q0, raw.width, raw.height, rot))
                    } else {
                        val rot = Orientation.bestRotation(raw, listOf(0, 90, 270, 180))
                        upright = ImageTools.rotate(raw, rot)
                        quad = SignatureCleaner.suggestCrop(upright)
                    }
                    ImageTools.saveJpeg(upright, Store.source(ctx, slot))
                    Store.saveQuad(ctx, slot, quad)
                    // Produce a result right away (so "back" in the editor still leaves a usable picture).
                    var res = CardDetector.warp(upright, quad)
                    if (!slot.isCard) res = SignatureCleaner.clean(res)
                    ImageTools.savePng(res, Store.result(ctx, slot))
                }
                busy(null)
                refreshSlots()
                invalidateOutput()
                openCrop(slot)
            } catch (e: Throwable) {
                busy(null)
                toast("Could not read that picture: ${e.message}")
            }
        }
    }

    private fun cardWidthMm(): Double = when (b.sizeGroup.checkedButtonId) {
        R.id.size86 -> 85.6
        R.id.size120 -> 120.0
        else -> 100.0
    }

    private fun makePdf() {
        val missing = Slot.values().filter { !Store.result(this, it).exists() }
        if (missing.size == Slot.values().size) { toast("Add the pictures first"); return }
        val go = {
            busy("Making the PDF…")
            lifecycleScope.launch {
                try {
                    val out = withContext(Dispatchers.Default) {
                        PdfMaker.make(this@MainActivity, cardWidthMm(), b.fileName.text?.toString() ?: "")
                    }
                    lastPdf = out.pdf
                    b.preview.setImageBitmap(out.preview)
                    b.preview.visibility = View.VISIBLE
                    b.outRow.visibility = View.VISIBLE
                    b.status.text = "Ready: ${out.pdf.name} (${out.pdf.length() / 1024} KB). Check the preview, then save or share."
                    b.preview.post { (b.root.getChildAt(0) as? android.widget.ScrollView)?.smoothScrollTo(0, b.btnMake.top) }
                } catch (e: Throwable) {
                    toast("Could not make the PDF: ${e.message}")
                } finally {
                    busy(null)
                }
            }
        }
        if (missing.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("Missing: ${missing.joinToString { it.title }}. Make the PDF anyway?")
                .setPositiveButton("Make PDF") { _, _ -> go() }
                .setNegativeButton("Cancel", null)
                .show()
        } else go()
    }

    private fun saveClicked() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else saveToDownloads()
    }

    private fun saveToDownloads() {
        val pdf = lastPdf ?: return
        try {
            val uri: Uri
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, pdf.name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/IdCardPdf")
                }
                uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Downloads folder not available")
                contentResolver.openOutputStream(uri).use { out -> pdf.inputStream().use { it.copyTo(out!!) } }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "IdCardPdf")
                dir.mkdirs()
                var dest = File(dir, pdf.name)
                var i = 1
                while (dest.exists()) dest = File(dir, pdf.nameWithoutExtension + " ($i).pdf").also { i++ }
                pdf.copyTo(dest)
                uri = FileProvider.getUriForFile(this, "$packageName.files", pdf)
            }
            Snackbar.make(b.root, "Saved to Downloads/IdCardPdf/${pdf.name}", Snackbar.LENGTH_LONG)
                .setAction("Open") { openPdf(uri) }
                .show()
        } catch (e: Exception) {
            toast("Save failed: ${e.message}")
        }
    }

    private fun openPdf(uri: Uri) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(i) } catch (_: ActivityNotFoundException) { toast("No PDF viewer installed") }
    }

    private fun share() {
        val pdf = lastPdf ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.files", pdf)
        val send = Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share PDF"))
    }
}
