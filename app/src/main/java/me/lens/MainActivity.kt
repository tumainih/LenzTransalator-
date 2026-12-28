package me.lens

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button

class MainActivity : Activity() {
  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    setContentView(Button(this).apply {
      text = "START LENS"
      setOnClickListener { start() }
    })
  }

  private fun start() {
    if (!Settings.canDrawOverlays(this)) {
      startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
      return
    }
    val m = getSystemService(MediaProjectionManager::class.java)
    val ask = if (Build.VERSION.SDK_INT >= 34)
      m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    else m.createScreenCaptureIntent()
    startActivityForResult(ask, 1)
  }

  override fun onActivityResult(req: Int, res: Int, data: Intent?) {
    if (res != RESULT_OK || data == null) return
    startForegroundService(Intent(this, LensService::class.java).putExtra("res", res).putExtra("data", data))
    moveTaskToBack(true)
  }
}
