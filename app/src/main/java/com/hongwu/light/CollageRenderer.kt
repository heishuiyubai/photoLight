package com.hongwu.light

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** 拼图最多同时摆放的图片张数（九宫格档），也是多选相册一次能选的上限 */
const val COLLAGE_MAX_PHOTOS = 9

/** 拼图预览位的长边上限：固定槽位不需要逐帧重算，1024 足够清晰又省内存 */
const val COLLAGE_PREVIEW_LONG_SIDE = 1024

/** 拼图导出画布的长边像素：2048 足够社交分享与常规打印，再大解码内存明显上升 */
const val COLLAGE_EXPORT_LONG_SIDE = 2048

/** 导出解码在"刚好够用"之上多留的一档倍数：解码采样率只能是 2 的幂，请求值给到两倍才能保证实解出来的边长不小于需求 */
private const val COLLAGE_EXPORT_SAMPLE_HEADROOM = 2f

/**
 * 单格解码请求长边的绝对上限：到这儿就能把 2400 万像素级别的源图按 1 倍整解出来，再大只是喂给下采样的浪费
 * 它有意高于最高一档画幅（4096）：画幅只管画布多大，格子被放大过就需要比画布更多的源像素，
 * 拿画幅去夹解码尺寸会把「请求 2 倍冗余」这条规则正好卡断，放大过的格子于是又退回发虚
 */
const val COLLAGE_EXPORT_DECODE_CEILING = 6144

/**
 * 单格允许解出来的最大字节数：给源图大到离谱（一亿像素级别）的照片兜底，超预算就再翻一倍采样率
 * 逐格「解码 → 落笔 → 回收」下同一时刻只有一张这么大的临时位图，峰值约是画幅加这一张
 * 64MB 已覆盖 6144 上限经 2 的幂采样后的绝大多数实际尺寸；旧值 128MB 很少用到，
 * 却把 4096 档的尾部峰值抬到约 220MB，超出多数设备单进程堆上限
 */
const val COLLAGE_EXPORT_DECODE_BYTES = 64L shl 20

/**
 * 算出导出时某一张图该解码到长边多少像素：按「这格在导出画幅里占多少像素 × 这格被放大了几倍」逐张算
 * 旧版按版式一刀切（九宫格统一 1365），放大过的那格用得上四倍细节却只拿到同样的量，保存出来就是个别格子发虚；
 * 改成逐张算之后没放大的格子比一刀切更省，放大过的格子才拿得到匹配自己倍率的细节
 * @param ratio 画幅比例，决定导出画布的宽高
 * @param band 当前水印带比例，必须与绘制同源，否则格子算大算小都会错
 * @param geometry 当前版面参数，边距决定格子的实际像素大小
 * @param longSide 本次导出的画布长边，档位越大格子越大、需要的源图也越大
 * @return 请求的解码长边上限，不低于预览尺寸，且不高于单格解码硬上限
 */
fun collageExportPhotoLongSide(
    photo: CollagePhoto,
    layout: CollageLayout,
    ratio: CollageRatio,
    band: Float,
    geometry: CollageGeometry,
    longSide: Int = COLLAGE_EXPORT_LONG_SIDE
): Int {
    // 预览图可能已被延迟回收（快速换图+立即保存的时序竞态）：读已回收位图的宽高会抛异常，先退回预览尺寸
    if (photo.bitmap.isRecycled) return COLLAGE_PREVIEW_LONG_SIDE
    val need = collageExportPhotoNeed(photo, layout, ratio, band, geometry, longSide)
    return (need * COLLAGE_EXPORT_SAMPLE_HEADROOM).roundToInt()
        .coerceIn(COLLAGE_PREVIEW_LONG_SIDE, COLLAGE_EXPORT_DECODE_CEILING)  // 不低于预览尺寸，也不越过单格硬上限
}

/**
 * 单格的原始细节需求（未乘 2 倍采样冗余）：格子像素 × 放大倍数按 cover 两轴合并。
 * 导出前用它判断预览图是否已经够用——低档位下需求与预览分辨率几乎相同，重解码收益≈0
 * @return 需要的源图长边像素；位图已回收或异常时返回 MAX_VALUE，强制走高清解码
 */
internal fun collageExportPhotoNeed(
    photo: CollagePhoto,
    layout: CollageLayout,
    ratio: CollageRatio,
    band: Float,
    geometry: CollageGeometry,
    longSide: Int = COLLAGE_EXPORT_LONG_SIDE
): Float {
    if (photo.bitmap.isRecycled) return Float.MAX_VALUE
    val (W, H) = collageCanvasSize(ratio, longSide)                      // 按本次导出画幅换算，与合成时同一份尺寸
    val cell = collageSlotRect(layout, photo.slot, band, geometry).toPixelRect(W.toFloat(), H.toFloat())  // 这格的像素矩形
    val zoom = photo.zoom.coerceIn(COLLAGE_MIN_ZOOM, COLLAGE_MAX_ZOOM)   // 画面放大几倍，就要多解几倍的细节
    val swapped = photo.rotation % 180 != 0                              // 转过 90/270：位图宽高在屏幕上互换
    val bmpW = if (swapped) photo.bitmap.height else photo.bitmap.width  // 屏幕朝向的位图宽
    val bmpH = if (swapped) photo.bitmap.width else photo.bitmap.height  // 屏幕朝向的位图高
    if (bmpW <= 0 || bmpH <= 0) return Float.MAX_VALUE                   // 位图异常时强制走高清解码
    val aspect = bmpW.toFloat() / bmpH.toFloat()                         // 屏幕朝向的宽高比
    // cover 是按两轴里更吃紧的那轴放大的，所以两轴都得留够源像素：
    // 解出的长边 D 需满足 D ≥ 格子宽×zoom（横图即 D 本身）且 D/宽高比 ≥ 格子高×zoom，合并成下面这条
    return max(1f, aspect) * max(cell.width() * zoom / aspect, cell.height() * zoom)
}

/** 默认画幅留白：格子区到画幅边的距离，按各自轴向的画幅长度取比例 */
const val COLLAGE_MARGIN_DEFAULT = 0.045f

/** 默认格子之间的间距 */
const val COLLAGE_GAP_DEFAULT = 0.022f

