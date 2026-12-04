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
    decodeWithImageDecoder(context, uri, targetSize, capToTarget) ?: decodeWithBitmapFactory(context, uri, targetSize, capToTarget)
}

/** ImageDecoder 路径：软件分配 + 解码前按长边设置 2 的幂采样率，方向在生成位图时自动纠正 */
private fun decodeWithImageDecoder(context: Context, uri: Uri, targetSize: Int, capToTarget: Boolean): Bitmap? = try {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        // 关键：项目渲染管线用软件 Canvas 离屏合成，硬件位图无法 drawBitmap 进软件 Canvas，
        // 也不允许 recycle()，必须显式回退为软件内存位图（ImageDecoder 新设备默认 HARDWARE）
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
        val side = max(info.size.width, info.size.height)
        val sample = powerOfTwoSample(side, targetSize, capToTarget)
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
private fun decodeWithBitmapFactory(context: Context, uri: Uri, targetSize: Int, capToTarget: Boolean): Bitmap? = try {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)
    }

    val sample = powerOfTwoSample(max(opts.outHeight, opts.outWidth), targetSize, capToTarget)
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
