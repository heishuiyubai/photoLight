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

    // 外部"打开方式/分享"传入的图片，值变化时由界面消费并加载；多张时走拼图，单张走相框
    private val incomingUris = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 取图不做 savedInstanceState 判断：进程被回收后恢复也能拿到本次 intent 的图片，
        // 重复投递（旋转重建等）由 ViewModel 按 uri 去重
        incomingUris.value = resolveImageUris(intent)
        setContent {
            LightTheme {
                PhotoFrameApp(incomingUris = incomingUris.value)
            }
        }
    }

    // 应用已在前台时从图库再次"打开方式/分享"进来，走这里更新待加载图片
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)  // 同步为当前 intent，保证后续读取与恢复一致
        val uris = resolveImageUris(intent)
        if (uris.isNotEmpty()) incomingUris.value = uris  // 空列表意味着这次 intent 没带图，别把上一次的重放一遍
    }

    /**
     * 从 VIEW / SEND / SEND_MULTIPLE 三种入口取出图片地址，一律汇成列表
     * 只有一张时列表长度为 1，界面仍按老规矩进相框页；多选分享才有第二张，由界面转交拼图
     */
    private fun resolveImageUris(intent: Intent?): List<Uri> {
        val uris = when (intent?.action) {
            // 旧版 getParcelableExtra(String) 全版本可用，minSdk 29 不能直接用 33+ 的类型化重载
            @Suppress("DEPRECATION")
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            @Suppress("DEPRECATION")
            Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: arrayListOf()
            else -> listOfNotNull(intent?.data)
        }
        // 只接受可被 ContentResolver 读取的本地图片地址
        return uris.filter { it.scheme == "content" || it.scheme == "file" }
    }
}