/** 边距的上界：再大格子就被挤得太小，拼图失去意义 */
const val COLLAGE_MARGIN_MAX = 0.12f

/** 圆角的下界与上界：0 为直角，0.5 在正方形格子上就是整圆，再大只会让相邻两边各画半圆 */
const val COLLAGE_CORNER_MIN = 0f
const val COLLAGE_CORNER_MAX = 0.5f

/** 格间缝相对画幅留白的固定比值，调边距时两种空隙同比例变化，版面节奏不会走样 */
private const val COLLAGE_GAP_TO_MARGIN = COLLAGE_GAP_DEFAULT / COLLAGE_MARGIN_DEFAULT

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

/** 角锚水印距所在区域边的留白（占区域短边的比例） */
private const val MARK_PAD_RATIO = 0.035f

/**
 * 压在照片上的水印默认墨色与投影
 * 照片亮暗不可控，白字垫柔和暗投影是最稳的一档；底板色推出来的墨色只适用于纯色带
 */
private val MARK_INK = Color.argb(235, 255, 255, 255)
private val MARK_SHADOW = Color.argb(110, 0, 0, 0)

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
 * THREE 是左侧一整条主图 + 右侧两张辅图；GRID 是等分 2×2；NINE 是等分 3×3
 * 等分版式只用 gridCols 描述列数（行数 = 格子数 ÷ 列数），0 表示不是等分网格
 * 三种版式的 0 号格都提供水印文本（读它的 EXIF）
 */
enum class CollageLayout(val label: String, val slotCount: Int, val gridCols: Int = 0) {
    THREE("1主2辅", 3),        // 三格：0 主图、1 辅图上、2 辅图下
    GRID("四宫格", 4, 2),      // 四格：0 左上、1 右上、2 左下、3 右下
    NINE("九宫格", 9, 3)       // 九格：按行优先编号，0 左上、8 右下
}

/** 拼图画幅比例：导出与预览都按长边像素换算 */
enum class CollageRatio(val label: String, val wRatio: Float, val hRatio: Float) {
    SQUARE("1:1", 1f, 1f),        // 正方形
    PORTRAIT("3:4", 3f, 4f),      // 竖幅 3:4
    LANDSCAPE("4:3", 4f, 3f),     // 横幅 4:3
    TALL("9:16", 9f, 16f)         // 手机竖屏 9:16
}

/**
 * 水印锚点：贴在哪一处
 * BAR 是画幅底部单独留一条纯色带、文字居中堆叠，只有整体水印能用它——
 * 单格又窄又小，通栏排布对它没有意义。选四角时文字直接压在画面上，不再给格子让位
 */
enum class MarkPos(val label: String) {
    BAR("信息栏"),            // 底部通栏色带（仅整体水印）
    TOP_LEFT("左上"),          // 区域左上角
    TOP_RIGHT("右上"),         // 区域右上角
    BOTTOM_LEFT("左下"),       // 区域左下角
    BOTTOM_RIGHT("右下")       // 区域右下角
}

/** 整体水印可选的锚点：信息栏 + 画幅四角 */
val COLLAGE_MARK_POSITIONS: List<MarkPos> = MarkPos.entries.toList()

/** 单图水印可选的锚点：格子四角（信息栏对它无意义，剔除） */
val COLLAGE_PHOTO_MARK_POSITIONS: List<MarkPos> = MarkPos.entries.filter { it != MarkPos.BAR }

/**
 * 拼图导出画幅档位：画布长边像素，界面按这个顺序排
 * 档位只决定"整张图有多少像素"，不决定单格锐不锐（那是源图细节 ÷ 格子像素×放大倍数 的事），
 * 所以放得越大只是文件越大、保存越慢；4096 时九宫格单格约 1180px，社交与小幅打印都够
 */
enum class CollageExportSide(val label: String, val longSide: Int) {
    STD("2048", 2048),        // 默认档，分享够用、保存最快
    HIGH("3072", 3072),       // 中间档
    MAX("4096", 4096)         // 最高档，正方形画布本身约 64MB（9:16 档约 37MB）
}

/** sRGB 单通道去伽马后的线性值（WCAG 相对亮度的算法） */
private fun srgbLinear(channel: Int): Float {
    val c = channel / 255f                                          // 归一化到 0..1
    return if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)  // 暗部线性段，其余走 2.4 次幂
}

/** 颜色的 sRGB 相对亮度，0 纯黑、1 纯白 */
private fun relLuminance(color: Int): Float =
    0.2126f * srgbLinear(Color.red(color)) +
        0.7152f * srgbLinear(Color.green(color)) +
        0.0722f * srgbLinear(Color.blue(color))

/** 两个颜色的 WCAG 对比度，1 为完全同色 */
private fun contrastRatio(a: Int, b: Int): Float {
    val la = relLuminance(a)                                        // 前色亮度
    val lb = relLuminance(b)                                        // 后色亮度
    val hi = max(la, lb)                                            // 亮的一档放分子
    val lo = min(la, lb)                                            // 暗的一档放分母
    return (hi + 0.05f) / (lo + 0.05f)
}

/** 半透明墨色实际压在底板上呈现的颜色：文字 alpha 不是 1，直接拿原色比对比度会算高 */
private fun blendOverInk(ink: Int, plate: Int): Int {
    val a = Color.alpha(ink) / 255f                                 // 墨色的覆盖率
    val rest = 1f - a                                               // 底板透出来的比例
    return Color.rgb(
        (Color.red(ink) * a + Color.red(plate) * rest).roundToInt(),
        (Color.green(ink) * a + Color.green(plate) * rest).roundToInt(),
        (Color.blue(ink) * a + Color.blue(plate) * rest).roundToInt()
    )
}

/**
 * 拼图底板：一个底色，外加由它推出来的水印默认墨色与投影
 * 颜色可以取自色板也可以自定义，配套字色不再逐档手工配：把深墨与白墨各自实际压色后的
 * 对比度算一遍，取更清楚的那档。用固定亮度线在黄绿一类的中间色上会选错（白字压中黄只剩 1.6:1），
 * 按对比度择优则保证水印永远读得出；投影只在选了白字时给，浅底加暗投影会把画面压脏
 * @param label 档位名，色板之外的自定义色统一记作"自定义"
 * @param color 底板颜色（不透明 ARGB）
 */
