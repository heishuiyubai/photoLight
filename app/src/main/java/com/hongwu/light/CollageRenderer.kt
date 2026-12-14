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
import kotlin.math.max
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

/**
 * 色带占画幅高的上限：文案极长或字号放到最大（160%）时也容得下水印行，
 * 否则文字会顶出水印带压到格子上；取此上限后格子仍占一多半画幅，不至于太扁
 */
private const val BAND_MAX = 0.42f

/** 主图栏占格子区宽度的比例，剩下的给右侧两张辅图 */
private const val SLOT_MAIN_SHARE = 0.64f

/** 单格画面的最大放大倍数：再大预览位图（长边 1024）会明显发虚 */
const val COLLAGE_MAX_ZOOM = 4f

/** 单格画面的最小倍数：小于 1 时画面整体缩到格子内部，四周露出底板 */
const val COLLAGE_MIN_ZOOM = 0.5f

/** 画面中心相对格子宽（或高）的下界：-0.5 表示整张画面刚好完全拖出左（上）边界 */
private const val PAN_LIMIT_MIN = -0.5f

/** 画面中心相对格子宽（或高）的上界：1.5 表示整张画面刚好完全拖出右（下）边界 */
private const val PAN_LIMIT_MAX = 1.5f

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
 * zoom/pan 全部相对格子归一化，与位图分辨率无关，所以 1024 预览和 2048 导出的画面位置大小完全一致
 * 移动不锁在格子内：画面按自身比例摆放，既能拖出格子也能缩得比格子小，露出来的部分就是底板颜色
 * @param zoom 画面相对"刚好铺满格子"那档尺寸的倍数，1 为铺满，小于 1 四周开始露底板
 * @param panX 画面中心在格子宽度上的位置，0.5 居中，可拖到 0..1 之外直到整张图移出格子
 * @param panY 画面中心在格子高度上的位置，0.5 居中，可拖到 0..1 之外直到整张图移出格子
 */
data class CollagePhoto(
    val slot: Int,
    val uri: Uri,
    val bitmap: Bitmap,
    val zoom: Float = 1f,
    val panX: Float = 0.5f,
    val panY: Float = 0.5f
) {
    /** 捏合缩放：倍数连乘并夹在 [COLLAGE_MIN_ZOOM, COLLAGE_MAX_ZOOM]，缩放下界允许画面整体小于格子 */
    fun zoomedBy(factor: Float): CollagePhoto = copy(
        zoom = (zoom * factor).coerceIn(COLLAGE_MIN_ZOOM, COLLAGE_MAX_ZOOM)
    )

    /**
     * 自由平移画面：与手指位移 1:1 跟手，不限制在格子内
     * @param dxFrac 手指水平位移占画幅宽的比例（向右为正，画面同向移动）
     * @param dyFrac 手指垂直位移占画幅高的比例（向下为正，画面同向移动）
     * @param layout 当前版式，决定格子的实际尺寸
     * @param band 当前水印带占画幅高的比例，决定格子的实际高度
     */
    fun pannedBy(dxFrac: Float, dyFrac: Float, layout: CollageLayout, band: Float): CollagePhoto {
        val rect = collageSlotRect(layout, slot, band)      // 该格的归一化矩形
        return copy(
            // 位移换算成占格子宽度的比例后直接累加到中心点，所以拖动速度与手指完全一致
            panX = (panX + dxFrac / rect.w).coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX),
            panY = (panY + dyFrac / rect.h).coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)
        )
    }

    /** 还原该格的画面：回到居中铺满格子 */
    fun resetCrop(): CollagePhoto = copy(zoom = 1f, panX = 0.5f, panY = 0.5f)
}

/**
 * 拼图绘制水印所需的全套参数：文本行、文案行、是否统一风格、已导入字体
 * @param band 底部水印带占画幅高的比例，由实际文字量出来，格子区高度随它伸缩
 * @param style 用户可调的水印样式（字号倍数与墨色）；墨色为 null 时用底板配套墨色
 */
