package com.hongwu.light

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import kotlin.math.min
import kotlin.math.roundToInt

/** 拼图最多同时摆放的图片张数（四宫格档），也是多选相册一次能选的上限 */
const val COLLAGE_MAX_PHOTOS = 4

/** 拼图预览位的长边上限：固定槽位不需要逐帧重算，1024 足够清晰又省内存 */
const val COLLAGE_PREVIEW_LONG_SIDE = 1024

/** 拼图导出画布的长边像素：2048 足够社交分享与常规打印，再大解码内存明显上升 */
const val COLLAGE_EXPORT_LONG_SIDE = 2048

/** 画布四周留白（相对画幅宽或高的比例） */
private const val SLOT_MARGIN = 0.045f

/** 格子之间的间距 */
private const val SLOT_GAP = 0.022f

/**
 * 水印带与照片之间的呼吸间距（占画幅短边的比例）
 * 色带高度本身按真实文本与字体度量量出来，这里只补一点点的留白
 */
private const val BAND_BREATH_RATIO = 0.016f

/** 色带占画幅高的下限：文字为空时也留一点底部收口 */
private const val BAND_MIN = 0.06f

/** 色带占画幅高的上限：文案极长时也不至于把照片压得太扁 */
private const val BAND_MAX = 0.34f

/** 主图栏占格子区宽度的比例，剩下的给右侧两张辅图 */
private const val SLOT_MAIN_SHARE = 0.64f

/** 单格裁切窗口的最大放大倍数：再大预览位图（长边 1024）会明显发虚 */
const val COLLAGE_MAX_ZOOM = 4f

/**
 * 拼图版式：槽位数量与格子的摆法
 * THREE 是左侧一整条主图 + 右侧两张辅图；GRID 是等分的 2×2 四宫格
 * 两种版式的 0 号格都提供水印文本（读它的 EXIF）
 */
enum class CollageLayout(val label: String, val slotCount: Int) {
    THREE("1主2辅", 3),    // 三格：0 主图、1 辅图上、2 辅图下
    GRID("四宫格", 4)      // 四格：0 左上、1 右上、2 左下、3 右下
}

/** 拼图画幅比例：导出与预览都按长边像素换算 */
enum class CollageRatio(val label: String, val wRatio: Float, val hRatio: Float) {
    SQUARE("1:1", 1f, 1f),        // 正方形
    PORTRAIT("3:4", 3f, 4f),      // 竖幅 3:4
    LANDSCAPE("4:3", 4f, 3f),     // 横幅 4:3
    TALL("9:16", 9f, 16f)         // 手机竖屏 9:16
}

/**
 * 拼图底板：底色与配套的水印墨色
 * 浅色底用深色字且不投影，深色底用白字配柔和投影
 */
enum class CollagePlate(val label: String, val color: Int, val ink: Int, val shadow: Int) {
    WHITE("白", Color.WHITE, Color.argb(210, 45, 45, 45), Color.TRANSPARENT),
    CREAM("米", Color.rgb(243, 237, 228), Color.argb(210, 70, 58, 44), Color.TRANSPARENT),
    INK("墨", Color.rgb(28, 30, 34), Color.argb(235, 255, 255, 255), Color.argb(90, 0, 0, 0)),
    SLATE("灰", Color.rgb(92, 99, 110), Color.argb(235, 255, 255, 255), Color.argb(90, 0, 0, 0))
}