data class CollagePlate(val label: String, val color: Int) {
    /** 这一档走深墨还是白墨：谁和底板的对比度高就选谁。只依赖构造时的颜色，初始化算一次，预览每帧访问不再重算 6 次 pow */
    private val useDarkInk: Boolean =
        contrastRatio(blendOverInk(DARK_INK, color), color) >=
            contrastRatio(blendOverInk(WHITE_INK, color), color)

    /** 默认水印墨色；用户在设置里指定过墨色时由 WatermarkStyle.inkOr 覆盖掉这一档 */
    val ink: Int get() = if (useDarkInk) DARK_INK else WHITE_INK

    /** 默认投影色：深墨不投影，白字垫一点柔和暗投影托住 */
    val shadow: Int get() = if (useDarkInk) Color.TRANSPARENT else DARK_SHADOW

    companion object {
        /** 浅底用的深墨与深底用的白字，沿用原先手工调好的两档数值 */
        private val DARK_INK = Color.argb(210, 45, 45, 45)
        private val WHITE_INK = Color.argb(235, 255, 255, 255)

        /** 白字的柔和投影 */
        private val DARK_SHADOW = Color.argb(90, 0, 0, 0)

        /** 默认底板：纯白，与相框页白框的观感一致 */
        val DEFAULT = CollagePlate("白", Color.WHITE)
    }
}

/**
 * 拼图底板色板：前段中性色、中段浅色系（胶片感）、后段深色系与少量彩色点缀
 * 每档只给色值，水印墨色与投影由它和两档候选墨色的对比度自动择优（见 CollagePlate.ink），加一档不必再配一套字色
 */
val COLLAGE_PLATE_PALETTE: List<CollagePlate> = listOf(
    CollagePlate("白", Color.rgb(255, 255, 255)),      // 中性：纯白
    CollagePlate("浅灰", Color.rgb(228, 228, 226)),     // 中性：偏亮的灰
    CollagePlate("暖灰", Color.rgb(185, 175, 162)),     // 中性：带暖的灰褐
    CollagePlate("石墨", Color.rgb(58, 63, 69)),        // 中性：深蓝灰
    CollagePlate("墨", Color.rgb(28, 30, 34)),          // 中性：近黑（原「墨」档）
    CollagePlate("米", Color.rgb(243, 237, 228)),       // 浅色：暖米（原「米」档）
    CollagePlate("杏", Color.rgb(247, 227, 203)),       // 浅色：偏橙的奶油
    CollagePlate("蜜", Color.rgb(235, 217, 167)),       // 浅色：淡黄
    CollagePlate("粉", Color.rgb(244, 217, 220)),       // 浅色：淡玫瑰
    CollagePlate("雾蓝", Color.rgb(220, 230, 238)),     // 浅色：冷调淡蓝
    CollagePlate("豆青", Color.rgb(223, 232, 220)),     // 浅色：冷调淡绿
    CollagePlate("蓝灰", Color.rgb(110, 123, 139)),     // 深色：灰蓝（原「灰」档更偏冷的一版）
    CollagePlate("青", Color.rgb(60, 122, 126)),        // 彩色：低饱和青
    CollagePlate("墨绿", Color.rgb(47, 76, 64)),        // 彩色：深沉绿
    CollagePlate("藏蓝", Color.rgb(34, 52, 91)),        // 彩色：深蓝
    CollagePlate("紫", Color.rgb(91, 75, 117)),         // 彩色：灰紫
    CollagePlate("酒红", Color.rgb(110, 43, 52)),       // 彩色：暗红
    CollagePlate("砖橙", Color.rgb(193, 102, 59)),      // 彩色：陶土橙
    CollagePlate("芥黄", Color.rgb(201, 162, 39)),      // 彩色：中调黄，白字压不住所以自动走深墨
    CollagePlate("黑", Color.rgb(14, 15, 17))           // 中性：最深档
)

/** 色板之外由 HSV 滑杆调出来的底板色都记作这一档 */
const val COLLAGE_PLATE_CUSTOM_LABEL = "自定义"

/**
 * 由 HSV 三通道合成不透明的底板色
 * @param hue 色相 0~360
 * @param sat 饱和度 0~1
 * @param value 明度 0~1
 */
fun collagePlateColor(hue: Float, sat: Float, value: Float): Int = Color.HSVToColor(
    // 色相由滑杆区间保证，饱和与明度再兜一次，避免异常值让 HSVToColor 抛错
    floatArrayOf(hue, sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
)

/** 拆出一个颜色的 HSV 三分量，供三个滑杆显示当前位置 */
fun collageColorToHsv(color: Int): FloatArray =
    FloatArray(3).also { Color.colorToHSV(color, it) }  // 返回 [色相, 饱和度, 明度]

/**
 * 拼图版面参数：留白与圆角，全部用比例表达，预览与导出共用同一份数值
 * 格间间距不单列，始终跟着边距同比缩放，所以一个"边距"就能把整张版面收紧或放松
 * @param margin 画幅四周留白占该轴画幅长度的比例，0 表示照片顶到画幅边、缝也合上
 * @param corner 格子圆角半径占格子短边的比例，0 为直角
 */
data class CollageGeometry(
    val margin: Float = COLLAGE_MARGIN_DEFAULT,
    val corner: Float = COLLAGE_CORNER_MIN
) {
    /** 格子之间的间距：与外留白保持固定比例 */
    val gap: Float get() = margin * COLLAGE_GAP_TO_MARGIN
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
 * @param rotation 画面自身顺时针旋转的角度，只取 0/90/180/270；旋转始终绕画面中心，铺满格子的比例会跟着重算
 * @param info 这张图自己的 EXIF，供单图水印按格取文案（与整体水印只用主图 EXIF 互不干扰）
 * @param markText 该格水印文本的覆写内容：null 用自动 EXIF 行，空串表示这格不印，其余值为要印的单行文本
 */
data class CollagePhoto(
    val slot: Int,
    val uri: Uri,
    val bitmap: Bitmap,
    val zoom: Float = 1f,
    val panX: Float = 0.5f,
    val panY: Float = 0.5f,
    val rotation: Int = 0,
    val info: ShotInfo = ShotInfo(),
    val markText: String? = null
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
     * @param geometry 当前版面参数，边距变了格子尺寸就跟着变
     */
    fun pannedBy(
        dxFrac: Float, dyFrac: Float, layout: CollageLayout, band: Float, geometry: CollageGeometry
    ): CollagePhoto {
        val rect = collageSlotRect(layout, slot, band, geometry)  // 该格的归一化矩形
        return copy(
            // 位移换算成占格子宽度的比例后直接累加到中心点，所以拖动速度与手指完全一致
            panX = (panX + dxFrac / rect.w).coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX),
            panY = (panY + dyFrac / rect.h).coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)
        )
    }

    /** 顺时针旋转画面：每次累加并归一到 0/90/180/270，转满一圈回到原状 */
    fun rotatedBy(deg: Int): CollagePhoto = copy(rotation = ((rotation + deg) % 360 + 360) % 360)

    /** 还原该格的画面：回到居中铺满格子，旋转一并归零 */
    fun resetCrop(): CollagePhoto = copy(zoom = 1f, panX = 0.5f, panY = 0.5f, rotation = 0)
}

