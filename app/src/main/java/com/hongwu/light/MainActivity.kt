package com.hongwu.light

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.hongwu.light.ui.theme.LightTheme

/**
 * 一次性的外部图片事件：token 区分每次投递（重复分享同一批图也是新事件），
 * replay 标记 onCreate 重放（旋转/进程重建），由 ViewModel 按内容去重
 */
data class IncomingImages(val uris: List<Uri>, val token: Int, val replay: Boolean)

class MainActivity : ComponentActivity() {

    // 外部"打开方式/分享"传入的图片：一次性事件，界面消费后清空，避免旋转重建后重放覆盖用户当前选图
    private val incoming = mutableStateOf<IncomingImages?>(null)
    private var incomingToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 取图不做 savedInstanceState 判断：进程被回收后恢复也能拿到本次 intent 的图片；
        // 旋转重建的重放带 replay 标记，由 ViewModel 按内容去重
        deliverIntent(intent, replay = true)
        setContent {
            LightTheme {
                PhotoFrameApp(
                    incoming = incoming.value,
                    onIncomingConsumed = { incoming.value = null }
                )
            }
        }
    }

    // 应用已在前台时从图库再次"打开方式/分享"进来，走这里更新待加载图片
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)  // 同步为当前 intent，保证后续读取与恢复一致
        deliverIntent(intent, replay = false)  // 新分享始终是新事件，即使内容与上一次相同
    }

    /** 把 intent 里的图片包成一次性事件；没带图时不投递，别把上一次的重放一遍 */
    private fun deliverIntent(intent: Intent?, replay: Boolean) {
        val uris = resolveImageUris(intent)
        if (uris.isEmpty()) return
        incoming.value = IncomingImages(uris, ++incomingToken, replay)
    }

    /**
     * 从 VIEW / SEND / SEND_MULTIPLE 三种入口取出图片地址，一律汇成列表
     * 只有一张时列表长度为 1，界面仍按老规矩进相框页；多选分享才有第二张，由界面转交拼图
     */
    @Suppress("DEPRECATION")  // 旧版 getParcelableExtra(String) 全版本可用，minSdk 29 不能直接用 33+ 的类型化重载
    private fun resolveImageUris(intent: Intent?): List<Uri> {
        val uris = when (intent?.action) {
            Intent.ACTION_SEND ->
                if (intent.type?.startsWith("image/") != false) listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                else emptyList()
            Intent.ACTION_SEND_MULTIPLE ->
                if (intent.type?.startsWith("image/") != false) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: arrayListOf()
                else emptyList()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()  // 其它 action 一律不当图片处理
        }
        // 只接受 content:// 地址：file:// 可被第三方应用借本应用权限读取私有文件（intent 重定向风险），
        // 现代图库与分享面板一律给 content://
        return uris.filter { it.scheme == "content" }
    }
}
