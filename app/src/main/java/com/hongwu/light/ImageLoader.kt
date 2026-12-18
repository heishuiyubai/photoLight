package com.hongwu.light

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** 预览解码目标上限：长边超过该值的图片降采样，控制交互期内存占用 */
private const val PREVIEW_TARGET_SIZE = 2048

/** 高分辨率导出目标上限：兼顾画质与内存（约 48MB 量级），超大图仍按 2 的幂降采样 */
const val EXPORT_TARGET_SIZE = 4096

/**
 * 从 Uri 加载 Bitmap：
 * 优先走 ImageDecoder，自动应用 EXIF 方向（手机竖拍照片常为横置存储+方向标记，
 * BitmapFactory 解码会得到歪斜的图）；解码失败时回退 BitmapFactory。
 * 注意：PNG 等格式本身不携带方向标记，两条路径结果一致。
 * @param targetSize 长边目标上限
 * @param capToTarget true（原图导出）：采样结果保证不超过 targetSize，防大图 OOM；
 *                    false（预览）：取保持长边 ≥ targetSize 的最大 2 的幂，画质优先
 */
suspend fun loadBitmapFromUri(
    context: Context,
    uri: Uri,
    targetSize: Int = PREVIEW_TARGET_SIZE,
    capToTarget: Boolean = false
): Bitmap? = withContext(Dispatchers.IO) {
    loadBitmapFromUriBlocking(context, uri, targetSize, capToTarget)
}

/**
 * 阻塞版解码：调用方自己保证已经在 IO 线程上
 * 拼图导出要一格一局地「解码 → 落笔 → 回收」，在 createCollage 的逐格回调里没法再挂起，所以单独开这条同步入口
 * @param maxBytes 单张位图的字节预算，估算超出就继续加倍采样率；预算内解不出来或内存不足时返回 null，由调用方兜底
 */
fun loadBitmapFromUriBlocking(
    context: Context,
    uri: Uri,
    targetSize: Int = PREVIEW_TARGET_SIZE,
    capToTarget: Boolean = false,
    maxBytes: Long = Long.MAX_VALUE
): Bitmap? = try {
    decodeWithImageDecoder(context, uri, targetSize, capToTarget, maxBytes)
        ?: decodeWithBitmapFactory(context, uri, targetSize, capToTarget, maxBytes)
} catch (e: OutOfMemoryError) {
    // 超大源图即使按预算加倍采样仍可能撑不住，此时放弃这张的高清解码，让调用方退回已在手上的预览位图
    Log.w("ImageLoader", "解码位图内存不足", e)
    null
}

/** ARGB_8888 每像素字节数，用于估算解出来的位图要吃多少内存 */
private const val BYTES_PER_PIXEL = 4L

/** 按 2 的幂逐次加倍采样率，直到估算位图落进预算；采样率不会超过长边本身，所以最坏也只是解出一两个像素 */
private fun fitSampleToBudget(longSide: Int, shortSide: Int, sample: Int, maxBytes: Long): Int {
    var s = sample                                              // 当前采样率
    while (longSide / s * (shortSide / s).toLong() * BYTES_PER_PIXEL > maxBytes && s < longSide) s *= 2  // 超预算就再粗一档
    return s
}

/** ImageDecoder 路径：软件分配 + 解码前按长边设置 2 的幂采样率，方向在生成位图时自动纠正 */
private fun decodeWithImageDecoder(context: Context, uri: Uri, targetSize: Int, capToTarget: Boolean, maxBytes: Long = Long.MAX_VALUE): Bitmap? = try {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        // 关键：项目渲染管线用软件 Canvas 离屏合成，硬件位图无法 drawBitmap 进软件 Canvas，
        // 也不允许 recycle()，必须显式回退为软件内存位图（ImageDecoder 新设备默认 HARDWARE）
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
        val side = max(info.size.width, info.size.height)
        val other = min(info.size.width, info.size.height)      // 短边，只用来估内存，与方向无关
        val sample = fitSampleToBudget(side, other, powerOfTwoSample(side, targetSize, capToTarget), maxBytes)
        if (sample > 1) decoder.setTargetSampleSize(sample)
    }
    // HDR/广色域图片软件解码可能产出 RGBA_F16，转回 8888：
    // 与原 BitmapFactory 管线行为一致，且内存减半
    if (decoded.config == Bitmap.Config.RGBA_F16) {
        val converted = decoded.copy(Bitmap.Config.ARGB_8888, false)
        decoded.recycle()
        converted
    } else {
        decoded
    }
} catch (e: Exception) {
    null  // 解码失败（如流损坏）时回退 BitmapFactory 路径
}

/** BitmapFactory 兜底路径：保持原有两次解码（先探边界再采样）的流程 */
private fun decodeWithBitmapFactory(context: Context, uri: Uri, targetSize: Int, capToTarget: Boolean, maxBytes: Long = Long.MAX_VALUE): Bitmap? = try {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)
    }

    val side = max(opts.outHeight, opts.outWidth)               // 编码长边
    val other = min(opts.outHeight, opts.outWidth)              // 编码短边，只用来估内存
    val sample = fitSampleToBudget(side, other, powerOfTwoSample(side, targetSize, capToTarget), maxBytes)
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, decodeOpts)
    }
} catch (e: Exception) {
    Log.w("ImageLoader", "BitmapFactory 兜底解码失败", e)
    null
}

/**
 * 按长边计算 2 的幂采样率：
 * capToTarget=false：长边不超过 targetSize 返回 1，否则取满足 长边/采样 ≥ targetSize 的最大 2 的幂（结果在 [target, 2×target)）
 * capToTarget=true：取满足 长边/采样 ≤ targetSize 的最小 2 的幂（结果保证 ≤ target，避免超大图撑爆内存）
 */
private fun powerOfTwoSample(longSide: Int, targetSize: Int, capToTarget: Boolean): Int {
    if (capToTarget) {
        var sample = 1
        while (longSide / sample > targetSize) sample *= 2
        return sample
    }
    if (longSide <= targetSize) return 1
    var sample = 1
    while (longSide / (sample * 2) >= targetSize) sample *= 2
    return sample
}