/**
 * 某一格自己的水印内容
 * @param lines 自动行（该格 EXIF 拼出来的）或用户覆写的单行；空列表表示这格不印
 * @param caption 该格的日期文案行（含字体格式），覆写文本时为 null
 */
data class PhotoMark(
    val lines: List<String> = emptyList(),
    val caption: CaptionLine? = null
)

/**
 * 拼图绘制水印所需的全套参数：两层水印各一份样式，叠在同一张画布上
 * 整体水印走 lines/caption/style/position（默认底部信息栏，也可选画幅四角）；
 * 单图水印走 photoMarks/photoStyle/photoPosition，按槽位取用，开关关掉就整层不画
 * @param band 底部水印带占画幅高的比例，由实际文字量出来，格子区高度随它伸缩；角锚水印为 0
 * @param style 整体水印的可调样式（字号倍数与墨色）；墨色为 null 时用底板配套墨色
 * @param position 整体水印的锚点
 * @param photoEnabled 单图水印层的总开关
 * @param photoPosition 单图水印在所有格子里统一贴哪一角
 * @param photoStyle 单图水印的可调样式，与整体水印各调各的
 * @param photoMarks 槽位序号到该格水印内容的映射
 */
data class CollageWatermark(
    val lines: List<String>,
    val caption: CaptionLine?,
    val unify: Boolean,
    val typeface: Typeface?,
    val band: Float = 0f,
    val style: WatermarkStyle = WatermarkStyle(),
    val position: MarkPos = MarkPos.BAR,
    val photoEnabled: Boolean = false,
    val photoPosition: MarkPos = MarkPos.BOTTOM_LEFT,
    val photoStyle: WatermarkStyle = WatermarkStyle(),
    val photoMarks: Map<Int, PhotoMark> = emptyMap()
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
 * @param longSide 量取基准的画布长边，与本次导出档位一致即可（带高是按比例量的，跨档位比例几乎不变）
 */
fun collageWatermarkBand(ratio: CollageRatio, watermark: CollageWatermark, longSide: Int = COLLAGE_EXPORT_LONG_SIDE): Float {
    // 角锚水印直接压在画面上，不给格子让位，所以根本不切色带
    if (watermark.position != MarkPos.BAR) return 0f
    val (W, H) = collageCanvasSize(ratio, longSide)                   // 以导出尺寸为量取基准
    val shortSide = min(W.toFloat(), H.toFloat())                     // 水印字号按短边换算
    val used = measureStackedWatermarkHeight(H, W, watermark.lines, watermark.caption, watermark.unify, watermark.typeface, shortSide, watermark.style)
    if (used <= 0f) return BAND_MIN                                   // 没有文字时只留最小底部收口
    val band = (used + shortSide * BAND_BREATH_RATIO) / H             // 文字高度加呼吸间距，换算成占画幅高
    return band.coerceIn(BAND_MIN, BAND_MAX)
}

/**
 * 量带并适配文字：色带顶到上限仍放不下文字时，逐档缩小整体字号直到放得下，
 * 避免文字压到格子区。返回更新过 band（必要时缩小了 style 字号倍数）的水印参数，
 * 绘制与量高用同一份，预览和导出保持一致
 */
fun fitCollageWatermark(ratio: CollageRatio, watermark: CollageWatermark, longSide: Int = COLLAGE_EXPORT_LONG_SIDE): CollageWatermark {
    var wm = watermark
    var band = collageWatermarkBand(ratio, wm, longSide)
    var guard = 0
    while (band >= BAND_MAX && wm.style.sizeScale > 0.3f && guard < 12) {
        wm = wm.copy(style = wm.style.copy(sizeScale = wm.style.sizeScale * 0.85f))
        band = collageWatermarkBand(ratio, wm, longSide)
        guard++
    }
    return wm.copy(band = band)
}

/**
 * 固定槽位布局：所有格子都由版式与水印带比例推出，位置完全确定
 * 全局只有这一处计算格子位置，所以照片、选中框、命中检测、导出必然完全重合
 * @param layout 版式（三格 / 四宫格 / 九宫格）
 * @param slot 槽位序号：三格为 0 主图、1 辅图上、2 辅图下；等分网格按行优先从左上开始编号
 * @param band 水印带占画幅高的比例（见 collageWatermarkBand）
 * @param geometry 版面参数，决定外部留白与格间缝的大小
 */
fun collageSlotRect(layout: CollageLayout, slot: Int, band: Float, geometry: CollageGeometry): CollageSlotRect {
    val margin = geometry.margin.coerceIn(0f, COLLAGE_MARGIN_MAX)  // 兜住越界的边距，防止格子顶出画幅
    val gap = geometry.gap.coerceAtLeast(0f)                       // 兜住越界的间距
    val areaW = 1f - margin * 2f                                   // 格子区总宽
    val areaH = (1f - margin * 2f - band).coerceAtLeast(0.2f)      // 格子区总高（扣掉底部水印带，留最小可用高度）
    val cols = layout.gridCols                                     // 等分网格的列数，0 表示非网格版式
    if (cols > 0) {                                                // 四宫格 2×2、九宫格 3×3 都走这一条等分逻辑
        val rows = layout.slotCount / cols                          // 行数由格子数与列数推出，保证整除
        val cellW = (areaW - gap * (cols - 1)) / cols               // 单格宽（格子之间只有 cols-1 道缝）
        val cellH = (areaH - gap * (rows - 1)) / rows               // 单格高（格子之间只有 rows-1 道缝）
        val col = slot % cols                                       // 列号
        val row = slot / cols                                       // 行号
        return CollageSlotRect(
            margin + col * (cellW + gap),
            margin + row * (cellH + gap),
            cellW,
            cellH
        )
    }
    val mainW = (areaW - gap) * SLOT_MAIN_SHARE                     // 主图栏宽
    val auxW = areaW - gap - mainW                                  // 辅图栏宽
    val auxH = (areaH - gap) * 0.5f                                 // 辅图单格高（两格加一个间距正好占满区高）
    val auxX = margin + mainW + gap                                 // 辅图栏左边界
    return when (slot) {
        0 -> CollageSlotRect(margin, margin, mainW, areaH)                        // 主图
        1 -> CollageSlotRect(auxX, margin, auxW, auxH)                            // 辅图（上）
        // 辅图（下）：高度与上格相同，底边才能和主图底边严格齐平（区域高 = auxH*2 + 中间间距）
        else -> CollageSlotRect(auxX, margin + auxH + gap, auxW, auxH)
    }
}

/** 把归一化槽位换算成画布像素矩形 */
fun CollageSlotRect.toPixelRect(W: Float, H: Float): RectF =
    RectF(x * W, y * H, (x + w) * W, (y + h) * H)  // 横纵各按自己的轴向缩放

/**
 * 算出某格用圆角绘制时的半径（画布像素）
 * 半径按格子短边取比例：短边才是圆角能不能合上的瓶颈，超过半个短边弧就变成对边相接的胶囊形
 * @param geometry 版面参数，corner 为 0 时半径就是 0（直角）
 * @return 圆角半径，0 表示这格按直角画
 */
private fun collageCornerRadius(cell: RectF, geometry: CollageGeometry): Float =
    geometry.corner.coerceIn(COLLAGE_CORNER_MIN, COLLAGE_CORNER_MAX) * min(cell.width(), cell.height())

/**
 * 生成"补掉四角"的遮罩路径：外面一圈方框减去中间的圆角格，剩下来的就是四个角
 * 两个关键点：
 * 1. 用奇偶填充（EVEN_ODD）而不是 Path.op 布尔相减——方框与内切圆角框处处相切，
 *    布尔运算在相切处容易留下没减干净的碎角，而奇偶填充只看圈数，结果完全确定；
 * 2. 外轮廓必须向外胀出 bleed 再靠调用方的 clipRect 切齐格子边，不能就用格子矩形本身：
 *    轮廓自己的抗锯齿半透明带会压在照片边上，沿整格留下一圈直角的印子（圆角反而是好的）
 * @param bleed 外轮廓向外胀出的像素，只需盖过一条抗锯齿带
 * @return 四角遮罩；半径为 0 时返回 null 表示这格按直角画，不用补
 */
private fun roundCornerMask(cell: RectF, radius: Float, bleed: Float): Path? {
    if (radius <= 0f) return null                                 // 直角无需补角
    val key = listOf(cell.left, cell.top, cell.right, cell.bottom, radius, bleed)
    synchronized(drawCacheLock) {
        if (maskCache.containsKey(key)) return maskCache[key]
        if (maskCache.size > 64) maskCache.clear()                // 版面滑杆拖动会产生大量旧键，封顶防膨胀
        val path = Path().apply {
            fillType = Path.FillType.EVEN_ODD                     // 被圈住奇数次的区域才填，即两框之间的四角
            addRect(
                cell.left - bleed, cell.top - bleed,
                cell.right + bleed, cell.bottom + bleed,
                Path.Direction.CW
            )                                                     // 外轮廓：整格外胀一圈
            addRoundRect(cell, radius, radius, Path.Direction.CW)  // 内轮廓：照片要保留的圆角区
        }
        maskCache[key] = path
        return path
    }
}

/**
 * 把过长的水印行整块等比缩小到刚好放得下
 * 单格可能很小而参数行很长，不缩就会被格子的裁切区切掉尾字；这里只动字号，行距与锚点留白保持原样
 * @param maxWidth 可用的绘制宽度（区域宽扣掉两侧留白）
 */
internal fun shrinkMarkToFit(paints: List<Paint>, lines: List<String>, maxWidth: Float) {
    if (paints.isEmpty() || maxWidth <= 0f) return                                        // 无行或区域过窄，无需适配
    val over = paints.zip(lines).maxOf { (paint, line) -> paint.measureText(line) / maxWidth }  // 最宽一行超出的倍数
    if (over <= 1f) return                                                                // 本来就放得下，保持原字号
    paints.forEach { it.textSize = it.textSize / over }                                   // 各行同档缩小，行之间的层次不变
}

/**
 * 在给定区域内按角锚排布绘制水印文字：贴住选中的那一角，另两边留出边距
 * 行的字号、字体、字距、透明度与投影都来自相框那套 stackedWatermarkPaints（基准换成所在区域的短边），
 * 所以单格水印、整体角标与相框成图的字形风格完全同源，区别只在水平对齐方向和堆叠方向
 * 底角自下向上堆（与底部信息栏同向），顶角自上向下堆
 * @param box 可绘制区域（画布像素）
 * @param pos 锚定角，BAR 不走这里
 * @param inkColor 文字默认颜色，用户在样式里自选过墨色时由 WatermarkStyle 覆盖
 * @param shadowColor 默认投影颜色，透明度为 0 时不投影
 * @param style 该层自己的可调样式（字号倍数与墨色）
 */
private fun drawMarkAtCorner(
    canvas: Canvas, box: RectF, pos: MarkPos, lines: List<String>, caption: CaptionLine?,
    unify: Boolean, typeface: Typeface?, inkColor: Int, shadowColor: Int, style: WatermarkStyle
) {
    if (lines.isEmpty()) return                                 // 没有文字就不画
    val shortSide = min(box.width(), box.height())              // 字号与留白的基准：所在区域短边
    val pad = shortSide * MARK_PAD_RATIO                        // 距区域边的留白
    val paints = stackedWatermarkPaints(lines, caption, unify, typeface, shortSide, inkColor, shadowColor, style)
    val fromLeft = pos == MarkPos.TOP_LEFT || pos == MarkPos.BOTTOM_LEFT  // 左角从左边起排，右角右对齐
    val downward = pos == MarkPos.TOP_LEFT || pos == MarkPos.TOP_RIGHT    // 顶角向下排，底角向上排
    paints.forEach { it.textAlign = if (fromLeft) Paint.Align.LEFT else Paint.Align.RIGHT }
    shrinkMarkToFit(paints, lines, box.width() - pad * 2f)      // 先适配宽度，后面的度量都按缩后的字号算
    val lineGap = shortSide * OVERLAY_LINE_GAP_RATIO            // 行间距（与底部信息栏同源）
    val anchorX = if (fromLeft) box.left + pad else box.right - pad  // 文字的水平锚点
    // letterSpacing 会在末字符后多算一份间距：左对齐那份落在右边不影响，右对齐要向右补回来才正好贴住右边
    fun markX(paint: Paint): Float = if (fromLeft) anchorX else anchorX + paint.letterSpacing * paint.textSize

    if (downward) {                                             // 顶角：首行贴住上边距，其余行依次下移
        var nextTop = box.top + pad                             // 下一行的顶边位置
        paints.forEachIndexed { i, paint ->
            if (lines[i].isEmpty()) return@forEachIndexed       // 空行与底角排版同样跳过
            val fm = paint.fontMetrics                          // 缩字号后的字体度量
            val baseline = nextTop - fm.ascent                  // 让行顶对齐到 nextTop 的基线
            canvas.drawText(lines[i], markX(paint), baseline, paint)
            nextTop = baseline + fm.descent + lineGap           // 下一行从本行底边加行距开始
        }
    } else {                                                    // 底角：末行贴住下边距，其余行依次上移（与信息栏同向）
        var nextBottom = box.bottom - pad                       // 下一行的底边位置
        for (i in paints.indices.reversed()) {
            val paint = paints[i]
            if (lines[i].isEmpty()) continue                    // 空行只占位不绘制
            val fm = paint.fontMetrics
            val baseline = nextBottom - fm.descent              // 让行底对齐到 nextBottom 的基线
            canvas.drawText(lines[i], markX(paint), baseline, paint)
            nextBottom = baseline + fm.ascent - lineGap         // 上一行从本行顶边减行距开始
        }
    }
}

/**
 * 算出画面按自身比例刚好铺满格子时的绘制矩形（cover 基准，未旋转坐标系）
 * 宽图按等高取满格高、高图按等宽取满格宽，另一个方向必然溢出，溢出部分由格子的裁切区剪掉
 * @param rotation 画面即将旋转的角度：转过 90/270 度后横竖互换，cover 要按互换后的边去比格子，转完才正好盖住格子
 * @return 铺满格子时的绘制矩形（画布像素，居中于格子）；位图或格子尺寸异常时返回 null
 */
private fun coverDstRect(bmp: Bitmap, cell: RectF, rotation: Int): RectF? {
    if (bmp.isRecycled || bmp.width == 0 || bmp.height == 0) return null  // 已回收或空位图
    if (cell.width() <= 0f || cell.height() <= 0f) return null            // 零尺寸格子
    val swapped = rotation % 180 != 0                                     // 90/270 度：画面的宽高在屏幕上互换
    val coverW = if (swapped) bmp.height else bmp.width                   // 旋转后承担格子宽度的那条原图边
    val coverH = if (swapped) bmp.width else bmp.height                   // 旋转后承担格子高度的那条原图边
    val scale = max(cell.width() / coverW, cell.height() / coverH)        // 两个方向都盖住格子的那档缩放
    val dstW = bmp.width * scale                                          // 画面绘制宽（未旋转坐标系）
    val dstH = bmp.height * scale                                         // 画面绘制高（未旋转坐标系）
    return RectF(
        cell.centerX() - dstW / 2f, cell.centerY() - dstH / 2f,
        cell.centerX() + dstW / 2f, cell.centerY() + dstH / 2f
    )
}

/**
 * 按缩放、平移与旋转算出画面最终的绘制矩形与整图采样区
 * zoom 只改画面大小（以画面中心为锚点），pan 只改中心位置，两者都不裁图，所以任何时候拖得动
 * 矩形仍按未旋转的画面对算，旋转由绘制方绕画面中心补一次 canvas.rotate
 * @param bitmap 这一格真正要画的位图（预览是 1024 预览图，导出是现场解码出来的高清图）
 * @return 源矩形（整张位图）与目标矩形；尺寸异常时返回 null 表示这格不画
 */
private fun collagePlacement(photo: CollagePhoto, bitmap: Bitmap, cell: RectF): Pair<Rect, RectF>? {
    val base = coverDstRect(bitmap, cell, photo.rotation) ?: return null  // 算上旋转后刚好铺满格子的绘制矩形
    val zoom = photo.zoom.coerceIn(COLLAGE_MIN_ZOOM, COLLAGE_MAX_ZOOM)    // 兜住越界的倍数
    val dstW = base.width() * zoom                                        // 实际绘制宽
    val dstH = base.height() * zoom                                       // 实际绘制高
    // panX/panY 是画面中心相对格子宽高的大小，0.5 居中；超出 [0,1] 即把画面拖出格子、露出底板
    val centerX = cell.left + (photo.panX.coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)) * cell.width()
    val centerY = cell.top + (photo.panY.coerceIn(PAN_LIMIT_MIN, PAN_LIMIT_MAX)) * cell.height()
    val dst = RectF(centerX - dstW / 2f, centerY - dstH / 2f, centerX + dstW / 2f, centerY + dstH / 2f)
    return Rect(0, 0, bitmap.width, bitmap.height) to dst                 // 采样整张图，不按格子比例裁
}