/** 归一化槽位矩形：四个值都是相对画幅宽高的比例，预览与导出共用同一份数值 */
data class CollageSlotRect(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * 槽位与已解码位图的配对：界面绘制与导出都直接用这份数据
 * zoom/pan 全部相对格子归一化，与位图分辨率无关，所以 1024 预览和 2048 导出裁到同一块画面
 * @param zoom 裁切窗口相对铺满格子的基准窗再放大的倍数，1 表示刚好铺满不放大
 * @param panX 裁切窗口在基准窗水平行程上的位置，0 贴左、0.5 居中、1 贴右
 * @param panY 裁切窗口在基准窗垂直行程上的位置，0 贴上、0.5 居中、1 贴下
 */
data class CollagePhoto(
    val slot: Int,
    val uri: Uri,
    val bitmap: Bitmap,
    val zoom: Float = 1f,
    val panX: Float = 0.5f,
    val panY: Float = 0.5f
) {
    /** 捏合缩放：倍数连乘并夹在 [1, COLLAGE_MAX_ZOOM]，缩回 1 时平移自动失效 */
    fun zoomedBy(factor: Float): CollagePhoto = copy(
        zoom = (zoom * factor).coerceIn(1f, COLLAGE_MAX_ZOOM)
    )

    /**
     * 平移裁切窗口
     * @param dxFrac 手指水平位移占画幅宽的比例（向右为正）
     * @param dyFrac 手指垂直位移占画幅高的比例（向下为正）
     * @param layout 当前版式，决定格子的实际尺寸
     * @param band 当前水印带占画幅高的比例，决定格子的实际高度
     */
    fun pannedBy(dxFrac: Float, dyFrac: Float, layout: CollageLayout, band: Float): CollagePhoto {
        val travel = 1f - 1f / zoom                        // 窗口可移动的行程占基准窗的比例
        if (travel <= 0.001f) return this                   // 未放大时没有移动余地
        val rect = collageSlotRect(layout, slot, band)      // 该格的归一化矩形
        return copy(
            panX = (panX - dxFrac / (rect.w * travel)).coerceIn(0f, 1f),  // 画面跟手向右，窗口就向左
            panY = (panY - dyFrac / (rect.h * travel)).coerceIn(0f, 1f)
        )
    }

    /** 还原该格的裁切窗口到居中铺满 */
    fun resetCrop(): CollagePhoto = copy(zoom = 1f, panX = 0.5f, panY = 0.5f)
}

/**
 * 拼图绘制水印所需的全套参数：文本行、文案行、是否统一风格、已导入字体
 * @param band 底部水印带占画幅高的比例，由实际文字量出来，格子区高度随它伸缩
 */
data class CollageWatermark(
    val lines: List<String>,
    val caption: CaptionLine?,
    val unify: Boolean,
    val typeface: Typeface?,
    val band: Float = 0f
)

/** 按画幅比例换算画布尺寸：长边固定，短边按比例取整 */
fun collageCanvasSize(ratio: CollageRatio, longSide: Int): Pair<Int, Int> =
    if (ratio.wRatio >= ratio.hRatio) {
        longSide to (longSide * ratio.hRatio / ratio.wRatio).roundToInt()  // 横向或正方形
    } else {
        (longSide * ratio.wRatio / ratio.hRatio).roundToInt() to longSide  // 纵向
    }

/**
 * 量出水印带应该占画幅高的比例：按真实文本、字号倍数与字体度量算高度，再加一点呼吸间距
 * 统一用导出尺寸量，预览与导出得到同一个比例，版式因此完全一致
 * @param ratio 画幅比例
 * @param watermark 已经准备好的水印参数（文本行、文案格式、统一风格、导入字体）
 */
fun collageWatermarkBand(ratio: CollageRatio, watermark: CollageWatermark): Float {
    val (W, H) = collageCanvasSize(ratio, COLLAGE_EXPORT_LONG_SIDE)   // 以导出尺寸为量取基准
    val shortSide = min(W.toFloat(), H.toFloat())                     // 水印字号按短边换算
    val used = measureStackedWatermarkHeight(H, watermark.lines, watermark.caption, watermark.unify, watermark.typeface, shortSide)
    if (used <= 0f) return BAND_MIN                                   // 没有文字时只留最小底部收口
    val band = (used + shortSide * BAND_BREATH_RATIO) / H             // 文字高度加呼吸间距，换算成占画幅高
    return band.coerceIn(BAND_MIN, BAND_MAX)
}

/**
 * 固定槽位布局：所有格子都由版式与水印带比例推出，位置完全确定
 * 全局只有这一处计算格子位置，所以照片、选中框、命中检测、导出必然完全重合
 * @param layout 版式（三格 / 四宫格）
 * @param slot 槽位序号：三格为 0 主图、1 辅图上、2 辅图下；四宫格按左上、右上、左下、右下排列
 * @param band 水印带占画幅高的比例（见 collageWatermarkBand）
 */
fun collageSlotRect(layout: CollageLayout, slot: Int, band: Float): CollageSlotRect {
    val areaW = 1f - SLOT_MARGIN * 2f                          // 格子区总宽
    val areaH = (1f - SLOT_MARGIN * 2f - band).coerceAtLeast(0.2f)  // 格子区总高（扣掉底部水印带，留最小可用高度）
    if (layout == CollageLayout.GRID) {                        // 四宫格：横竖各两列，等分且只隔一道缝
        val cellW = (areaW - SLOT_GAP) * 0.5f                  // 单格宽
        val cellH = (areaH - SLOT_GAP) * 0.5f                  // 单格高
        val col = slot % 2                                     // 列号：0 左、1 右
        val row = slot / 2                                     // 行号：0 上、1 下
        return CollageSlotRect(
            SLOT_MARGIN + col * (cellW + SLOT_GAP),
            SLOT_MARGIN + row * (cellH + SLOT_GAP),
            cellW,
            cellH
        )
    }
    val mainW = (areaW - SLOT_GAP) * SLOT_MAIN_SHARE           // 主图栏宽
    val auxW = areaW - SLOT_GAP - mainW                        // 辅图栏宽
    val auxH = (areaH - SLOT_GAP) * 0.5f                       // 辅图单格高（两格加一个间距正好占满区高）
    val auxX = SLOT_MARGIN + mainW + SLOT_GAP                  // 辅图栏左边界
    return when (slot) {
        0 -> CollageSlotRect(SLOT_MARGIN, SLOT_MARGIN, mainW, areaH)                    // 主图
        1 -> CollageSlotRect(auxX, SLOT_MARGIN, auxW, auxH)                             // 辅图（上）
        // 辅图（下）：高度与上格相同，底边才能和主图底边严格齐平（区域高 = auxH*2 + 中间间距）
        else -> CollageSlotRect(auxX, SLOT_MARGIN + auxH + SLOT_GAP, auxW, auxH)
    }
}

/** 把归一化槽位换算成画布像素矩形 */
fun CollageSlotRect.toPixelRect(W: Float, H: Float): RectF =
    RectF(x * W, y * H, (x + w) * W, (y + h) * H)  // 横纵各按自己的轴向缩放

/**
 * 算出铺满格子且不拉伸变形的最小裁切窗（cover 基准窗）
 * 源图更宽就取满高左右裁，更高就取满宽上下裁
 * @return 基准窗的像素矩形；位图或格子尺寸异常时返回 null
 */
private fun coverRect(bmp: Bitmap, dstW: Float, dstH: Float): Rect? {
    if (bmp.isRecycled || bmp.width == 0 || bmp.height == 0) return null  // 已回收或空位图
    if (dstW <= 0f || dstH <= 0f) return null                             // 零尺寸格子
    val dstRatio = dstW / dstH                                            // 目标宽高比
    val srcRatio = bmp.width.toFloat() / bmp.height                       // 源图宽高比
    return if (srcRatio > dstRatio) {                                     // 源图更宽：左右各裁一点
        val sw = (bmp.height * dstRatio).roundToInt().coerceIn(1, bmp.width)
        Rect((bmp.width - sw) / 2, 0, (bmp.width + sw) / 2, bmp.height)
    } else {                                                              // 源图更高：上下各裁一点
        val sh = (bmp.width / dstRatio).roundToInt().coerceIn(1, bmp.height)
        Rect(0, (bmp.height - sh) / 2, bmp.width, (bmp.height + sh) / 2)
    }
}

/**
 * 按缩放与平移算出最终源矩形：先在基准窗内缩小窗口（放大画面），再沿可移动行程滑动
 * zoom 为 1 时窗口就等于基准窗，平移参数自然失效
 * @return 实际采样用的源矩形；尺寸异常时返回 null 表示这格不画
 */
private fun cropSource(photo: CollagePhoto, dstW: Float, dstH: Float): Rect? {
    val base = coverRect(photo.bitmap, dstW, dstH) ?: return null         // 铺满格子的基准窗
    val zoom = photo.zoom.coerceIn(1f, COLLAGE_MAX_ZOOM)                  // 兜住越界的倍数
    if (zoom <= 1.001f) return base                                       // 未放大即用基准窗
    val winW = (base.width() / zoom).roundToInt().coerceIn(1, base.width())   // 窗口宽（源像素）
    val winH = (base.height() / zoom).roundToInt().coerceIn(1, base.height()) // 窗口高（源像素）
    // 窗口左上角在基准窗剩余行程内按 pan 定位；夹在 [base.left, base.right - winW] 保证窗口不越界
    val left = (base.left + (base.width() - winW) * photo.panX.coerceIn(0f, 1f)).roundToInt()
        .coerceIn(base.left, base.right - winW)
    val top = (base.top + (base.height() - winH) * photo.panY.coerceIn(0f, 1f)).roundToInt()
        .coerceIn(base.top, base.bottom - winH)
    return Rect(left, top, left + winW, top + winH)
}

/**
 * 绘制拼图：底板铺色 → 三格照片按各自缩放平移裁切铺满 → 选中格虚线框 → 底部水印
 * 预览（Compose 原生画布）与导出（位图画布）共用，画布尺寸由调用方显式传入
 * @param W 画布宽度像素（预览传 DrawScope 宽度，导出传位图宽度）
 * @param H 画布高度像素
 * @param photos 槽位与位图的配对列表
 * @param layout 版式（三格 / 四宫格）
 * @param plate 底板与墨色
 * @param selectedSlot 需要显示选中框的槽位，null 表示不画（导出时传 null）
 * @param selectionColor 选中框颜色
 * @param watermark 水印参数（文本行、文案格式、统一风格、导入字体）与色带比例 band
 */
fun drawCollage(
    canvas: Canvas,
    W: Int,
    H: Int,
    photos: List<CollagePhoto>,
    layout: CollageLayout,
    plate: CollagePlate,
    selectedSlot: Int?,
    selectionColor: Int,
    watermark: CollageWatermark
) {
    val w = W.toFloat()                                     // 画布宽度
    val h = H.toFloat()                                     // 画布高度
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)  // 照片画笔：双线性过滤防锯齿
    paint.color = plate.color                               // 底板颜色
    canvas.drawRect(0f, 0f, w, h, paint)                    // 铺底板

    val stroke = (w / 300f).coerceIn(2f, 9f)                // 选中框线宽随画幅等比变化，预览与导出粗细一致
    val inset = stroke / 2f                                 // 描边中心线内缩半个线宽，正好压在格子轮廓上
    val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE                          // 只描边不填充
        strokeWidth = stroke
        pathEffect = DashPathEffect(floatArrayOf(stroke * 3f, stroke * 2f), 0f)  // 虚线节奏
    }

    photos.forEach { photo ->
        // 格子矩形按量出的色带比例计算：文字少照片就大，文字多照片自动让位
        val rect = collageSlotRect(layout, photo.slot, watermark.band).toPixelRect(w, h)  // 该槽位的像素矩形
        val src = cropSource(photo, rect.width(), rect.height()) ?: return@forEach  // 缩放平移后的采样窗
        canvas.drawBitmap(photo.bitmap, src, rect, paint)         // 铺满格子
        if (photo.slot == selectedSlot) {                         // 仅界面需要选中提示
            frame.color = selectionColor
            canvas.drawRect(
                rect.left + inset, rect.top + inset,
                rect.right - inset, rect.bottom - inset, frame
            )
        }
    }

    // 水印落在底部色带里，不压照片
    if (watermark.lines.isNotEmpty()) {
        drawStackedWatermark(
            canvas, W, H, watermark.lines, watermark.caption,
            watermark.unify, watermark.typeface, inkColor = plate.ink, shadowColor = plate.shadow
        )
    }
}

