package com.hongwu.light

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.hongwu.light.ui.theme.LightTheme

class MainActivity : ComponentActivity() {

    // 外部"打开方式/分享"传入的图片，值变化时由界面消费并加载
    private val incomingUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 取图不做 savedInstanceState 判断：进程被回收后恢复也能拿到本次 intent 的图片，
        // 重复投递（旋转重建等）由 ViewModel 按 uri 去重
        incomingUri.value = resolveImageUri(intent)
        setContent {
            LightTheme {
                PhotoFrameApp(incomingUri = incomingUri.value)
            }
        }
    }

    // 应用已在前台时从图库再次"打开方式"进来，走这里更新待加载图片
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)  // 同步为当前 intent，保证后续读取与恢复一致
        resolveImageUri(intent)?.let { incomingUri.value = it }
    }

    /** 从 VIEW / SEND 两种入口取出图片 Uri：VIEW 取 data，SEND 取 EXTRA_STREAM */
    private fun resolveImageUri(intent: Intent?): Uri? {
        val uri = when (intent?.action) {
            // 旧版 getParcelableExtra(String) 全版本可用，minSdk 29 不能直接用 33+ 的类型化重载
            @Suppress("DEPRECATION")
            Intent.ACTION_SEND -> runCatching { intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri }.getOrNull()
            else -> intent?.data
        }
        // 只接受可被 ContentResolver 读取的本地图片地址
        return uri?.takeIf { it.scheme == "content" || it.scheme == "file" }
    }
}