/**
 * 一套跨格子复用的绘制画笔：照片画笔、补圆角遮罩画笔与遮罩胀出量
 * 逐格流式导出时要在一格接一格的循环外面建好，免得每格重复构造 Paint
 */
private class CollageBrush(plate: CollagePlate, w: Float, h: Float) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { color = plate.color }  // 照片画笔：双线性过滤防锯齿，颜色即底板色
    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = plate.color }  // 补圆角用的画笔，颜色与底板一致
    val bleed = max(1f, min(w, h) / 400f)  // 遮罩外轮廓的胀出量：够盖过一条抗锯齿带即可，预览与导出都留得住
}

// ==================== 预览绘制缓存 ====================
// 手势期 drawCollage 每帧被调用：画笔组/虚线画笔/补角遮罩按输入缓存，参数不变直接复用，
// 避免每秒数百次 Paint/Path/DashPathEffect 分配造成 GC 抖动。
// 导出（createCollage，IO 线程）与预览（主线程）可能并发访问，读写都在同一把锁下

private val drawCacheLock = Any()

private var brushCacheKey: List<Any?>? = null
private var brushCacheVal: CollageBrush? = null

private var frameCacheStroke = -1f
private var frameCachePaint: Paint? = null

/** 补角遮罩缓存：键为格子矩形+圆角+胀出量；Path 建成后不再改动，可跨帧复用 */
private val maskCache = HashMap<List<Any?>, Path?>()