/**
 * 命中检测：触点落在哪个格子里就选中哪一格
 * @param filledSlots 已放入图片的槽位序号列表
 * @param layout 当前版式，必须与绘制同源，否则命中区会偏
 * @param band 当前水印带比例，必须与绘制同源，否则命中区会偏
 * @return 槽位序号，点在留白或水印带上返回 null
 */
fun hitTestCollage(px: Float, py: Float, W: Float, H: Float, filledSlots: List<Int>, layout: CollageLayout, band: Float): Int? {
    filledSlots.forEach { slot ->                                       // 只遍历已放图的格子
        val rect = collageSlotRect(layout, slot, band).toPixelRect(W, H)  // 该格子像素矩形
        if (px >= rect.left && px <= rect.right && py >= rect.top && py <= rect.bottom) return slot
    }
    return null
}

/**
 * 生成拼图导出图
 * @param ratio 画幅比例
 * @param longSide 导出画布长边像素
 * @return 合成好的位图，调用方负责回收
 */
fun createCollage(
    photos: List<CollagePhoto>,
    layout: CollageLayout,
    ratio: CollageRatio,
    plate: CollagePlate,
    watermark: CollageWatermark,
    longSide: Int = COLLAGE_EXPORT_LONG_SIDE
): Bitmap {
    val (W, H) = collageCanvasSize(ratio, longSide)                 // 导出画布尺寸
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888) // 底板为纯色，无需透明通道
    // selectedSlot 传 null：导出图不带选中框
    drawCollage(Canvas(result), W, H, photos, layout, plate, null, 0, watermark)
    return result
}
