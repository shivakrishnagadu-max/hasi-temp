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
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.local.idpdf.databinding.ActivityMainBinding
import com.local.idpdf.databinding.ItemSlotBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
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
    /** True while picking/taking the photo for the one-time stamp template. */
    private var pickingTemplate = false
    private var templateRemoveInk = false
    private var autoFileName = ""

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { if (pickingTemplate) processTemplate(uri) else processPicked(pickingFor, uri) }
    }

    private val cameraFile by lazy { File(File(cacheDir, "work").apply { mkdirs() }, "camera.jpg") }
    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok && cameraFile.length() > 0) {
            val uri = Uri.fromFile(cameraFile)
            if (pickingTemplate) processTemplate(uri) else processPicked(pickingFor, uri)
        }
    }

    private val cropLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshSlots()
        invalidateOutput()
        updateCardName()
    }

    private val templateCropLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        refreshSlots()
        if (r.resultCode == RESULT_OK && Store.template(this).exists()) openSignPad()
    }

    private val signLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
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
        pickingTemplate = savedInstanceState?.getBoolean("pickingTemplate") ?: false
        templateRemoveInk = savedInstanceState?.getBoolean("templateRemoveInk") ?: false

        for (slot in Slot.values()) {
            val v = ItemSlotBinding.inflate(layoutInflater, b.slots, true)
            v.title.text = slot.title
            v.btnCamera.visibility = if (slot == Slot.SIGN) View.VISIBLE else View.GONE
            v.signRow.visibility = if (slot == Slot.SIGN) View.VISIBLE else View.GONE
            v.btnSignPad.setOnClickListener { if (Store.template(this).exists()) openSignPad() else setUpTemplate() }
            v.btnTemplate.setOnClickListener { setUpTemplate() }
            v.btnGallery.setOnClickListener {
                pickingFor = slot
                pickingTemplate = false
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            v.btnCamera.setOnClickListener {
                pickingFor = slot
                pickingTemplate = false
                launchCamera()
            }
            v.btnEdit.setOnClickListener { openCrop(slot) }
            v.thumb.setOnClickListener { if (Store.source(this, slot).exists()) openCrop(slot) }
            slotViews[slot] = v
        }

        autoFileName = Store.cardName(this)?.let { nameToFile(it) }
            ?: ("Aadhaar_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()))
        b.fileName.setText(autoFileName)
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
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    // ------------------------------------------------------------------ pictures shared into the app

    private fun sharedUris(i: Intent): List<Uri> {
        val out = LinkedHashSet<Uri>()
        when (i.action) {
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { out += it }
            else -> return emptyList()
        }
        i.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { out += it } }
        return out.toList()
    }

    /**
     * Pictures shared from WhatsApp / Gallery / Files: read each one, decide whether it is the card
     * front, the back or the signed stamp from its text, and fill the matching slot. Asks only when
     * a picture can't be told apart (or its slot is already taken by another shared picture).
     */
    private fun handleShare(i: Intent?) {
        val uris = i?.let { sharedUris(it) }.orEmpty()
        if (uris.isEmpty()) return
        setIntent(Intent(this, MainActivity::class.java)) // don't handle the same share twice
        if (uris.size > 3) toast("Only the first 3 pictures are used")
        lifecycleScope.launch {
            val added = ArrayList<Slot>()
            var n = 0
            for (u in uris.take(3)) {
                n++
                busy("Reading picture $n of ${minOf(3, uris.size)}…")
                try {
                    val (raw, rot, guess) = withContext(Dispatchers.Default) {
                        val raw = ImageTools.load(this@MainActivity, u, 3200)
                        val (rot, text) = Orientation.analyze(raw)
                        Triple(raw, rot, Orientation.classify(text))
                    }
                    var slot = guess
                    if (slot == null || slot in added) {
                        busy(null)
                        val preview = withContext(Dispatchers.Default) {
                            ImageTools.rotate(ImageTools.scaleToMax(raw, 900), rot)
                        }
                        slot = askSlot(preview, added)
                    }
                    if (slot == null) continue
                    busy(if (slot.isCard) "Cropping ${slot.title.lowercase()}…" else "Cleaning the stamp…")
                    withContext(Dispatchers.Default) { prepareSlot(slot, raw, rot) }
                    added += slot
                } catch (e: Throwable) {
                    busy(null)
                    toast("Could not read a shared picture: ${e.message}")
                }
            }
            busy(null)
            refreshSlots()
            invalidateOutput()
            updateCardName()
            when {
                added.size == 1 -> openCrop(added[0])
                added.isNotEmpty() -> Snackbar.make(
                    b.root,
                    "Added: ${added.joinToString { it.title }}. Tap Adjust to fine-tune a crop.",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Ask which slot a shared picture belongs to. null = skip it. */
    private suspend fun askSlot(preview: android.graphics.Bitmap, taken: List<Slot>): Slot? =
        suspendCancellableCoroutine { cont ->
            val options = Slot.values().filter { it !in taken }
            val labels = options.map { it.title } + "Skip this picture"
            val d = resources.displayMetrics.density
            val header = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), (4 * d).toInt())
                addView(android.widget.TextView(context).apply {
                    text = "What is this picture?"
                    textSize = 18f
                    setTextColor(android.graphics.Color.rgb(27, 31, 36))
                })
                addView(android.widget.ImageView(context).apply {
                    setImageBitmap(preview)
                    adjustViewBounds = true
                    maxHeight = (200 * d).toInt()
                    setPadding(0, (12 * d).toInt(), 0, 0)
                })
            }
            var answered = false
            val dlg = AlertDialog.Builder(this)
                .setCustomTitle(header)
                .setItems(labels.toTypedArray()) { _, which ->
                    answered = true
                    if (cont.isActive) cont.resume(options.getOrNull(which))
                }
                .setOnDismissListener { if (!answered && cont.isActive) cont.resume(null) }
                .show()
            cont.invokeOnCancellation { dlg.dismiss() }
        }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("picking", pickingFor.name)
        outState.putBoolean("pickingTemplate", pickingTemplate)
        outState.putBoolean("templateRemoveInk", templateRemoveInk)
    }

    private fun launchCamera() {
        cameraFile.delete()
        val uri = FileProvider.getUriForFile(this, "$packageName.files", cameraFile)
        try { takePhoto.launch(uri) } catch (_: ActivityNotFoundException) { toast("No camera app found") }
    }

    // ------------------------------------------------------------------ stamp template + signing

    private fun openSignPad() {
        signLauncher.launch(Intent(this, SignActivity::class.java))
    }

    /** One-time setup: photo of the printed stamp -> clean white template. */
    private fun setUpTemplate() {
        val choices = arrayOf("The photo already has an old signature/date in pen – remove it")
        val checked = booleanArrayOf(false)
        AlertDialog.Builder(this)
            .setTitle("Stamp template (one time)")
            .setMultiChoiceItems(choices, checked) { _, _, isChecked -> checked[0] = isChecked }
            .setMessage(null)
            .setPositiveButton("Gallery") { _, _ ->
                templateRemoveInk = checked[0]; pickingTemplate = true
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            .setNeutralButton("Camera") { _, _ ->
                templateRemoveInk = checked[0]; pickingTemplate = true
                launchCamera()
            }
            .setNegativeButton("Cancel", null)
            .show()
        toast("Best result: stamp a blank paper and photograph it. Pen removal works for blue/red ink over a black stamp.")
    }

    private fun processTemplate(uri: Uri) {
        pickingTemplate = false
        busy("Preparing the stamp…")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val ctx = this@MainActivity
                    val raw = ImageTools.load(ctx, uri, 2600)
                    val rot = Orientation.bestRotation(raw, listOf(0, 90, 270, 180))
                    val upright = ImageTools.rotate(raw, rot)
                    ImageTools.saveJpeg(upright, Store.templateSource(ctx))
                    Store.saveQuad(Store.templateQuad(ctx), SignatureCleaner.suggestCrop(upright))
                }
                busy(null)
                templateCropLauncher.launch(
                    Intent(this@MainActivity, CropActivity::class.java)
                        .putExtra(CropActivity.EXTRA_TEMPLATE, true)
                        .putExtra(CropActivity.EXTRA_REMOVE_INK, templateRemoveInk)
                )
            } catch (e: Throwable) {
                busy(null)
                toast("Could not read that picture: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ name from the card

    private fun nameToFile(name: String) =
        name.trim().replace(Regex("\\s+"), "_") + "_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** Reads the holder's name from the cropped front card (on-device) to suggest the file name. */
    private fun updateCardName() {
        val front = Store.result(this, Slot.FRONT)
        val nameF = Store.nameFile(this)
        if (!front.exists() || (nameF.exists() && nameF.lastModified() >= front.lastModified())) return
        lifecycleScope.launch {
            val name = withContext(Dispatchers.Default) {
                try { Orientation.cardName(ImageTools.loadFile(front)) } catch (_: Throwable) { null }
            }
            nameF.writeText(name ?: "")
            if (name != null) {
                val current = b.fileName.text?.toString().orEmpty()
                if (current == autoFileName || current.startsWith("Aadhaar_")) {
                    autoFileName = nameToFile(name)
                    b.fileName.setText(autoFileName)
                }
            }
        }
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
            if (slot == Slot.SIGN) {
                v.btnTemplate.text = if (Store.template(this).exists()) "Change stamp template" else "Set up stamp template"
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
    /**
     * Blocking (call off the main thread): find edges / make upright / clean, and save the source,
     * the crop frame and a ready-to-use result for [slot]. [knownRot] skips orientation detection
     * for the stamp when it is already known.
     */
    private fun prepareSlot(slot: Slot, raw: android.graphics.Bitmap, knownRot: Int? = null) {
        val ctx = this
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
            val rot = knownRot ?: Orientation.bestRotation(raw, listOf(0, 90, 270, 180))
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

    private fun processPicked(slot: Slot, uri: Uri) {
        busy(if (slot.isCard) "Finding the card edges…" else "Cleaning the signature…")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val raw = ImageTools.load(this@MainActivity, uri, if (slot.isCard) 3200 else 2600)
                    prepareSlot(slot, raw)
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