/**
 * 画一格：画面按自身比例自由缩放平移旋转（超出格子部分裁掉，拖出格子露出底板）
 * → 开了圆角就用底板色补掉四角 → 该格自己的角锚单图水印
 * @param bitmap 这一格真正落笔的位图：预览传 1024 预览图，流式导出传现场解出来的高清图
 * @param brush 复用中的画笔组
 * @param watermark 两层水印参数（这里只用到单图那一层的开关、位置、内容与样式）
 */
private fun drawCollageCell(
    canvas: Canvas,
    cell: RectF,
    photo: CollagePhoto,
    bitmap: Bitmap,
    geometry: CollageGeometry,
    brush: CollageBrush,
    watermark: CollageWatermark
) {
    val placement = collagePlacement(photo, bitmap, cell) ?: return  // 整图采样区 + 缩放平移后的绘制矩形
    val radius = collageCornerRadius(cell, geometry)      // 该格的圆角半径，0 表示直角
    canvas.save()                                        // 画面允许拖出格子，绘制前必须先框住这一格
    canvas.clipRect(cell)                                // 溢出部分剪掉，绝不压到隔壁格子或水印带
    // 旋转排在裁切之后：裁剪框始终跟着格子走，转动的只是格子里的画面
    if (photo.rotation != 0) canvas.rotate(photo.rotation.toFloat(), placement.second.centerX(), placement.second.centerY())
    canvas.drawBitmap(bitmap, placement.first, placement.second, brush.paint)  // 按原图比例摆放
    canvas.restore()
    roundCornerMask(cell, radius, brush.bleed)?.let { mask ->
        // 补角单独一层裁切在格子里：外轮廓胀出格外的部分被切掉，就不会蹭到邻格或水印带；
        // 这一层不带旋转，遮罩始终正着贴合格子
        canvas.save()
        canvas.clipRect(cell)
        canvas.drawPath(mask, brush.maskPaint)
        canvas.restore()
    }
    if (watermark.photoEnabled) {
        // 单图水印排在补角之后：仍裁在格子内，圆角开的四角不会把文字切出一半
        val mark = watermark.photoMarks[photo.slot]
        if (mark != null && mark.lines.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(cell)                            // 单格水印绝不压到邻格
            drawMarkAtCorner(
                canvas, cell, watermark.photoPosition, mark.lines, mark.caption,
                watermark.unify, watermark.typeface, MARK_INK, MARK_SHADOW, watermark.photoStyle
            )
            canvas.restore()
        }
    }
}

