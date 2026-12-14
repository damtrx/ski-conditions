package app.snowslopedev

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File

/** Messenger-style camera for chat: live camera (Photo / Video), recent gallery strip with multi-select, gallery button,
 *  flash and front/back. Returns the chosen items as an ArrayList<Uri> extra "uris". */
class CameraActivity : androidx.activity.ComponentActivity() {
    companion object { const val MAX_VIDEO_S = 60; private const val PICK = 5 }
    private lateinit var preview: PreviewView
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var front = false; private var video = false; private var flash = false
    private val picked = LinkedHashSet<Uri>()
    private val badges = HashMap<Uri, TextView>()
    private lateinit var shutter: View; private lateinit var sendBtn: TextView; private lateinit var timer: TextView
    private lateinit var strip: LinearLayout; private lateinit var flashBtn: ImageView
    private lateinit var tabPhoto: TextView; private lateinit var tabVideo: TextView
    private lateinit var root: FrameLayout
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        fun round(res: Int, f: () -> Unit) = ImageView(this).apply {
            setImageResource(res); setColorFilter(Color.WHITE); setPadding(px(12), px(12), px(12), px(12))
            background = Ui.shape(this@CameraActivity, 0x66000000, 28); isClickable = true; setOnClickListener { f() } }
        flashBtn = round(R.drawable.ic_flash_off) { flash = !flash; flashBtn.setImageResource(if (flash) R.drawable.ic_flash_on else R.drawable.ic_flash_off); bind() }
        timer = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; visibility = View.GONE; setPadding(px(12), px(4), px(12), px(4))
            background = Ui.shape(this@CameraActivity, Color.rgb(200, 30, 30), 14) }
        strip = LinearLayout(this).apply { setPadding(px(4), 0, px(4), 0) }
        shutter = View(this).apply { isClickable = true; setOnClickListener { shoot() } }
        sendBtn = TextView(this).apply { setTextColor(Color.BLACK); textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(px(18), px(10), px(18), px(10)); background = Ui.shape(this@CameraActivity, Ui.PRIMARY, 22); visibility = View.GONE
            setTextColor(Color.WHITE); compoundDrawablePadding = px(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, getDrawable(R.drawable.ic_send)?.mutate()?.apply { setTint(Color.WHITE); setBounds(0, 0, px(20), px(20)) }, null)
            setOnClickListener { finishWith(picked.toList()) } }
        tabPhoto = tab("Photo") { setMode(false) }; tabVideo = tab("Video") { setMode(true) }
        root = FrameLayout(this)
        setContentView(root.apply {
            setBackgroundColor(Color.BLACK); fitsSystemWindows = true
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(round(R.drawable.ic_close) { finish() }, FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP or Gravity.START).apply { setMargins(px(16), px(16), 0, 0) })
            addView(flashBtn, FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP or Gravity.END).apply { setMargins(0, px(16), px(16), 0) })
            addView(timer, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(26) })
            addView(LinearLayout(this@CameraActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@CameraActivity).apply { gravity = Gravity.END; setPadding(0, 0, px(16), px(8)); addView(sendBtn) }, -1, -2)
                addView(android.widget.HorizontalScrollView(this@CameraActivity).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, -1, px(96))
                addView(LinearLayout(this@CameraActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(px(24), px(16), px(24), px(12))
                    addView(round(R.drawable.ic_image) { openGallery() }, LinearLayout.LayoutParams(px(52), px(52)))
                    addView(View(this@CameraActivity), LinearLayout.LayoutParams(0, 1, 1f))
                    addView(shutter, LinearLayout.LayoutParams(px(76), px(76)))
                    addView(View(this@CameraActivity), LinearLayout.LayoutParams(0, 1, 1f))
                    addView(round(R.drawable.ic_flip_camera) { front = !front; bind() }, LinearLayout.LayoutParams(px(52), px(52)))
                }, -1, -2)
                addView(LinearLayout(this@CameraActivity).apply { gravity = Gravity.CENTER; setPadding(0, px(4), 0, px(12))
                    addView(tabVideo); addView(tabPhoto) }, -1, -2)
            }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        setMode(false)
        val need = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else need += Manifest.permission.READ_EXTERNAL_STORAGE
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { bind(); loadRecent() } else requestPermissions(missing.toTypedArray(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(rc: Int, p: Array<String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else android.widget.Toast.makeText(this, "Camera permission is off: you can still pick from the gallery", android.widget.Toast.LENGTH_LONG).show()
        loadRecent()
    }

    private fun tab(t: String, f: () -> Unit) = TextView(this).apply { text = t; textSize = 16f; setTextColor(Color.WHITE)
        setPadding(px(22), px(8), px(22), px(8)); isClickable = true; setOnClickListener { if (recording == null) f() } }
    private fun setMode(v: Boolean) {
        video = v
        tabPhoto.background = if (!v) Ui.shape(this, 0x33FFFFFF, 20) else null
        tabVideo.background = if (v) Ui.shape(this, 0x33FFFFFF, 20) else null
        drawShutter(false)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
    }
    private fun drawShutter(rec: Boolean) {
        shutter.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(if (rec || video) Color.rgb(230, 40, 40) else Color.WHITE); setStroke(px(5), Color.WHITE)
            if (rec) { shape = android.graphics.drawable.GradientDrawable.RECTANGLE; cornerRadius = px(14).toFloat() }
        }
    }

    private fun bind() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            try {
                val p = f.get()
                val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                p.unbindAll()
                if (video) {
                    val rec = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))).build()
                    val vc = VideoCapture.withOutput(rec); videoCapture = vc
                    p.bindToLifecycle(this, sel, pv, vc).cameraControl.enableTorch(flash)
                } else {
                    val ic = ImageCapture.Builder().setFlashMode(if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build(); imageCapture = ic
                    p.bindToLifecycle(this, sel, pv, ic)
                }
            } catch (e: Exception) { android.widget.Toast.makeText(this, "Camera: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun outFile(ext: String) = File(File(cacheDir, "photos").apply { mkdirs() }, "cam_${System.currentTimeMillis()}.$ext")
    private fun uriOf(f: File) = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)

    @SuppressLint("MissingPermission")
    private fun shoot() {
        if (!video) {
            val ic = imageCapture ?: return
            val f = outFile("jpg")
            shutter.isEnabled = false
            ic.takePicture(ImageCapture.OutputFileOptions.Builder(f).build(), ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(o: ImageCapture.OutputFileResults) { shutter.isEnabled = true; review(f, false) }
                override fun onError(e: ImageCaptureException) { shutter.isEnabled = true; android.widget.Toast.makeText(this@CameraActivity, "Couldn't take the photo", android.widget.Toast.LENGTH_SHORT).show() }
            })
            return
        }
        recording?.let { it.stop(); return }
        val vc = videoCapture ?: return
        val f = outFile("mp4")
        var pending = vc.output.prepareRecording(this, FileOutputOptions.Builder(f).build())
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        drawShutter(true); timer.visibility = View.VISIBLE; timer.text = "0:00"
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Status -> {
                    val s = ev.recordingStats.recordedDurationNanos / 1_000_000_000
                    timer.text = "%d:%02d".format(s / 60, s % 60)
                    if (s >= MAX_VIDEO_S) recording?.stop()
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null; drawShutter(false); timer.visibility = View.GONE
                    if (!ev.hasError() || f.length() > 0) review(f, true)
                    else android.widget.Toast.makeText(this, "Recording failed", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** After taking a photo / video: look at it, then Retake or Send. */
    private fun review(f: File, isVideo: Boolean) {
        var player: androidx.media3.exoplayer.ExoPlayer? = null
        val ov = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); isClickable = true }
        if (isVideo) {
            player = androidx.media3.exoplayer.ExoPlayer.Builder(this).build().apply {
                setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.fromFile(f))); repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE; playWhenReady = true; prepare() }
            ov.addView(androidx.media3.ui.PlayerView(this).apply { this.player = player; useController = false }, FrameLayout.LayoutParams(-1, -1))
        } else ov.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })?.let { b ->
                val rot = try { androidx.exifinterface.media.ExifInterface(f.path).rotationDegrees } catch (e: Exception) { 0 }
                if (rot == 0) b else android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(rot.toFloat()) }, true) }) }, FrameLayout.LayoutParams(-1, -1))
        fun close() { player?.release(); root.removeView(ov) }
        // Retake (left) and a round send button (right), like Messenger
        val retake = TextView(this).apply { text = "↺  Retake"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(px(20), px(12), px(20), px(12)); background = Ui.shape(this@CameraActivity, 0x66000000, 24); isClickable = true
            setOnClickListener { close(); f.delete() } }
        val send = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Ui.PRIMARY) }
            elevation = px(6).toFloat(); isClickable = true
            addView(ImageView(this@CameraActivity).apply { setImageResource(R.drawable.ic_send); setColorFilter(Color.WHITE); rotation = -30f; translationX = px(2).toFloat() },
                FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER))
            setOnClickListener { player?.release(); finishWith(picked.toList() + uriOf(f)) } }
        ov.addView(retake, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(20), 0, 0, px(36)) })
        ov.addView(send, FrameLayout.LayoutParams(px(68), px(68), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(20), px(28)) })
        if (picked.isNotEmpty()) ov.addView(TextView(this).apply { text = "+ ${picked.size} selected"; setTextColor(Color.WHITE); textSize = 13f
            setShadowLayer(4f, 0f, 0f, Color.BLACK) }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(24), px(104)) })
        root.addView(ov, FrameLayout.LayoutParams(-1, -1))
    }

    /** Last 40 photos and videos for the strip; tap to select (numbers), Send N appears. */
    private fun loadRecent() {
        val ok = if (Build.VERSION.SDK_INT >= 33) checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (!ok) return
        Thread {
            val items = ArrayList<Triple<Uri, Boolean, Long>>()
            try {
                val files = MediaStore.Files.getContentUri("external")
                contentResolver.query(files, arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, "duration"),
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (1,3)", null, "${MediaStore.Files.FileColumns.DATE_ADDED} DESC")?.use { c ->
                    while (c.moveToNext() && items.size < 40) {
                        val id = c.getLong(0); val vid = c.getInt(1) == 3
                        val base = if (vid) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        items += Triple(ContentUris.withAppendedId(base, id), vid, if (c.isNull(2)) 0L else c.getLong(2))
                    }
                }
            } catch (e: Exception) {}
            runOnUiThread {
                strip.removeAllViews()
                for ((u, vid, dur) in items) {
                    val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF222222.toInt()) }
                    val badge = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; visibility = View.GONE
                        background = Ui.shape(this@CameraActivity, Ui.PRIMARY, 12) }
                    badges[u] = badge
                    strip.addView(FrameLayout(this).apply {
                        addView(iv, -1, -1)
                        if (vid) addView(TextView(this@CameraActivity).apply { val s = dur / 1000; text = "▶ %d:%02d".format(s / 60, s % 60); textSize = 11f; setTextColor(Color.WHITE)
                            setShadowLayer(4f, 0f, 0f, Color.BLACK) }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(5), 0, 0, px(4)) })
                        addView(badge, FrameLayout.LayoutParams(px(24), px(24), Gravity.TOP or Gravity.END).apply { setMargins(0, px(4), px(4), 0) })
                        setOnClickListener { toggle(u, this) }
                    }, LinearLayout.LayoutParams(px(92), px(92)).apply { setMargins(px(2), 0, px(2), 0) })
                    Thread {
                        val bmp = try {
                            if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(u, android.util.Size(240, 240), null)
                            else if (vid) @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(contentResolver, ContentUris.parseId(u), MediaStore.Video.Thumbnails.MINI_KIND, null)
                            else @Suppress("DEPRECATION") MediaStore.Images.Thumbnails.getThumbnail(contentResolver, ContentUris.parseId(u), MediaStore.Images.Thumbnails.MINI_KIND, null)
                        } catch (e: Exception) { null }
                        if (bmp != null) runOnUiThread { iv.setImageBitmap(bmp) }
                    }.start()
                }
            }
        }.start()
    }
    private fun toggle(u: Uri, v: View) {
        if (!picked.remove(u)) { if (picked.size >= 10) return; picked += u }
        v.foreground = if (u in picked) android.graphics.drawable.ColorDrawable(0x55000000) else null
        badges.forEach { (k, b) -> val i = picked.indexOf(k); b.visibility = if (i >= 0) View.VISIBLE else View.GONE; b.text = "${i + 1}" }
        sendBtn.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        sendBtn.text = "Send ${picked.size}"
    }

    private fun openGallery() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10)
            else Intent(Intent.ACTION_GET_CONTENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*")); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true) }
        try { startActivityForResult(i, PICK) } catch (e: Exception) { android.widget.Toast.makeText(this, "No gallery app", android.widget.Toast.LENGTH_SHORT).show() }
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        if (rc != PICK || res != RESULT_OK || data == null) return
        val out = ArrayList<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) out += c.getItemAt(i).uri } ?: data.data?.let { out += it }
        if (out.isNotEmpty()) finishWith(out)
    }
    private fun finishWith(uris: List<Uri>) {
        setResult(RESULT_OK, Intent().putParcelableArrayListExtra("uris", ArrayList(uris)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        finish()
    }
}
