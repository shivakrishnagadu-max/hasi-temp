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
    /** After the crop check of a shared picture, go straight on to the customer's signature. */
    private var signAfterCrop = false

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
        if (signAfterCrop) { signAfterCrop = false; maybeOpenSignPad() }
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
        signAfterCrop = savedInstanceState?.getBoolean("signAfterCrop") ?: false

        for (slot in Slot.values()) {
            val v = ItemSlotBinding.inflate(layoutInflater, b.slots, true)
            v.title.text = slot.title
            if (slot == Slot.FULL) v.empty.text = "Optional: e-Aadhaar / both sides in one picture"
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
     * Pictures shared from WhatsApp / Gallery / Files (the stamp is fixed, so normally just the card):
     *  - each picture is read on-device and sorted into front / back / full Aadhaar (both sides in
     *    one picture); the app asks with a preview only when it can't tell
     *  - if one picture is a full Aadhaar, only that one is used
     *  - a share with a front or full Aadhaar starts a new customer: the previous customer's
     *    pictures and signature are cleared first
     *  - then the signing pad opens (once the stamp template is set up)
     */
    private fun handleShare(i: Intent?) {
        val uris = i?.let { sharedUris(it) }.orEmpty()
        if (uris.isEmpty()) return
        setIntent(Intent(this, MainActivity::class.java)) // don't handle the same share twice
        if (uris.size > 3) toast("Only the first 3 pictures are used")
        lifecycleScope.launch {
            // 1) Read every picture (small copy) and guess what it is.
            class Item(val uri: Uri, val rot: Int, var slot: Slot?, val preview: android.graphics.Bitmap)
            val items = ArrayList<Item>()
            uris.take(3).forEachIndexed { k, u ->
                busy("Reading picture ${k + 1} of ${minOf(3, uris.size)}…")
                try {
                    items += withContext(Dispatchers.Default) {
                        val small = ImageTools.load(this@MainActivity, u, 1600)
                        val (rot, text) = Orientation.analyze(small)
                        val pv = ImageTools.rotate(ImageTools.scaleToMax(small, 900), rot)
                        Item(u, rot, Orientation.classify(text), pv)
                    }
                } catch (e: Throwable) {
                    toast("Could not read a shared picture: ${e.message}")
                }
            }
            busy(null)
            if (items.isEmpty()) return@launch

            // 2) A full Aadhaar (both sides in one picture) is used on its own.
            val fullItem = items.firstOrNull { it.slot == Slot.FULL }
            val chosen: List<Item> = if (fullItem != null) {
                if (items.size > 1) toast("Using the full Aadhaar picture only")
                listOf(fullItem)
            } else {
                val taken = ArrayList<Slot>()
                for (it in items) {
                    if (it.slot == null || it.slot in taken) it.slot = askSlot(it.preview, taken)
                    it.slot?.let { s -> taken += s }
                }
                items.filter { it.slot != null }
            }
            if (chosen.isEmpty()) return@launch
            val slots = chosen.map { it.slot!! }

            // 3) New customer? Clear the previous customer's pictures and signature.
            if (Slot.FRONT in slots || Slot.FULL in slots) {
                Slot.values().forEach { Store.clear(this@MainActivity, it) }
                autoFileName = "Aadhaar_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                b.fileName.setText(autoFileName)
            } else {
                slots.forEach { clearConflicting(it) }
            }

            // 4) Crop / straighten each chosen picture at full resolution.
            val added = ArrayList<Slot>()
            for (it in chosen) {
                val slot = it.slot!!
                busy(when (slot.kind) {
                    Slot.Kind.CARD -> "Cropping ${slot.title.lowercase()}…"
                    Slot.Kind.DOC -> "Cropping the Aadhaar…"
                    Slot.Kind.SIGN -> "Cleaning the stamp…"
                })
                try {
                    withContext(Dispatchers.Default) {
                        val raw = ImageTools.load(this@MainActivity, it.uri, 3200)
                        prepareSlot(slot, raw, it.rot)
                    }
                    added += slot
                } catch (e: Throwable) {
                    toast("Could not process a shared picture: ${e.message}")
                }
            }
            busy(null)
            refreshSlots()
            invalidateOutput()
            updateCardName()
            if (added.isEmpty()) return@launch

            // 5) Quick crop check for a single picture, then the customer's signature.
            val cardsReady = Slot.FULL in added ||
                (Store.result(this@MainActivity, Slot.FRONT).exists() && Store.result(this@MainActivity, Slot.BACK).exists())
            if (added.size == 1) {
                signAfterCrop = cardsReady
                openCrop(added[0])
            } else {
                Snackbar.make(b.root, "Added: ${added.joinToString { shortTitle(it) }}. Tap Adjust to fine-tune a crop.",
                    Snackbar.LENGTH_LONG).show()
                if (cardsReady) maybeOpenSignPad()
            }
        }
    }

    private fun shortTitle(s: Slot) = when (s) {
        Slot.FRONT -> "front"; Slot.BACK -> "back"; Slot.FULL -> "full Aadhaar"; Slot.SIGN -> "stamp"
    }

    /** Front/back and the full-Aadhaar picture are alternatives: adding one removes the other. */
    private fun clearConflicting(added: Slot) {
        when (added) {
            Slot.FULL -> { Store.clear(this, Slot.FRONT); Store.clear(this, Slot.BACK) }
            Slot.FRONT, Slot.BACK -> Store.clear(this, Slot.FULL)
            Slot.SIGN -> {}
        }
    }

    /** Open the signing pad if the stamp is set up and this customer hasn't signed yet. */
    private fun maybeOpenSignPad() {
        if (Store.template(this).exists() && !Store.result(this, Slot.SIGN).exists()) openSignPad()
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
        outState.putBoolean("signAfterCrop", signAfterCrop)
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
        val front = Store.result(this, Slot.FRONT).takeIf { it.exists() } ?: Store.result(this, Slot.FULL)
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
        if (slot.kind == Slot.Kind.DOC) {
            val rot = knownRot ?: Orientation.bestRotation(raw, listOf(0, 90, 270, 180))
            upright = ImageTools.rotate(raw, rot)
            quad = CardDetector.detect(upright, card = false)
        } else if (slot.isCard) {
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
        if (slot.kind == Slot.Kind.SIGN) res = SignatureCleaner.clean(res)
        ImageTools.savePng(res, Store.result(ctx, slot))
    }

    private fun processPicked(slot: Slot, uri: Uri) {
        busy(if (slot.kind == Slot.Kind.SIGN) "Cleaning the signature…" else "Finding the edges…")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    val raw = ImageTools.load(this@MainActivity, uri, if (slot.kind == Slot.Kind.SIGN) 2600 else 3200)
                    prepareSlot(slot, raw)
                }
                clearConflicting(slot)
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
        val has = { s: Slot -> Store.result(this, s).exists() }
        if (Slot.values().none(has)) { toast("Add the pictures first"); return }
        val missing = buildList {
            if (!has(Slot.FULL)) {
                if (!has(Slot.FRONT)) add(Slot.FRONT)
                if (!has(Slot.BACK)) add(Slot.BACK)
            }
            if (!has(Slot.SIGN)) add(Slot.SIGN)
        }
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