/**
 * 画最上层那个横跨整幅的水印：信息栏落在底部色带里不压照片，四角则直接压在画面上（此时 band 为 0，格子占满画幅）
 * @param plate 底板，信息栏那一档的墨色要按底板对比度择优
 */
private fun drawCollageTopMark(canvas: Canvas, W: Int, H: Int, plate: CollagePlate, watermark: CollageWatermark) {
    if (watermark.lines.isEmpty()) return                 // 没有文字就不画
    if (watermark.position == MarkPos.BAR) {
        drawStackedWatermark(
            canvas, W, H, watermark.lines, watermark.caption,
            watermark.unify, watermark.typeface, inkColor = plate.ink, shadowColor = plate.shadow, watermark = watermark.style
        )
    } else {
        // 角上的整体水印叠在照片而非纯色底板上，所以默认墨色跟单图一样走白字垫投影，
        // 不再用底板推出来的对比色——那档颜色是按纯色带选的，压在画面上可能两头不讨好
        drawMarkAtCorner(
            canvas, RectF(0f, 0f, W.toFloat(), H.toFloat()), watermark.position, watermark.lines, watermark.caption,
            watermark.unify, watermark.typeface, MARK_INK, MARK_SHADOW, watermark.style
        )
    }
}

/**
 * 绘制拼图：底板铺色 → 逐格调用 drawCollageCell → 选中格虚线框 → 整体水印
 * 两层水印各自独立开关、各自一套字号与墨色，可同时开启叠在同一张画布上
 * 预览（Compose 原生画布）与导出（位图画布）共用，画布尺寸由调用方显式传入
 * @param W 画布宽度像素（预览传 DrawScope 宽度，导出传位图宽度）
 * @param H 画布高度像素
 * @param photos 槽位与位图的配对列表
 * @param layout 版式（三格 / 四宫格 / 九宫格）
 * @param plate 底板与墨色
 * @param geometry 版面参数：留白决定格子大小与位置，圆角决定格子的裁切形状
 * @param selectedSlot 需要显示选中框的槽位，null 表示不画（导出时传 null）
 * @param selectionColor 选中框颜色
 * @param watermark 两层水印的全部参数（文本、样式、锚点、逐格内容）与色带比例 band
 */