data class CollageWatermark(
    val lines: List<String>,
    val caption: CaptionLine?,
    val unify: Boolean,
    val typeface: Typeface?,
    val band: Float = 0f,
    val style: WatermarkStyle = WatermarkStyle()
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
    val used = measureStackedWatermarkHeight(H, watermark.lines, watermark.caption, watermark.unify, watermark.typeface, shortSide, watermark.style)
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
 * 算出画面按自身比例刚好铺满格子时的绘制矩形（cover 基准）
 * 宽图按等高取满格高、高图按等宽取满格宽，另一个方向必然溢出，溢出部分由格子的裁切区剪掉
 * @return 铺满格子时的绘制矩形（画布像素，居中于格子）；位图或格子尺寸异常时返回 null
 */
private fun coverDstRect(bmp: Bitmap, cell: RectF): RectF? {
    if (bmp.isRecycled || bmp.width == 0 || bmp.height == 0) return null  // 已回收或空位图
    if (cell.width() <= 0f || cell.height() <= 0f) return null            // 零尺寸格子
    val scale = max(cell.width() / bmp.width, cell.height() / bmp.height) // 两个方向都盖住格子的那档缩放
    val dstW = bmp.width * scale                                          // 画面绘制宽
    val dstH = bmp.height * scale                                         // 画面绘制高
    return RectF(
        cell.centerX() - dstW / 2f, cell.centerY() - dstH / 2f,
        cell.centerX() + dstW / 2f, cell.centerY() + dstH / 2f
    )
}

/**
 * 按缩放与平移算出画面最终的绘制矩形与整图采样区
 * zoom 只改画面大小（以画面中心为锚点），pan 只改中心位置，两者都不裁图，所以任何时候拖得动
 * @return 源矩形（整张位图）与目标矩形；尺寸异常时返回 null 表示这格不画
 */
private fun collagePlacement(photo: CollagePhoto, cell: RectF): Pair<Rect, RectF>? {
    val base = coverDstRect(photo.bitmap, cell) ?: return null            // 刚好铺满格子时的绘制矩形
    val zoom = photo.zoom.coerceIn(COLLAGE_MIN_ZOOM, COLLAGE_MAX_ZOOM)    // 兜住越界的倍数
    val dstW = base.width() * zoom                                        // 实际绘制宽
    val dstH = base.height() * zoom                                       // 实际绘制高
    // panX/panY 是画面中心相对格子宽高的大小，0.5 居中；超出 [0,1] 即把画面拖出格子、露出底板
    val centerX = cell.left + (photo.panX.coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)) * cell.width()
    val centerY = cell.top + (photo.panY.coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)) * cell.height()
    val dst = RectF(centerX - dstW / 2f, centerY - dstH / 2f, centerX + dstW / 2f, centerY + dstH / 2f)
    return Rect(0, 0, photo.bitmap.width, photo.bitmap.height) to dst      // 采样整张图，不按格子比例裁
}

/**
 * 绘制拼图：底板铺色 → 各格画面按自身比例自由缩放平移（超出格子部分裁掉，拖出格子露出底板） → 选中格虚线框 → 底部水印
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
        val cell = collageSlotRect(layout, photo.slot, watermark.band).toPixelRect(w, h)  // 该槽位的像素矩形
        val placement = collagePlacement(photo, cell) ?: return@forEach  // 整图采样区 + 缩放平移后的绘制矩形
        canvas.save()                                        // 画面允许拖出格子，绘制前必须先框住这一格
        canvas.clipRect(cell)                                // 溢出部分剪掉，绝不压到隔壁格子或水印带
        canvas.drawBitmap(photo.bitmap, placement.first, placement.second, paint)  // 按原图比例摆放
        canvas.restore()
        if (photo.slot == selectedSlot) {                         // 仅界面需要选中提示
            frame.color = selectionColor
            canvas.drawRect(
                cell.left + inset, cell.top + inset,
                cell.right - inset, cell.bottom - inset, frame
            )
        }
    }

    // 水印落在底部色带里，不压照片
    if (watermark.lines.isNotEmpty()) {
        drawStackedWatermark(
            canvas, W, H, watermark.lines, watermark.caption,
            watermark.unify, watermark.typeface, inkColor = plate.ink, shadowColor = plate.shadow, watermark = watermark.style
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
