package me.lens

import android.app.*
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.*
import android.widget.*
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class LensService : Service() {
  private val handler = Handler(Looper.getMainLooper())
  private var projection: MediaProjection? = null
  private var display: VirtualDisplay? = null
  private var reader: ImageReader? = null
  private var latest: Image? = null
  private var lens: LinearLayout? = null
  private lateinit var out: TextView
  private lateinit var params: WindowManager.LayoutParams
  private val wm by lazy { getSystemService(WindowManager::class.java) }
  private var job = 0

  override fun onBind(i: Intent?): IBinder? = null

  override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
    if (i == null || projection != null) return START_NOT_STICKY
    getSystemService(NotificationManager::class.java)
      .createNotificationChannel(NotificationChannel("lens", "Lens", NotificationManager.IMPORTANCE_LOW))
    val note = Notification.Builder(this, "lens").setContentTitle("Lens is on")
      .setSmallIcon(android.R.drawable.ic_menu_search).build()
    if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, 32) else startForeground(1, note)

    @Suppress("DEPRECATION")
    val data = i.getParcelableExtra<Intent>("data")!!
    val p = getSystemService(MediaProjectionManager::class.java)
      .getMediaProjection(i.getIntExtra("res", 0), data)!!
    projection = p
    p.registerCallback(object : MediaProjection.Callback() {
      override fun onStop() = stopSelf()
    }, handler)

    val m = DisplayMetrics()
    @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
    val r = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 3)
    r.setOnImageAvailableListener({
      val img = it.acquireLatestImage()
      if (img != null) { latest?.close(); latest = img }
    }, handler)
    reader = r
    display = p.createVirtualDisplay("lens", m.widthPixels, m.heightPixels, m.densityDpi,
      DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
    showLens(m)
    return START_NOT_STICKY
  }

  private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

  private fun bar(t: String) = TextView(this).apply {
    text = t; setTextColor(Color.WHITE); setBackgroundColor(0xFF1565C0.toInt())
    setPadding(px(10), px(8), px(10), px(8))
  }

  private fun showLens(m: DisplayMetrics) {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.background = GradientDrawable().apply { setStroke(px(2), 0xFF1565C0.toInt()) }
    val top = LinearLayout(this)
    val move = bar("✥ Drag over text")
    val close = bar("✕")
    top.addView(move, LinearLayout.LayoutParams(0, -2, 1f))
    top.addView(close)
    out = TextView(this).apply { textSize = 16f; setTextColor(Color.BLACK); setPadding(px(8), px(8), px(8), px(8)) }
    val scroll = ScrollView(this).apply { addView(out) }
    val grip = bar("⇲ Stretch")
    grip.gravity = Gravity.END
    box.addView(top)
    box.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    box.addView(grip)

    params = WindowManager.LayoutParams(m.widthPixels * 8 / 10, px(220),
      WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
    params.gravity = Gravity.TOP or Gravity.START
    params.x = m.widthPixels / 10; params.y = m.heightPixels / 4

    drag(move, scroll) { dx, dy, x, y -> params.x = x + dx; params.y = y + dy }
    drag(grip, scroll) { dx, dy, w, h ->
      params.width = maxOf(px(160), w + dx); params.height = maxOf(px(120), h + dy)
    }
    close.setOnClickListener { stopSelf() }
    lens = box
    wm.addView(box, params)
  }

  private fun drag(v: View, body: View, apply: (Int, Int, Int, Int) -> Unit) {
    var sx = 0f; var sy = 0f; var a = 0; var b = 0
    val resize = (v as TextView).text.startsWith("⇲")
    v.setOnTouchListener { _, e ->
      when (e.action) {
        MotionEvent.ACTION_DOWN -> {
          sx = e.rawX; sy = e.rawY
          a = if (resize) params.width else params.x
          b = if (resize) params.height else params.y
          job++
          out.text = ""; body.setBackgroundColor(Color.TRANSPARENT)
        }
        MotionEvent.ACTION_MOVE -> {
          apply((e.rawX - sx).toInt(), (e.rawY - sy).toInt(), a, b)
          wm.updateViewLayout(lens, params)
        }
        MotionEvent.ACTION_UP -> capture(body)
      }
      true
    }
  }

  private fun capture(body: View) {
    val box = lens ?: return
    val at = IntArray(2); body.getLocationOnScreen(at)
    val w = body.width; val h = body.height
    val mine = ++job
    box.alpha = 0f
    handler.postDelayed({
      val img = latest
      val crop = img?.let {
        val plane = it.planes[0]
        val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, it.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        full.copyPixelsFromBuffer(plane.buffer)
        val x = at[0].coerceIn(0, it.width - 1); val y = at[1].coerceIn(0, it.height - 1)
        Bitmap.createBitmap(full, x, y, minOf(w, it.width - x), minOf(h, it.height - y))
      }
      box.alpha = 1f
      body.setBackgroundColor(Color.WHITE)
      if (crop == null) out.text = "No picture yet. Try again." else read(crop, mine)
    }, 300)
  }

  private fun show(t: String, mine: Int) { if (mine == job) out.text = t }

  private fun read(bmp: Bitmap, mine: Int) {
    show("Reading…", mine)
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
      .process(InputImage.fromBitmap(bmp, 0))
      .addOnSuccessListener { res ->
        val text = res.textBlocks.joinToString("\n") { it.text.replace("\n", " ") }
        if (text.isBlank()) show("No text found.", mine) else translate(text, mine)
      }
      .addOnFailureListener { show("Could not read: ${it.message}", mine) }
  }

  private fun translate(text: String, mine: Int) {
    LanguageIdentification.getClient().identifyLanguage(text).addOnSuccessListener { tag ->
      val from = TranslateLanguage.fromLanguageTag(tag) ?: TranslateLanguage.FRENCH
      if (from == TranslateLanguage.ENGLISH) { show(text, mine); return@addOnSuccessListener }
      val t = Translation.getClient(TranslatorOptions.Builder()
        .setSourceLanguage(from).setTargetLanguage(TranslateLanguage.ENGLISH).build())
      show("Translating… (first time downloads the language)", mine)
      t.downloadModelIfNeeded().addOnSuccessListener {
        val lines = text.split("\n").map { t.translate(it) }
        com.google.android.gms.tasks.Tasks.whenAllSuccess<String>(lines)
          .addOnSuccessListener { show(it.joinToString("\n\n"), mine); t.close() }
          .addOnFailureListener { show("Translation failed: ${it.message}", mine) }
      }.addOnFailureListener { show("Download failed. Check internet.", mine) }
    }.addOnFailureListener { show("Language check failed: ${it.message}", mine) }
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    lens?.let { wm.removeView(it) }; lens = null
    display?.release(); latest?.close(); latest = null; reader?.close()
    projection?.stop()
    super.onDestroy()
  }
}