fun drawCollage(
    canvas: Canvas,
    W: Int,
    H: Int,
    photos: List<CollagePhoto>,
    layout: CollageLayout,
    plate: CollagePlate,
    geometry: CollageGeometry,
    selectedSlot: Int?,
    selectionColor: Int,
    watermark: CollageWatermark
) {
    val w = W.toFloat()                                     // 画布宽度
    val h = H.toFloat()                                     // 画布高度
    // 画笔组按 (底板色, 画布尺寸) 缓存：手势期每帧复用，不再逐帧新建 Paint
    val brush = synchronized(drawCacheLock) {
        val key = listOf(plate.color, W, H)
        if (brushCacheKey == key) brushCacheVal!!
        else CollageBrush(plate, w, h).also { brushCacheVal = it; brushCacheKey = key }
    }
    canvas.drawRect(0f, 0f, w, h, brush.paint)              // 铺底板

    val stroke = (w / 300f).coerceIn(2f, 9f)                // 选中框线宽随画幅等比变化，预览与导出粗细一致
    val inset = stroke / 2f                                 // 描边中心线内缩半个线宽，正好压在格子轮廓上
    // 虚线画笔只在线宽变化时重建（DashPathEffect 不再逐帧分配）；颜色每次绘制前设置
    val frame = synchronized(drawCacheLock) {
        if (frameCacheStroke == stroke) frameCachePaint!!
        else Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE                      // 只描边不填充
            strokeWidth = stroke
            pathEffect = DashPathEffect(floatArrayOf(stroke * 3f, stroke * 2f), 0f)  // 虚线节奏
        }.also { frameCachePaint = it; frameCacheStroke = stroke }
    }

    photos.forEach { photo ->
        // 格子矩形按量出的色带比例计算：文字少照片就大，文字多照片自动让位
        val cell = collageSlotRect(layout, photo.slot, watermark.band, geometry).toPixelRect(w, h)  // 该槽位的像素矩形
        drawCollageCell(canvas, cell, photo, photo.bitmap, geometry, brush, watermark)  // 预览一律用界面上这张位图
        if (photo.slot == selectedSlot) {                         // 仅界面需要选中提示
            val radius = collageCornerRadius(cell, geometry)      // 虚线框要跟这一格的圆角
            frame.color = selectionColor
            val box = RectF(cell).apply { inset(inset, inset) }   // 内缩半个线宽，虚线正好压在格子轮廓上
            val arc = (radius - inset).coerceAtLeast(0f)          // 虚线框跟着圆角，但不能缩成负的半径
            if (arc > 0f) canvas.drawRoundRect(box, arc, arc, frame) else canvas.drawRect(box, frame)
        }
    }

    drawCollageTopMark(canvas, W, H, plate, watermark)      // 最上层的整幅水印
}

/**
 * 命中检测：触点落在哪个格子里就选中哪一格
 * 只按格子矩形判断，开了圆角时四角那一小条底板也算这格——比按圆角精确判定更好点，也不会出现点不动的死角
 * @param filledSlots 已放入图片的槽位序号列表
 * @param layout 当前版式，必须与绘制同源，否则命中区会偏
 * @param band 当前水印带比例，必须与绘制同源，否则命中区会偏
 * @param geometry 当前版面参数，必须与绘制同源，否则命中区会偏
 * @return 槽位序号，点在留白或水印带上返回 null
 */
fun hitTestCollage(
    px: Float, py: Float, W: Float, H: Float,
    filledSlots: List<Int>, layout: CollageLayout, band: Float, geometry: CollageGeometry
): Int? {
    filledSlots.forEach { slot ->                                       // 只遍历已放图的格子
        val rect = collageSlotRect(layout, slot, band, geometry).toPixelRect(W, H)  // 该格子像素矩形
        if (px >= rect.left && px <= rect.right && py >= rect.top && py <= rect.bottom) return slot
    }
    return null
}

/**
 * 生成拼图导出图：一格一局地「解码 → 落笔 → 回收」，不再一次性把 9 张高清图全攥在手里
 * 内存峰值因此只剩「导出画布 + 当前这一格的高清图」，4096 档九宫格才解得开
 * @param ratio 画幅比例
 * @param geometry 版面参数，与预览用同一份，导出图的留白和圆角才和屏幕上看到的一致
 * @param longSide 导出画布长边（对应界面上的分辨率档位）
 * @param acquire 按「这张图 + 这一格该解多大」取高清位图，返回 null 表示沿用界面上那张预览图；必须在 IO 线程调用的阻塞版解码
 * @param release 画完就回收 acquire 出来的临时位图（界面正在显示的预览图不会被传进来）
 * @return 合成好的位图，调用方负责回收
 */
fun createCollage(
    photos: List<CollagePhoto>,
    layout: CollageLayout,
    ratio: CollageRatio,
    plate: CollagePlate,
    watermark: CollageWatermark,
    geometry: CollageGeometry,
    longSide: Int = COLLAGE_EXPORT_LONG_SIDE,
    acquire: (CollagePhoto, Int) -> Bitmap? = { _, _ -> null },
    release: (Bitmap) -> Unit = {}
): Bitmap {
    val (W, H) = collageCanvasSize(ratio, longSide)                 // 导出画布尺寸
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888) // 底板为纯色，无需透明通道
    val canvas = Canvas(result)
    val w = W.toFloat()
    val h = H.toFloat()
    val brush = CollageBrush(plate, w, h)                           // 逐格复用的画笔组
    canvas.drawRect(0f, 0f, w, h, brush.paint)                      // 铺底板
    try {
    photos.forEach { photo ->
        val cell = collageSlotRect(layout, photo.slot, watermark.band, geometry).toPixelRect(w, h)  // 这格的像素矩形，与预览/命中同源
        // 该格需要多大的源图，取决于它在这档画幅里占多少像素、又被放大了几倍
        val side = collageExportPhotoLongSide(photo, layout, ratio, watermark.band, geometry, longSide)
        // 低档位（如 2048 九宫格）单格需求与预览分辨率几乎相同：重解码收益≈0，直接用预览图省掉整轮 JPEG 解码
        val previewEnough = !photo.bitmap.isRecycled &&
            collageExportPhotoNeed(photo, layout, ratio, watermark.band, geometry, longSide) <= max(photo.bitmap.width, photo.bitmap.height)
        val fresh = if (previewEnough) null else acquire(photo, side)  // 现场解码，解不出来就退回界面那张预览图
        try {
                drawCollageCell(canvas, cell, photo, fresh ?: photo.bitmap, geometry, brush, watermark)
            } finally {
                // 绘制抛异常（如 OOM）时临时高清图也必须释放，不能留给 GC 慢慢回收加剧内存压力
                if (fresh != null && fresh !== photo.bitmap) release(fresh)
            }
        }
        // 整幅水印排在所有格子之后，与预览的绘制顺序一致
        drawCollageTopMark(canvas, W, H, plate, watermark)
    } catch (t: Throwable) {
        result.recycle()  // 合成失败时画布不再被引用，立即回收腾出内存
        throw t
    }
    return result
}
