package com.hongwu.light

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ==================== 常量配置区 ====================

/** 主体图默认缩放比例：原图的 85% */
const val DEFAULT_MAIN_SCALE = 0.85f

/** 圆角半径比例：相对于主体图短边的 4% */
private const val CORNER_RADIUS_RATIO = 0.04f

/** 背景默认透明度：原图作为背景时的 Alpha 值 (0-255)，122 ≈ 48% */
const val DEFAULT_BG_ALPHA = 122

/** 投影阴影 Y 轴偏移量（像素） */
private const val SHADOW_OFFSET_Y = 12f

/** 投影阴影模糊半径（像素） */
private const val SHADOW_BLUR_RADIUS = 24f

/** 投影阴影透明度 (0-255) */
private const val SHADOW_ALPHA = 140

/** 阴影离屏渲染的最大长边像素：阴影是低频内容，小图渲染再放大，内存降一到两个数量级且观感无损 */
private const val SHADOW_RENDER_MAX_SIDE = 512f

/** 主体图边缘羽化比例：边缘向内淡出的宽度占短边的比例 */
private const val EDGE_FEATHER_RATIO = 0.07f

/**
 * 背景铺底的采样格数：原图先缩到「长边 = 该值」的极小图，再拉回画布尺寸放大绘制。
 * 一个采样点在画布上覆盖 长边/该值 像素，所以值越小背景越糊；40 时 4000px 宽的图糊成半径约 50px 的柔和色块
 */
private const val BG_BLUR_SAMPLES = 20

// ==================== 白色展框风格常量 ====================

/** 展框左右留白占照片短边的比例（参考官方展框实测值） */
private const val MOUNT_SIDE_RATIO = 0.104f

/** 展框顶部留白占照片短边的比例 */
private const val MOUNT_TOP_RATIO = 0.052f

/** 展框底部文字带占照片短边的比例 */
private const val MOUNT_BOTTOM_RATIO = 0.213f

/** 展框留白系数基准：mainScale 等于默认值时留白系数为 1 */
private const val MOUNT_PAD_BASE = 1f - DEFAULT_MAIN_SCALE

/** 展框留白系数下限：滑块拖到 1.0 时仍保留边框，避免文字无处安放 */
private const val MOUNT_PAD_MIN = 0.35f

/** 展框留白系数上限：避免边框过厚并控制阴影离屏位图的内存占用 */
private const val MOUNT_PAD_MAX = 2f

/** 展框投影模糊半径占照片短边的比例 */
private const val MOUNT_SHADOW_BLUR_RATIO = 0.05f

/** 展框投影透明度 (0-255)：白底上的投影需比暗底柔和 */
private const val MOUNT_SHADOW_ALPHA = 60

/** 展框投影 Y 轴偏移占照片短边的比例 */
private const val MOUNT_SHADOW_OFFSET_RATIO = 0.006f

/** 展框品牌行字号占文字带高度的比例 */
private const val MOUNT_TEXT1_SIZE_RATIO = 0.22f

/** 展框标语行字号占文字带高度的比例 */
private const val MOUNT_TEXT2_SIZE_RATIO = 0.135f

/** 展框参数行字号占文字带高度的比例 */
private const val MOUNT_TEXT3_SIZE_RATIO = 0.145f

/** 展框三行版式中标题行的中心位置比例 */
private const val MOUNT_LINE1_POS = 0.26f

/** 展框三行版式中内容行的垂直位置比例 */
private const val MOUNT_LINE2_POS = 0.56f

/** 展框三行版式中末行的垂直位置比例 */
private const val MOUNT_LINE3_POS = 0.81f

/** 展框拍摄时间行字号占文字带高度的比例：比日期文案更小，形成层级 */
private const val MOUNT_TIME_SIZE_RATIO = 0.12f

/** 展框两行版式中品牌行的垂直位置比例 */
private const val MOUNT_TWO_LINE1_POS = 0.35f

/** 展框两行版式中参数行的垂直位置比例 */
private const val MOUNT_TWO_LINE2_POS = 0.68f

/** 展框四行版式（品牌 + 标语 + 日期文案 + 拍摄时间）各行字号占文字带高度的比例 */
private val MOUNT_FOUR_SIZE_RATIOS = floatArrayOf(0.20f, 0.12f, 0.14f, 0.115f)

/** 展框四行版式各行中心在文字带内的位置比例 */
private val MOUNT_FOUR_POS_RATIOS = floatArrayOf(0.18f, 0.42f, 0.64f, 0.85f)

/** 展框品牌行字距（em）：展框风格要求宽字距 */
private const val MOUNT_TEXT1_SPACING = 0.30f

/** 展框标语行字距（em） */
private const val MOUNT_TEXT2_SPACING = 0.45f

/** 展框参数行字距（em） */
private const val MOUNT_TEXT3_SPACING = 0.05f

/** 缩略图最长边像素：风格预览条使用的小图尺寸 */
private const val THUMB_MAX_SIDE = 480

// ==================== 暗色底板风格常量 ====================

/** 底板背景目标亮度 (0-255)：照片均色压暗到该亮度后作为背景 */
private const val DARK_TARGET_LUMA = 40

/** 底板照片上边距基准比例（留白系数为 1 时）占画布短边的比例，与白框同为短边基准 */
private const val DARK_TOP_RATIO = 0.049f

/** 底板文字带基准比例（留白系数为 1 时）占画布短边的比例 */
private const val DARK_BAND_RATIO = 0.133f

/** 底板圆角半径占照片短边的比例 */
private const val DARK_CORNER_RATIO = 0.021f

/** 底板投影模糊半径占照片短边的比例 */
private const val DARK_SHADOW_BLUR_RATIO = 0.025f

/** 底板投影透明度 (0-255)：深底上的投影需比白底更实 */
private const val DARK_SHADOW_ALPHA = 70

/** 底板投影 Y 轴偏移占照片短边的比例 */
private const val DARK_SHADOW_OFFSET_RATIO = 0.008f

/** 底板文字带高度比例：品牌行字号占文字带高度的比例 */
private const val DARK_TEXT1_SIZE_RATIO = 0.19f

/** 底板文字带高度比例：参数行字号占文字带高度的比例 */
private const val DARK_TEXT2_SIZE_RATIO = 0.14f

/** 底板品牌行中心在文字带内的位置比例 */
private const val DARK_LINE1_POS = 0.34f

/** 底板参数行中心在文字带内的位置比例 */
private const val DARK_LINE2_POS = 0.55f

/** 底板拍摄时间行字号占文字带高度的比例（日期文案与时间同时开启时） */
private const val DARK_TEXT3_SIZE_RATIO = 0.12f

/** 底板三行版式（品牌 + 日期文案 + 时间）品牌行中心位置比例 */
private const val DARK_LINE1_POS_3 = 0.27f

/** 底板三行版式参数行中心位置比例 */
private const val DARK_LINE2_POS_3 = 0.52f

/** 底板三行版式时间行中心位置比例 */
private const val DARK_LINE3_POS_3 = 0.77f

/** 底板品牌行文字颜色：浅灰白，保证在深底上可读 */
private val DARK_TEXT_BRAND_COLOR = Color.rgb(232, 228, 226)

/** 底板参数行文字颜色：比品牌行略暗，拉开层次 */
private val DARK_TEXT_PARAMS_COLOR = Color.rgb(168, 162, 158)

/** 底板背景取色用的缩略尺寸：越小越快，均值精度足够 */
private const val DARK_AVG_SAMPLE_SIZE = 32

// ==================== 无框直出风格常量 ====================

/** 无框风格文字区底边距占画布短边的比例 */
private const val OVERLAY_BOTTOM_PAD_RATIO = 0.055f

/** 无框风格行间距占画布短边的比例（拼图的角锚水印沿用同一档行距） */
internal const val OVERLAY_LINE_GAP_RATIO = 0.016f

/** 无框风格单行版式字号占画布短边的比例 */
private const val OVERLAY_TEXT_SINGLE_RATIO = 0.048f

/** 无框风格标题行字号占画布短边的比例 */
private const val OVERLAY_TEXT1_SIZE_RATIO = 0.040f

/** 无框风格日期文案行字号占画布短边的比例：主文案最大 */
private const val OVERLAY_TEXT2_SIZE_RATIO = 0.052f

/** 无框风格拍摄时间与参数行字号占画布短边的比例 */
private const val OVERLAY_TEXT3_SIZE_RATIO = 0.030f

/** 无框风格常规字距（em）：细体配略宽字距更透气 */
private const val OVERLAY_TEXT_SPACING = 0.03f

/** 无框风格标题行字距（em）：略宽以突出品牌或标题 */
private const val OVERLAY_TITLE_SPACING = 0.06f

/** 无框风格日期文案行透明度：主文案最实 */
private const val OVERLAY_ALPHA_CAPTION = 235

/** 无框风格标题行透明度 */
private const val OVERLAY_ALPHA_BRAND = 210

/** 无框风格时间与参数行透明度：辅助信息略淡 */
private const val OVERLAY_ALPHA_SECONDARY = 190

/** 无框风格统一水印模式下的整行透明度 */
private const val OVERLAY_ALPHA_UNIFIED = 220

/** 无框风格文字投影透明度 (0-255)：照片底色不可控，靠投影保证白字可读 */
private const val OVERLAY_SHADOW_ALPHA = 90

/** 无框风格文字投影模糊半径占画布短边的比例 */
private const val OVERLAY_SHADOW_BLUR_RATIO = 0.014f

/** 无框风格文字投影 Y 轴偏移占画布短边的比例 */
private const val OVERLAY_SHADOW_OFFSET_RATIO = 0.002f

/** 无框风格的柔和基础字体：细体无衬线；已导入字体时仍以导入字体为准 */
private fun overlayBaseTypeface(customTypeface: Typeface?): Typeface =
    customTypeface ?: Typeface.create("sans-serif-light", Typeface.NORMAL)

// ==================== 相框风格 ====================

/** 相框风格：不同风格的画布构造方式与绘制层完全不同 */
enum class FrameStyle(val label: String) {
    GRADIENT("背景模糊"),    // 原图模糊+半透明铺底 + 圆角羽化 + 投影（背景虚化，主体图清晰浮在上面）
    WHITE_MOUNT("白框"),    // 白色扩画布 + 硬边照片 + 底部三行黑色文字（展框风格）
    DARK_PLATE("暗色"),     // 照片主色派生的深色底板 + 偏上圆角照片 + 两行浅色文字
    OVERLAY("无框")         // 照片原尺寸铺满、无背景无边框，文字直接压在底部居中
}

/** 文案行的字体格式设置：斜体、加粗、字号比例 */
data class CaptionStyle(
    val italic: Boolean = false,  // 是否斜体
    val bold: Boolean = false,    // 是否加粗
    val sizeScale: Float = 1f     // 字号相对风格默认字号的倍数
)

/** 需要特殊格式的文案行：文本内容 + 字体格式，渲染时按文本匹配对应行 */
data class CaptionLine(
    val text: String,             // 文案文本
    val style: CaptionStyle = CaptionStyle()  // 字体格式
)

/** 品牌行的固定字体格式：衬线粗斜体，导入自定义字体时只替换字体家族 */
private val BRAND_STYLE = CaptionStyle(italic = true, bold = true)

/**
 * 用户可调的水印样式：字号倍数与墨色，相框与拼图共用同一份
 * 只改字号大小与颜色，不动任何排版比例（行位置、行距、字距仍按风格原样算）
 * @param sizeScale 全部水印行字号共用的倍数，1 为风格默认
 * @param ink 自定义墨色（含透明度），null 表示跟随该风格/底板自己的默认墨色
 */
data class WatermarkStyle(
    val sizeScale: Float = 1f,
    val ink: Int? = null
) {
    /** 该样式下的某行字号：风格基准字号 × 全局倍数 ×（文案行自带倍数） */
    fun sizeOf(base: Float, rowScale: Float = 1f): Float = base * sizeScale * rowScale  // 三档倍数连乘

    /** 该样式下的实际墨色：未自定义时沿用调用方给的风格默认色 */
    fun inkOr(fallback: Int): Int = ink ?: fallback  // 一行判断即可，避免各绘制路径重复写
}

/** 水印字号倍数的下限：再小基本看不清 */
const val WATERMARK_SCALE_MIN = 0.6f

/** 水印字号倍数的上限：再大通栏文字会顶破展框与暗色风格的文字带 */
const val WATERMARK_SCALE_MAX = 1.6f

/**
 * 水印墨色预设：色值为 null 表示"跟随底板/风格"
 * 深浅底板各有默认墨色，自定义后所有水印行统一成所选颜色
 */
enum class WatermarkInk(val label: String, val color: Int?) {
    DEFAULT("默认", null),
    WHITE("白", Color.WHITE),
    BLACK("黑", Color.rgb(24, 24, 24)),
    GRAY("深灰", Color.rgb(96, 100, 108)),
    CREAM("米", Color.rgb(238, 228, 208)),
    BLUE("蓝灰", Color.rgb(96, 128, 168)),
    WINE("酒红", Color.rgb(150, 70, 74))
}

/** 感知亮度（0-1）：用于判断自定义墨色偏深还是偏浅，从而决定要不要加投影 */
private fun inkLuminance(color: Int): Float {
    val r = Color.red(color) / 255f   // 红通道归一化
    val g = Color.green(color) / 255f // 绿通道归一化
    val b = Color.blue(color) / 255f  // 蓝通道归一化
    return 0.299f * r + 0.587f * g + 0.114f * b  // ITU-R BT.601 亮度权重
}

/** 自定义墨色下的投影色：浅墨配柔和黑影保证可读，深墨本就压得住底，不再加投影 */
private fun shadowForInk(style: WatermarkStyle, fallback: Int): Int = when {
    style.ink == null -> fallback                                                              // 未自定义即维持该风格的原有投影
    inkLuminance(style.ink) > 0.55f -> Color.argb(OVERLAY_SHADOW_ALPHA, 0, 0, 0)               // 浅色文字加柔和黑影
    else -> Color.TRANSPARENT                                                                  // 深色文字无需投影
}

/** 按字体格式构造 Typeface：无格式时沿用基础字体，避免创建冗余对象 */
private fun styledTypeface(base: Typeface, style: CaptionStyle): Typeface {
    // 组合粗体与斜体标志位
    val flags = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
    return if (flags == 0) base else Typeface.create(base, flags)  // 无格式直接复用基础字体
}

/**
 * 统一风格时所有水印行共用的字体：存在文案时套用其斜体/加粗设置
 * 导入自定义字体时以该字体为家族，否则使用系统默认字体
 */
private fun unifiedTypeface(caption: CaptionLine?, customTypeface: Typeface?): Typeface =
    styledTypeface(customTypeface ?: Typeface.DEFAULT, caption?.style ?: CaptionStyle())  // 无文案时即基础字体

// ==================== 主函数 ====================

/**
 * 按指定风格生成相框图片
 * @param source 原始图片 Bitmap
 * @param watermarkLines 水印文字列表（内容随风格不同而不同）
 * @param style 相框风格
 * @param bgAlpha 背景透明度 (0-255)，仅背景模糊风格使用
 * @param mainScale 主体图缩放比例 (0-1)，展框风格下决定留白厚度
 * @param rotation 旋转角度（90 的倍数）
 * @param caption 需要特殊字体格式的文案行，null 表示全部使用风格默认格式
 * @param unifyWatermark 是否统一各水印行的字体格式、字间距与透明度（字号保持各行原有比例）
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 * @param watermark 用户可调的水印样式（字号倍数与墨色），默认值即风格原样
 * @return 合成后的相框图片 Bitmap
 */
fun createFrame(
    source: Bitmap,
    watermarkLines: List<String>,
    style: FrameStyle = FrameStyle.GRADIENT,
    bgAlpha: Int = DEFAULT_BG_ALPHA,
    mainScale: Float = DEFAULT_MAIN_SCALE,
    rotation: Int = 0,
    caption: CaptionLine? = null,
    unifyWatermark: Boolean = false,
    customTypeface: Typeface? = null,
    watermark: WatermarkStyle = WatermarkStyle()
): Bitmap = when (style) {
    // 背景模糊风格：画布尺寸等于原图尺寸
    FrameStyle.GRADIENT -> createGradientFrame(source, watermarkLines, bgAlpha, mainScale, rotation, caption, unifyWatermark, customTypeface, watermark)
    // 展框风格：画布尺寸等于照片加边框，需向外扩展
    FrameStyle.WHITE_MOUNT -> createWhiteMountFrame(source, watermarkLines, mainScale, rotation, caption, unifyWatermark, customTypeface, watermark)
    // 暗色底板风格：画布尺寸等于原图尺寸，背景改为照片主色派生的深色
    FrameStyle.DARK_PLATE -> createDarkPlateFrame(source, watermarkLines, mainScale, rotation, caption, unifyWatermark, customTypeface, watermark)
    // 无框风格：画布尺寸等于原图尺寸，不加背景与留白，文字直接压在照片上
    FrameStyle.OVERLAY -> createOverlayFrame(source, watermarkLines, rotation, caption, unifyWatermark, customTypeface, watermark)
}

/**
 * 生成专业摄影相框图片
 * @param source 原始图片 Bitmap
 * @param watermarkLines 水印文字列表（第1行品牌型号，第2行拍摄参数）
 * @param bgAlpha 背景透明度 (0-255)，默认 122
 * @param mainScale 主体图缩放比例 (0-1)，默认 0.85
 * @param rotation 旋转角度（90 的倍数），默认 0
 * @param caption 需要特殊字体格式的文案行，null 表示使用默认格式
 * @param unifyWatermark 是否统一各水印行的字体格式、字间距与透明度
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 * @return 合成后的相框图片 Bitmap
 */
fun createGradientFrame(source: Bitmap, watermarkLines: List<String>, bgAlpha: Int = DEFAULT_BG_ALPHA, mainScale: Float = DEFAULT_MAIN_SCALE, rotation: Int = 0, caption: CaptionLine? = null, unifyWatermark: Boolean = false, customTypeface: Typeface? = null, watermark: WatermarkStyle = WatermarkStyle()): Bitmap {
    // 旋转走画布变换/极小图旋转/着色器矩阵，不再整图复制一份 rotated（4096 导出省约 48MB 峰值内存）
    val swap = rotation % 180 != 0
    val W = if (swap) source.height else source.width
    val H = if (swap) source.width else source.height
    val scale = mainScale.coerceIn(0.1f, 1f)  // 公开 API 防御：极小值会让离屏位图尺寸为 0

    // 创建与旋转图同尺寸的画布 Bitmap
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    // 创建 Canvas 用于绘制
    val canvas = Canvas(result)

    // 不透明底：输出不再是半透明位图——JPG 压缩会隐式压到黑底、PNG 查看器底色各异，
    // 铺黑底后预览/PNG/JPG 三者观感一致
    canvas.drawColor(Color.BLACK)

    // ---------- 第1层：绘制模糊背景（铺满画布） ----------
    drawBlurredBackground(canvas, source, W, H, bgAlpha, rotation)

    // ---------- 第2层：绘制主体图片 ----------
    // 按 mainScale 缩放，在画布中居中显示，带圆角和柔和投影
    drawMainImage(canvas, source, W, H, scale, rotation)

    // ---------- 第3层：绘制水印文字 ----------
    // 在底部区域显示 EXIF 拍摄参数（文字不受照片旋转影响）
    drawWatermarkText(canvas, W, H, watermarkLines, scale, caption, unifyWatermark, customTypeface, watermark)

    // 返回合成后的图片
    return result
}

/**
 * 按指定角度（90 的倍数）旋转 Bitmap，返回新 Bitmap
 * @param source 原始 Bitmap
 * @param degrees 旋转角度
 */
internal fun rotateBitmap(source: Bitmap, degrees: Int): Bitmap {
    val matrix = Matrix()
    matrix.postRotate(degrees.toFloat())  // 设置旋转角度
    // 90° 倍数旋转无缩放，filter 传 false 避免无谓重采样
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, degrees % 90 != 0)
}

/**
 * 构造把原图带旋转（90° 倍数）映射进目标矩形的 BitmapShader：
 * 先缩放到「旋转后的包围盒恰好等于矩形」，再绕缩放图自身中心旋转，最后把包围盒中心平移到矩形中心。
 * 取代整图 rotateBitmap 副本，高分辨率导出省下一张源图大小的位图
 */
private fun rotatedShader(source: Bitmap, rect: RectF, rotation: Int): BitmapShader {
    val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    val swap = rotation % 180 != 0
    // 旋转后宽高互换，缩放系数按互换前的源边反推
    val scaleX = rect.width() / (if (swap) source.height else source.width)
    val scaleY = rect.height() / (if (swap) source.width else source.height)
    val matrix = Matrix()
    matrix.setScale(scaleX, scaleY)
    val pw = source.width * scaleX   // 缩放后（未旋转）的宽
    val ph = source.height * scaleY  // 缩放后（未旋转）的高
    if (rotation % 360 != 0) matrix.postRotate(rotation.toFloat(), pw / 2f, ph / 2f)
    // 绕自身中心旋转后包围盒中心不变，把它平移到矩形中心
    matrix.postTranslate(rect.centerX() - pw / 2f, rect.centerY() - ph / 2f)
    shader.setLocalMatrix(matrix)
    return shader
}

// ==================== 白色展框风格 ====================

/**
 * 生成白色展框风格相框
 * 画布 = 照片 + 左右留白 + 顶部留白 + 底部文字带，照片按原始分辨率贴入不做缩放
 * @param source 原始图片 Bitmap
 * @param watermarkLines 水印文字（品牌 / 标语 / 参数）
 * @param mainScale 留白控制参数，值越小留白越厚
 * @param rotation 旋转角度（90 的倍数）
 * @param caption 需要特殊字体格式的文案行
 * @param unifyWatermark 是否统一各水印行的字体格式与字间距
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 */
private fun createWhiteMountFrame(source: Bitmap, watermarkLines: List<String>, mainScale: Float, rotation: Int, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()): Bitmap {
    // 照片尺寸按旋转后的宽高计算（展框不对照片做缩放）；旋转由画布变换完成，不再整图复制
    val swap = rotation % 180 != 0
    val photoW = (if (swap) source.height else source.width).toFloat()  // 照片宽度
    val photoH = (if (swap) source.width else source.height).toFloat()  // 照片高度

    // 以照片短边为留白基准，保证横图与竖图的边框厚度观感一致
    val shortSide = min(photoW, photoH)  // 照片短边长度

    // 留白系数：mainScale 每偏离默认值一档，边框等比变厚或变薄
    val padScale = ((1f - mainScale) / MOUNT_PAD_BASE).coerceIn(MOUNT_PAD_MIN, MOUNT_PAD_MAX)  // 留白缩放系数

    // 各方向留白（像素）
    val sidePad = shortSide * MOUNT_SIDE_RATIO * padScale  // 左右留白
    val topPad = shortSide * MOUNT_TOP_RATIO * padScale  // 顶部留白
    val bandH = shortSide * MOUNT_BOTTOM_RATIO * padScale  // 底部文字带高度

    // 画布尺寸 = 照片尺寸 + 留白（因此输出宽高比与原图不同）
    val W = (photoW + sidePad * 2f).roundToInt()  // 画布宽度（四舍五入，避免向下取整裁掉照片边缘）
    val H = (photoH + topPad + bandH).roundToInt()  // 画布高度

    // 创建画布 Bitmap 并铺纯白底色
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(Color.WHITE)

    // 照片在画布中的矩形区域（水平居中，上方留白薄、下方留白厚）
    val rect = RectF(sidePad, topPad, sidePad + photoW, topPad + photoH)

    // 先绘制照片下方的柔和投影，模糊半径与偏移量随照片尺寸等比缩放
    drawDropShadow(
        canvas,  // 主画布
        rect,  // 照片矩形
        0f,  // 展框为直角，圆角半径 0
        blur = (shortSide * MOUNT_SHADOW_BLUR_RATIO * padScale).coerceIn(8f, 64f),  // 模糊半径，限制上限以控制阴影离屏位图大小
        alpha = MOUNT_SHADOW_ALPHA,  // 投影透明度
        offsetY = shortSide * MOUNT_SHADOW_OFFSET_RATIO * padScale  // 投影下移量
    )

    // 按原始分辨率绘制照片（不做缩放，保留全部细节，边缘为硬边）
    // 旋转绕照片矩形中心进行：源图中心对齐矩形中心，转完恰好铺满矩形
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.save()
    canvas.rotate(rotation.toFloat(), rect.centerX(), rect.centerY())
    canvas.drawBitmap(source, rect.centerX() - source.width / 2f, rect.centerY() - source.height / 2f, paint)
    canvas.restore()

    // 在底部文字带内绘制三行黑色文字
    drawMountWatermark(canvas, W, topPad + photoH, bandH, watermarkLines, caption, unifyWatermark, customTypeface, watermark)

    return result
}

/**
 * 绘制展框底部文字带：品牌行（衬线斜体宽字距）、标语行、参数行；日期文案与时间同时开启时最多四行
 * @param bandTop 文字带顶部 Y 坐标
 * @param bandH 文字带高度
 * @param unifyWatermark 是否统一各行的字体格式与字间距
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 * @param watermark 用户可调的水印样式（字号倍数与墨色）
 */
private fun drawMountWatermark(canvas: Canvas, W: Int, bandTop: Float, bandH: Float, lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()) {
    // 无文字或文字带过窄时不绘制
    if (lines.isEmpty() || bandH <= 0f) return

    // 统一风格时的共用字体（存在文案则套用其斜体/加粗）
    val unified = unifiedTypeface(caption, customTypeface)

    // 创建文字画笔，展框文字默认纯黑、居中对齐；用户自定义墨色时整体换成所选颜色
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER  // 文字居中对齐
        color = watermark.inkOr(Color.BLACK)  // 墨色（默认黑）
    }

    // 画布水平中心 X 坐标
    val centerX = W / 2f

    // 末行是否拍摄时间行：日期文案位于倒数第二行时，末行为额外的时间行
    val lastIndex = lines.lastIndex  // 末行下标
    val captionIndex = caption?.let { c -> lines.indexOfLast { it == c.text } } ?: -1  // 日期文案所在下标
    val timeIndex = if (lines.size >= 3 && captionIndex == lastIndex - 1) lastIndex else -1  // 拍摄时间行下标

    // 逐行绘制
    for (i in lines.indices) {
        // 首行为品牌/标题行
        val isBrand = i == 0  // 是否标题行
        // 日期文案行：文本与文案一致时改用用户设置的字体格式
        val captionStyle = caption?.takeIf { it.text == lines[i] }?.style

        // 字号比例：标题最大，日期文案与参数行次之，拍摄时间最小，保证层级一致
        val sizeRatio = when {
            lines.size >= 4 -> MOUNT_FOUR_SIZE_RATIOS[i.coerceAtMost(MOUNT_FOUR_SIZE_RATIOS.lastIndex)]  // 四行版式使用紧凑比例（行数越界时钳制防崩溃）
            isBrand -> MOUNT_TEXT1_SIZE_RATIO  // 标题行
            i == timeIndex -> MOUNT_TIME_SIZE_RATIO  // 拍摄时间行
            i == captionIndex || i == lastIndex -> MOUNT_TEXT3_SIZE_RATIO  // 日期文案/参数行
            else -> MOUNT_TEXT2_SIZE_RATIO  // 标语行
        }

        // 行中心位置：三行版式按标题/内容/末行分布，四行版式使用紧凑比例
        val posRatio = when {
            lines.size == 1 -> 0.5f  // 单行垂直居中
            lines.size == 2 -> if (i == 0) MOUNT_TWO_LINE1_POS else MOUNT_TWO_LINE2_POS  // 两行版式
            lines.size == 3 -> when (i) {
                0 -> MOUNT_LINE1_POS  // 标题行
                1 -> MOUNT_LINE2_POS  // 内容行
                else -> MOUNT_LINE3_POS  // 末行
            }
            else -> MOUNT_FOUR_POS_RATIOS[i.coerceAtMost(MOUNT_FOUR_POS_RATIOS.lastIndex)]  // 四行版式
        }

        // 品牌行使用衬线粗斜体还原展框质感，标语与参数行跟随系统默认字体；
        // 日期文案行按用户设置叠加斜体/加粗；导入自定义字体后只替换字体家族，保留各行原有格式
        paint.typeface = when {
            unifyWatermark -> unified  // 统一风格：所有行共用字体
            captionStyle != null -> styledTypeface(customTypeface ?: Typeface.DEFAULT, captionStyle)  // 文案行自定义格式
            isBrand -> styledTypeface(customTypeface ?: Typeface.SERIF, BRAND_STYLE)  // 标题行：导入字体或衬线粗斜体
            customTypeface != null -> customTypeface  // 其他行使用导入字体
            else -> Typeface.DEFAULT  // 系统默认字体
        }

        // 字距：标语行最宽，标题行次之，内容、时间与参数行保持常规；统一风格时全部使用常规字距
        paint.letterSpacing = when {
            unifyWatermark -> MOUNT_TEXT3_SPACING  // 统一风格：所有行常规字距
            isBrand -> MOUNT_TEXT1_SPACING  // 标题行字距
            i == timeIndex || i == captionIndex || i == lastIndex -> MOUNT_TEXT3_SPACING  // 时间/文案/参数行常规字距
            else -> MOUNT_TEXT2_SPACING  // 标语行字距
        }

        // 字号按文字带高度等比计算，再叠加全局字号倍数与文案行自己的倍数
        paint.textSize = watermark.sizeOf(bandH * sizeRatio, captionStyle?.sizeScale ?: 1f)

        // 用字体度量把行的视觉中心对齐到目标位置，保证不同字号下仍居中
        val fm = paint.fontMetrics  // 字体度量
        val baseline = bandTop + bandH * posRatio - (fm.ascent + fm.descent) / 2f  // 基线 Y 坐标
        // letterSpacing 会在末字符后再追加一份间距，居中绘制时向右补偿半个字距
        val drawX = centerX + paint.letterSpacing * paint.textSize / 2f  // 该行绘制起点
        canvas.drawText(lines[i], drawX, baseline, paint)  // 绘制该行文字
    }
}

/**
 * 生成无框直出风格：不加背景也不加留白，照片按原始分辨率铺满画布，水印文字直接压在照片底部居中
 * @param source 原始图片 Bitmap
 * @param watermarkLines 水印文本（标题 / 日期文案 / 拍摄时间）
 * @param rotation 旋转角度（90 的倍数）
 * @param caption 需要特殊字体格式的文案行
 * @param unifyWatermark 是否统一各行的字体格式、字间距与透明度
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 */
private fun createOverlayFrame(source: Bitmap, watermarkLines: List<String>, rotation: Int, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()): Bitmap {
    // 画布尺寸等于旋转后的照片尺寸，输出与原图完全一致（无背景无边框）；旋转由画布变换完成
    val swap = rotation % 180 != 0
    val W = if (swap) source.height else source.width  // 画布宽度
    val H = if (swap) source.width else source.height  // 画布高度

    // 创建画布 Bitmap，并按 1:1 贴入照片避免二次缩放损失画质
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.save()
    canvas.rotate(rotation.toFloat(), W / 2f, H / 2f)
    canvas.drawBitmap(source, (W - source.width) / 2f, (H - source.height) / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
    canvas.restore()

    // 照片之上直接绘制底部居中的白色文字
    drawStackedWatermark(canvas, W, H, watermarkLines, caption, unifyWatermark, customTypeface, watermark = watermark)

    return result
}

/**
 * 水印画笔模板缓存：键为全部输入。手势期每帧绘制不再重复构造画笔/解析字体/设置投影；
 * 模板永不被改动，调用方拿到副本后可自由改对齐与字号。预览（主线程）与导出（IO）并发访问，同一把锁保护
 */
private val stackedPaintsCache = object : LinkedHashMap<List<Any?>, List<Paint>>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any?>, List<Paint>>): Boolean = size > 24
}

/**
 * 按行的角色准备底部堆叠水印的画笔：字号、字体、字距与透明度
 * 绘制与量高都走这里，保证「量出来的高度」与「画出来的高度」永远一致
 * @param shortSide 尺寸基准（画布短边像素）
 * @param inkColor 文字颜色
 * @param shadowColor 投影颜色，透明度为 0 时不加投影
 * @param watermark 用户可调的水印样式（字号倍数与墨色），墨色自定义时投影按所选色亮度自动取舍
 */
internal fun stackedWatermarkPaints(lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, shortSide: Float, inkColor: Int, shadowColor: Int, watermark: WatermarkStyle = WatermarkStyle()): List<Paint> {
    val key = listOf(lines, caption, unifyWatermark, customTypeface, shortSide, inkColor, shadowColor, watermark)
    val templates = synchronized(stackedPaintsCache) {
        stackedPaintsCache[key]
            ?: buildStackedWatermarkPaints(lines, caption, unifyWatermark, customTypeface, shortSide, inkColor, shadowColor, watermark)
                .also { stackedPaintsCache[key] = it }
    }
    // 副本交付：调用方的 textAlign/shrinkMarkToFit 改动不会污染缓存模板
    return templates.map { Paint(it) }
}

private fun buildStackedWatermarkPaints(lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, shortSide: Float, inkColor: Int, shadowColor: Int, watermark: WatermarkStyle): List<Paint> {
    // 柔和基础字体：细体无衬线，导入字体存在时以导入字体为准
    val base = overlayBaseTypeface(customTypeface)
    // 统一风格时的共用字体（存在文案则套用其斜体/加粗）
    val unified = styledTypeface(base, caption?.style ?: CaptionStyle())
    val shadowBlur = shortSide * OVERLAY_SHADOW_BLUR_RATIO  // 文字投影模糊半径
    val shadowOffset = shortSide * OVERLAY_SHADOW_OFFSET_RATIO  // 文字投影下移量
    val ink = watermark.inkOr(inkColor)          // 实际墨色：自定义优先，否则用调用方给的底色配套墨色
    val shadow = shadowForInk(watermark, shadowColor)  // 实际投影色

    // 末行是否拍摄时间行：日期文案位于倒数第二行时，末行为额外的时间行
    val lastIndex = lines.lastIndex  // 末行下标
    val captionIndex = caption?.let { c -> lines.indexOfLast { it == c.text } } ?: -1  // 日期文案所在下标
    val timeIndex = if (lines.size >= 3 && captionIndex == lastIndex - 1) lastIndex else -1  // 拍摄时间行下标

    // 逐行准备画笔，字号、字体、字距与透明度都由行的角色决定
    return lines.mapIndexed { i, line ->
        val isBrand = i == 0  // 首行为品牌/标题行
        // 日期文案行：文本与文案一致时改用用户设置的字体格式
        val captionStyle = caption?.takeIf { it.text == line }?.style
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER  // 底部居中排版
            color = ink  // 墨色（自定义优先，否则深底白字、浅底深字）
            // 字号比例：单行铺满时最大，其次日期文案与标题，时间与参数最小
            val sizeRatio = when {
                lines.size == 1 -> OVERLAY_TEXT_SINGLE_RATIO  // 单行版式
                i == captionIndex -> OVERLAY_TEXT2_SIZE_RATIO  // 日期文案行
                i == timeIndex -> OVERLAY_TEXT3_SIZE_RATIO  // 拍摄时间行
                isBrand -> OVERLAY_TEXT1_SIZE_RATIO  // 标题行
                else -> OVERLAY_TEXT3_SIZE_RATIO  // 参数行
            }
            // 字号 = 短边基准字号 × 全局字号倍数 ×（文案行自带倍数）
            textSize = watermark.sizeOf(shortSide * sizeRatio, captionStyle?.sizeScale ?: 1f)
            typeface = when {
                unifyWatermark -> unified  // 统一风格：所有行共用字体
                captionStyle != null -> styledTypeface(base, captionStyle)  // 文案行自定义格式
                else -> base  // 其余行使用柔和基础字体（导入字体或系统细体）
            }
            letterSpacing = when {
                unifyWatermark -> OVERLAY_TEXT_SPACING  // 统一风格：所有行常规字距
                isBrand -> OVERLAY_TITLE_SPACING  // 标题行宽字距
                else -> OVERLAY_TEXT_SPACING  // 其余行常规字距
            }
            val rowAlpha = when {
                unifyWatermark -> OVERLAY_ALPHA_UNIFIED  // 统一风格：所有行同透明度
                i == captionIndex -> OVERLAY_ALPHA_CAPTION  // 日期文案最实
                isBrand -> OVERLAY_ALPHA_BRAND  // 标题行次之
                else -> OVERLAY_ALPHA_SECONDARY  // 时间与参数行略淡
            }
            // 自定义墨色自带透明度：与行透明度相乘而非整体覆盖，半透明墨色才真正生效
            alpha = if (watermark.ink != null) Color.alpha(ink) * rowAlpha / 255 else rowAlpha
            // 柔和投影：照片亮暗不可控时靠晕染保证可读；投影完全透明则跳过（浅色底板无需投影）
            if (Color.alpha(shadow) > 0) {
                setShadowLayer(shadowBlur, 0f, shadowOffset, shadow)
            }
        }
    }
}

/**
 * 量出底部堆叠水印从画布底边到最高一行文字顶边的距离（像素）
 * 与 drawStackedWatermark 用同一套画笔和同一套自下而上的排布公式，所以量出的高度即实际占用高度
 * 拼图据此只留刚好够的色带，避免照片与文字之间出现大片空白
 * @param H 画布高度像素
 * @param shortSide 尺寸基准（画布短边像素）
 * @param watermark 用户可调的水印样式：字号倍数会影响量出的高度，必须与绘制端同源
 * @return 水印占用的像素高度；无文字时返回 0
 */
internal fun measureStackedWatermarkHeight(H: Int, W: Int, lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, shortSide: Float, watermark: WatermarkStyle = WatermarkStyle()): Float {
    if (lines.isEmpty()) return 0f  // 没有文字就不占位
    val bottomPad = shortSide * OVERLAY_BOTTOM_PAD_RATIO  // 文字区距底边的留白
    val lineGap = shortSide * OVERLAY_LINE_GAP_RATIO  // 行间距
    val paints = stackedWatermarkPaints(lines, caption, unifyWatermark, customTypeface, shortSide, Color.WHITE, Color.TRANSPARENT, watermark)
    shrinkMarkToFit(paints, lines, W - bottomPad * 2f)  // 与绘制端同一套宽度适配，量出的高度才等于画出的高度
    var nextBottom = H - bottomPad  // 上一行（更靠下）的顶边位置
    for (i in paints.indices.reversed()) {
        if (lines[i].isEmpty()) continue  // 空行与绘制端同样跳过，不计入高度
        val fm = paints[i].fontMetrics  // 字体度量
        val baseline = nextBottom - fm.descent  // 让行底对齐到 nextBottom 的基线
        nextBottom = baseline + fm.ascent - lineGap  // 顶边减去行距即为再上一行的可用底边
    }
    // 循环末尾多减了一个行距，回到最高行的顶边后再算距底高度
    return (H - (nextBottom + lineGap)).coerceAtLeast(0f)
}

/**
 * 绘制底部居中堆叠的水印文字：各行自下向上排布，字号与透明度按行的角色分层
 * 无框风格与拼图共用这一套排版，差别只在墨色与投影（浅色底板用深色墨、无需投影）
 * @param inkColor 文字颜色
 * @param shadowColor 投影颜色，透明度为 0 时不绘制投影
 * @param unifyWatermark 是否统一各行的字体格式、字间距与透明度
 * @param customTypeface 用户导入的字体，null 表示使用系统细体
 * @param watermark 用户可调的水印样式（字号倍数与墨色）
 */
internal fun drawStackedWatermark(canvas: Canvas, W: Int, H: Int, lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, inkColor: Int = Color.WHITE, shadowColor: Int = Color.argb(OVERLAY_SHADOW_ALPHA, 0, 0, 0), watermark: WatermarkStyle = WatermarkStyle()) {
    // 无文字时不绘制
    if (lines.isEmpty()) return

    // 画布短边为尺寸基准，保证横图与竖图的文字大小观感一致
    val shortSide = min(W.toFloat(), H.toFloat())  // 画布短边长度
    val bottomPad = shortSide * OVERLAY_BOTTOM_PAD_RATIO  // 文字区距底边的留白
    val lineGap = shortSide * OVERLAY_LINE_GAP_RATIO  // 行间距
    val paints = stackedWatermarkPaints(lines, caption, unifyWatermark, customTypeface, shortSide, inkColor, shadowColor, watermark)
    shrinkMarkToFit(paints, lines, W - bottomPad * 2f)  // 超长行整块等比缩小，不再画出画布被裁掉尾字

    // 自底向上排布：末行贴住底部留白，其余行按各自行高依次上移
    var nextBottom = H - bottomPad  // 上一行（更靠下）的顶边位置
    for (i in paints.indices.reversed()) {
        val paint = paints[i]
        if (lines[i].isEmpty()) continue  // 空行只占位不绘制
        val fm = paint.fontMetrics  // 字体度量
        val baseline = nextBottom - fm.descent  // 让行底对齐到 nextBottom 的基线
        // letterSpacing 会在末字符后再追加一份间距，居中绘制时向右补偿半个字距
        val drawX = W / 2f + paint.letterSpacing * paint.textSize / 2f
        canvas.drawText(lines[i], drawX, baseline, paint)  // 绘制该行文字
        nextBottom = baseline + fm.ascent - lineGap  // 上一行的顶边位置
    }
}

/**
 * 生成指定风格的小尺寸相框图，用于界面风格预览条
 * 先等比缩小原图再走同一套渲染逻辑，保证缩略图与成图版式一致
 * @param caption 需要特殊字体格式的文案行
 * @param unifyWatermark 是否统一各水印行的风格
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 * @param maxSide 缩略图最长边像素
 */
fun createStyleThumb(source: Bitmap, style: FrameStyle, watermarkLines: List<String>, bgAlpha: Int, mainScale: Float, rotation: Int, caption: CaptionLine? = null, unifyWatermark: Boolean = false, customTypeface: Typeface? = null, maxSide: Int = THUMB_MAX_SIDE, watermark: WatermarkStyle = WatermarkStyle()): Bitmap {
    // 先按旋转后的尺寸计算缩放比例（90/270 会交换宽高）
    val swap = rotation % 180 != 0  // 是否交换宽高
    val rotatedW = if (swap) source.height else source.width  // 旋转后宽
    val rotatedH = if (swap) source.width else source.height  // 旋转后高

    // 计算等比缩放系数，长边不超过 maxSide
    val scale = maxSide.toFloat() / max(rotatedW, rotatedH)  // 缩放系数

    // 缩放系数不小于 1 时不缩小，直接复用原图
    val small = if (scale >= 1f) {
        source  // 图本身已足够小，直接使用
    } else {
        // 用 Matrix 等比缩小到位图（新对象，需在使用后回收）
        val matrix = Matrix().apply { setScale(scale, scale) }  // 缩放矩阵
        Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)  // 生成缩小图
    }

    // 走正式渲染流程生成小图
    val thumb = createFrame(small, watermarkLines, style, bgAlpha, mainScale, rotation, caption, unifyWatermark, customTypeface, watermark)

    // 回收临时缩放图
    if (small !== source) small.recycle()

    return thumb
}

// ==================== 暗色底板风格 ====================

/**
 * 生成暗色底板风格相框
 * 画布尺寸等于原图尺寸，背景由照片均色压暗得到，照片居中偏上、带圆角与柔和投影
 * 照片缩放与白框共用同一套留白系数映射：mainScale 越小留白越厚、照片越小，照片始终等比完整显示不裁切
 * @param source 原始图片 Bitmap
 * @param watermarkLines 水印文本三段：品牌 / 型号 / 参数（品牌与型号同处一行混排）
 * @param mainScale 留白控制参数，值越小留白越厚
 * @param rotation 旋转角度（90 的倍数）
 * @param caption 需要特殊字体格式的文案行
 * @param unifyWatermark 是否统一两行文字的字体格式与颜色
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 */
private fun createDarkPlateFrame(source: Bitmap, watermarkLines: List<String>, mainScale: Float, rotation: Int, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()): Bitmap {
    // 画布尺寸等于旋转后的原图尺寸；旋转由着色器矩阵完成，不再整图复制
    val swap = rotation % 180 != 0
    val W = if (swap) source.height else source.width  // 画布宽度
    val H = if (swap) source.width else source.height  // 画布高度

    // 创建画布 Bitmap
    val result = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)

    // 背景层：取照片平均色并压暗到目标亮度，使底板色调跟随照片
    canvas.drawColor(darkenToTargetLuma(averageColor(source), DARK_TARGET_LUMA))  // 均色与旋转无关，直接用源图

    // 以画布短边为留白基准，与白框一致，保证横图与竖图的留白观感相同
    val shortSide = min(W.toFloat(), H.toFloat())  // 画布短边长度

    // 留白系数：与白框共用同一套 mainScale 映射，两种风格的缩放手感完全一致
    val padScale = ((1f - mainScale) / MOUNT_PAD_BASE).coerceIn(MOUNT_PAD_MIN, MOUNT_PAD_MAX)  // 留白缩放系数

    // 上边距与文字带厚度都随留白系数等比缩放
    val topPad = shortSide * DARK_TOP_RATIO * padScale  // 照片上边距
    val bandH = shortSide * DARK_BAND_RATIO * padScale  // 底部文字带高度

    // 照片高度恰好铺满上边距与文字带之间的区域，宽度按原图宽高比推导，无需钳制也不会越界
    val photoH = H - topPad - bandH  // 照片高度
    val photoW = photoH * W.toFloat() / H.toFloat()  // 照片宽度（等比缩放，不裁切不拉伸）

    // 水平居中，顶边贴在上边距处
    val offsetX = (W - photoW) / 2f  // X 轴偏移
    val offsetY = topPad  // Y 轴偏移：固定上边距

    // 照片矩形与圆角半径（短边比例）
    val rect = RectF(offsetX, offsetY, offsetX + photoW, offsetY + photoH)  // 照片区域
    val rectShortSide = min(photoW, photoH)  // 照片短边
    val cornerRadius = rectShortSide * DARK_CORNER_RATIO  // 圆角半径

    // 先绘制照片下方的柔和投影
    drawDropShadow(
        canvas,  // 主画布
        rect,  // 照片矩形
        cornerRadius,  // 与照片一致的圆角
        blur = rectShortSide * DARK_SHADOW_BLUR_RATIO,  // 模糊半径
        alpha = DARK_SHADOW_ALPHA,  // 投影透明度
        offsetY = rectShortSide * DARK_SHADOW_OFFSET_RATIO  // 投影下移量
    )

    // 绘制圆角照片（整图等比缩放后贴入，直接画在主画布，不做边缘羽化）
    drawRoundedImage(canvas, source, rect, cornerRadius, rotation)

    // 在照片下方的文字带内绘制两行浅色文字
    drawPlateWatermark(canvas, W, H, topPad + photoH, watermarkLines, caption, unifyWatermark, customTypeface, watermark)

    return result
}

/**
 * 绘制圆角照片：用 BitmapShader 把原图完整映射到圆角矩形，不做羽化
 * 着色器坐标需先缩放再平移到矩形原点，否则原图会从画布原点开始取样导致画面被截取
 */
private fun drawRoundedImage(canvas: Canvas, source: Bitmap, rect: RectF, cornerRadius: Float, rotation: Int = 0) {
    // 抗锯齿只管几何边缘；BitmapShader 的采样质量由 FILTER_BITMAP_FLAG 控制，
    // 不开的话全分辨率照片缩进圆角矩形时细纹理会出锯齿/摩尔纹
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    // 着色器矩阵含旋转与缩放，边缘裁切不外铺
    paint.shader = rotatedShader(source, rect, rotation)
    // 绘制圆角矩形，一次成型无需离屏位图
    canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
}

/**
 * 绘制暗色底板文字：第1行品牌（衬线粗斜体）与型号（系统字体）混排并整体居中，第2行为拍摄参数
 * @param photoBottom 照片底边 Y 坐标，文字带为照片底边到画布底边之间的区域
 * @param unifyWatermark 是否统一两行文字的字体格式与颜色
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 */
private fun drawPlateWatermark(canvas: Canvas, W: Int, H: Int, photoBottom: Float, lines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()) {
    // 文字带高度：照片底边到画布底边
    val bandH = H - photoBottom  // 文字带高度
    if (bandH <= 0f) return  // 照片铺满时没有地方放文字

    // 三段文本：品牌、型号、参数；第四段为日期文案与时间同开时的时间行
    val brand = lines.getOrElse(0) { "" }  // 品牌段
    val model = lines.getOrElse(1) { "" }  // 型号段
    val params = lines.getOrElse(2) { "" }  // 参数段
    val timeText = lines.getOrElse(3) { "" }  // 单独成行的拍摄时间（可选）
    if (brand.isEmpty() && model.isEmpty() && params.isEmpty()) return  // 无内容直接返回

    // 存在时间行时整体上移前两行，为第三行留出空间
    val hasTime = timeText.isNotEmpty()  // 是否需要三行版式
    val line1Pos = if (hasTime) DARK_LINE1_POS_3 else DARK_LINE1_POS  // 品牌行位置
    val line2Pos = if (hasTime) DARK_LINE2_POS_3 else DARK_LINE2_POS  // 参数行位置

    // 画布水平中心
    val centerX = W / 2f

    // 统一风格时的共用字体（存在文案则套用其斜体/加粗）
    val unified = unifiedTypeface(caption, customTypeface)

    // 品牌画笔：衬线粗斜体，浅色保证可读；统一风格或导入字体时替换字体家族
    val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT  // 分段左对齐绘制，便于整行居中
        typeface = if (unifyWatermark) unified else styledTypeface(customTypeface ?: Typeface.SERIF, BRAND_STYLE)  // 统一字体或标题格式
        color = watermark.inkOr(DARK_TEXT_BRAND_COLOR)  // 浅灰白（自定义墨色时统一换色）
        textSize = watermark.sizeOf(bandH * DARK_TEXT1_SIZE_RATIO)  // 字号按带高计算，再叠全局倍数
    }
    // 型号画笔：跟随系统默认字体，与品牌同字号同基线；统一风格或导入字体时同字体
    val modelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT  // 分段左对齐
        typeface = if (unifyWatermark) unified else customTypeface ?: Typeface.DEFAULT  // 统一字体或系统默认字体
        color = watermark.inkOr(DARK_TEXT_BRAND_COLOR)  // 与品牌同色；自定义墨色时同样响应，避免一行字两种颜色
        textSize = brandPaint.textSize  // 同字号
    }

    // 分别测量两段宽度与中间空格，得到整行总宽以便居中
    val spaceWidth = brandPaint.measureText(" ")  // 空格宽度
    val brandWidth = brandPaint.measureText(brand)  // 品牌段宽度
    val modelWidth = if (model.isEmpty()) 0f else modelPaint.measureText(model)  // 型号段宽度
    val gap = if (model.isEmpty()) 0f else spaceWidth  // 两段之间的空格
    val totalWidth = brandWidth + gap + modelWidth  // 整行宽度

    // 第1行基线：按字体度量把行的视觉中心对齐到品牌行位置处
    val fm = brandPaint.fontMetrics  // 字体度量
    val baseline1 = photoBottom + bandH * line1Pos - (fm.ascent + fm.descent) / 2f  // 第1行基线

    // 从整行左端开始依次绘制两段
    var x = centerX - totalWidth / 2f  // 当前绘制起点
    if (brand.isNotEmpty()) {
        canvas.drawText(brand, x, baseline1, brandPaint)  // 品牌段
        x += brandWidth + gap  // 前进到型号段起点
    }
    if (model.isNotEmpty()) {
        canvas.drawText(model, x, baseline1, modelPaint)  // 型号段
    }

    // 第2行：拍摄参数 / 日期文案，居中对齐、颜色更暗以拉开层次
    if (params.isNotEmpty()) {
        // 日期文案行：文本与文案一致时改用用户设置的字体格式
        val captionStyle = caption?.takeIf { it.text == params }?.style
        val paramsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER  // 整行居中
            // 文案行用自定义格式，其余跟随系统默认字体；统一风格时共用字体；导入字体时替换字体家族
            typeface = when {
                unifyWatermark -> unified  // 统一风格：所有行共用字体
                captionStyle != null -> styledTypeface(customTypeface ?: Typeface.DEFAULT, captionStyle)  // 文案行自定义格式
                customTypeface != null -> customTypeface  // 其他行使用导入字体
                else -> Typeface.DEFAULT  // 系统默认字体
            }
            color = watermark.inkOr(if (unifyWatermark) DARK_TEXT_BRAND_COLOR else DARK_TEXT_PARAMS_COLOR)  // 统一风格时与品牌行同色
            textSize = watermark.sizeOf(bandH * DARK_TEXT2_SIZE_RATIO, captionStyle?.sizeScale ?: 1f)  // 字号按带高计算，叠全局倍数与文案行倍数
        }
        val fm2 = paramsPaint.fontMetrics  // 参数行字体度量
        val baseline2 = photoBottom + bandH * line2Pos - (fm2.ascent + fm2.descent) / 2f  // 第2行基线
        canvas.drawText(params, centerX, baseline2, paramsPaint)  // 绘制参数行
    }

    // 第3行：拍摄时间（日期文案与时间同时开启时），居中对齐
    if (hasTime) {
        val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER  // 整行居中
            typeface = if (unifyWatermark) unified else customTypeface ?: Typeface.DEFAULT  // 统一字体或系统默认字体
            color = watermark.inkOr(if (unifyWatermark) DARK_TEXT_BRAND_COLOR else DARK_TEXT_PARAMS_COLOR)  // 统一风格时与品牌行同色
            textSize = watermark.sizeOf(bandH * DARK_TEXT3_SIZE_RATIO)  // 字号按带高计算，再叠全局倍数
        }
        val fm3 = timePaint.fontMetrics  // 时间行字体度量
        val baseline3 = photoBottom + bandH * DARK_LINE3_POS_3 - (fm3.ascent + fm3.descent) / 2f  // 第3行基线
        canvas.drawText(timeText, centerX, baseline3, timePaint)  // 绘制时间行
    }
}

/**
 * 计算位图的平均颜色：先缩到小尺寸再逐像素求均值，避免全图扫描
 */
private fun averageColor(source: Bitmap): Int {
    // 等比缩小到固定小尺寸，缩放过程本身即是一次面积平均
    val small = Bitmap.createScaledBitmap(source, DARK_AVG_SAMPLE_SIZE, DARK_AVG_SAMPLE_SIZE, true)
    // 一次批量读取全部像素，避免 1024 次 getPixel 的 JNI 往返
    val pixels = IntArray(DARK_AVG_SAMPLE_SIZE * DARK_AVG_SAMPLE_SIZE)
    small.getPixels(pixels, 0, DARK_AVG_SAMPLE_SIZE, 0, 0, DARK_AVG_SAMPLE_SIZE, DARK_AVG_SAMPLE_SIZE)
    var r = 0L  // 红通道累加
    var g = 0L  // 绿通道累加
    var b = 0L  // 蓝通道累加
    // 累加全部像素
    for (c in pixels) {
        r += Color.red(c)  // 累加红
        g += Color.green(c)  // 累加绿
        b += Color.blue(c)  // 累加蓝
    }
    // 回收临时小图
    if (small !== source) small.recycle()

    // 求均值并组装颜色
    val n = (DARK_AVG_SAMPLE_SIZE * DARK_AVG_SAMPLE_SIZE).toLong()  // 像素总数
    return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
}

/**
 * 把颜色等比压暗到目标亮度，保留色相与饱和度倾向
 * @param targetLuma 目标亮度 (0-255)
 */
private fun darkenToTargetLuma(color: Int, targetLuma: Int): Int {
    // 当前亮度（Rec.601 加权）
    val luma = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
    // 纯黑照片无法再暗化，直接返回深灰
    if (luma < 1f) return Color.rgb(8, 8, 8)
    // 缩放系数：把亮度压到目标值，上限 1 表示不提亮
    val factor = (targetLuma / luma).coerceIn(0.02, 1.0)  // 缩放系数在 Double 域内夹紧
    // 三通道等比缩放并限制在合法范围
    return Color.rgb(
        (Color.red(color) * factor).toInt().coerceIn(0, 255),  // 红通道
        (Color.green(color) * factor).toInt().coerceIn(0, 255),  // 绿通道
        (Color.blue(color) * factor).toInt().coerceIn(0, 255)  // 蓝通道
    )
}

// ==================== 第1层：模糊背景 ====================

/**
 * 绘制模糊背景
 * 原图先降采样成长边 BG_BLUR_SAMPLES 的极小图，再拉回画布尺寸铺满并整体半透明，得到"背景虚化"的观感
 * @param W 画布宽度
 * @param H 画布高度
 * @param bgAlpha 背景透明度 (0-255)
 */
private fun drawBlurredBackground(canvas: Canvas, source: Bitmap, W: Int, H: Int, bgAlpha: Int, rotation: Int = 0) {
    // 降采样尺寸按源图自身朝向归一，旋转后小图宽高比恰好与画布一致
    val srcLong = max(source.width, source.height)                                // 源图长边
    val smallW = (source.width * BG_BLUR_SAMPLES / srcLong).coerceAtLeast(1)      // 采样图宽（保住画幅宽高比）
    val smallH = (source.height * BG_BLUR_SAMPLES / srcLong).coerceAtLeast(1)     // 采样图高
    // filter=true 让缩小时做面积平均，这一步已经把细节抹平了，放大只需双线性插值摊成连续色块
    var small = Bitmap.createScaledBitmap(source, smallW, smallH, true)
    // 旋转几百像素的极小图成本可忽略，远比整图旋转副本便宜
    if (rotation % 360 != 0) {
        val rotated = rotateBitmap(small, rotation)
        if (rotated !== small) small.recycle()
        small = rotated
    }
    // FILTER_BITMAP_FLAG 必须开：否则极小图放大绘制会得到硬边马赛克而不是虚化
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.alpha = bgAlpha                                                         // 背景整体半透明，压住亮度
    canvas.drawBitmap(small, null, RectF(0f, 0f, W.toFloat(), H.toFloat()), paint)  // 铺满画布
    if (small !== source) small.recycle()                                         // 采样图是一次性的，用完回收
}

// ==================== 第2层：主体图片 ====================

/**
 * 绘制主体图片
 * 按 mainScale 缩放，在画布中居中显示，带圆角和柔和投影阴影
 * @param W 画布宽度（= 原图宽度）
 * @param H 画布高度（= 原图高度）
 * @param mainScale 主体图缩放比例 (0-1)
 */
private fun drawMainImage(canvas: Canvas, source: Bitmap, W: Int, H: Int, mainScale: Float, rotation: Int = 0) {
    // 抗锯齿 + 双线性过滤：BitmapShader 缩放绘制不开 FILTER_BITMAP_FLAG 会出摩尔纹
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // 计算主体图尺寸：原图 × mainScale
    val mainW = (W * mainScale).toFloat()  // 主体图宽度 = 画布宽 × mainScale
    val mainH = (H * mainScale).toFloat()  // 主体图高度 = 画布高 × mainScale

    // 计算居中偏移量（四周边距相等）
    val offsetX = (W - mainW) / 2f  // X 轴偏移：(画布宽 - 主体宽) / 2
    val offsetY = (H - mainH) / 2f  // Y 轴偏移：(画布高 - 主体高) / 2

    // 计算圆角半径：主体图短边的 4%
    val cornerRadius = min(mainW, mainH) * CORNER_RADIUS_RATIO

    // 创建主体图的矩形区域
    val rect = RectF(offsetX, offsetY, offsetX + mainW, offsetY + mainH)

    // 步骤1：先绘制投影阴影（在主体图下方）
    drawDropShadow(canvas, rect, cornerRadius)

    // 步骤2：在离屏 Bitmap 上绘制圆角主体图 + 边缘羽化
    val layerW = mainW.toInt().coerceAtLeast(1)  // 防御极小 mainScale 产生 0 尺寸位图
    val layerH = mainH.toInt().coerceAtLeast(1)
    val layerBmp = Bitmap.createBitmap(layerW, layerH, Bitmap.Config.ARGB_8888)
    val layerCanvas = Canvas(layerBmp)

    // 2a: 用 BitmapShader 绘制圆角矩形图片（矩阵含旋转；离屏画布坐标从 0 起，矩形取原点）
    paint.shader = rotatedShader(source, RectF(0f, 0f, mainW, mainH), rotation)

    val localRect = RectF(0f, 0f, mainW, mainH)
    layerCanvas.drawRoundRect(localRect, cornerRadius, cornerRadius, paint)

    // 2b: 使用 BlurMaskFilter + PorterDuff.DST_IN 实现边缘羽化
    // 绘制一个略向内缩的圆角矩形遮罩并模糊其边缘，保持矩形形状，仅四边柔和淡出
    val feather = min(min(mainW, mainH) * EDGE_FEATHER_RATIO, 100f)  // 羽化宽度（BlurMaskFilter 半径上限约 128）
    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)  // 保留重叠部分，透明区域擦除
        maskFilter = BlurMaskFilter(feather, BlurMaskFilter.Blur.NORMAL)  // 模糊遮罩边缘
    }
    // 遮罩向内缩半个羽化宽度，使图片边界处透明度趋近 0，消除硬边
    val half = feather / 2f
    val maskRect = RectF(half, half, mainW - half, mainH - half)
    layerCanvas.drawRoundRect(maskRect, cornerRadius, cornerRadius, maskPaint)

    // 步骤3：将带羽化效果的图片绘制到主画布
    canvas.drawBitmap(layerBmp, offsetX, offsetY, null)
    layerBmp.recycle()
}

/**
 * 绘制柔和投影阴影
 * 使用离屏 Bitmap + BlurMaskFilter 实现高斯模糊阴影
 * @param blur 模糊半径（像素）
 * @param alpha 阴影透明度 (0-255)
 * @param offsetY 阴影 Y 轴偏移量（像素）
 */
private fun drawDropShadow(
    canvas: Canvas,
    rect: RectF,
    cornerRadius: Float,
    blur: Float = SHADOW_BLUR_RADIUS,
    alpha: Int = SHADOW_ALPHA,
    offsetY: Float = SHADOW_OFFSET_Y
) {
    // 阴影 Bitmap 需要比主体图大，留出模糊扩散空间（按模糊半径的 3 倍估算，另加原默认余量）
    val padding = (blur * 3f).toInt() + 8  // 阴影扩散边距（像素）
    val shadowW = rect.width().toInt() + padding * 2  // 阴影 Bitmap 宽度
    val shadowH = rect.height().toInt() + padding * 2  // 阴影 Bitmap 高度

    // 阴影是低频内容：按缩放因子离屏渲染再放大回原尺寸，观感无损，
    // 4096 照片的阴影位图从约 80MB 降到约 1MB，模糊计算量也同比下降
    val s = min(1f, SHADOW_RENDER_MAX_SIDE / max(shadowW, shadowH).toFloat())
    val bmpW = (shadowW * s).toInt().coerceAtLeast(1)
    val bmpH = (shadowH * s).toInt().coerceAtLeast(1)
    val shadowBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    val shadowCanvas = Canvas(shadowBmp)  // 创建离屏画布

    // 创建阴影画笔，设置模糊效果
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, 0, 0, 0)  // 半透明黑色
        maskFilter = BlurMaskFilter((blur * s).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)  // 模糊半径同比例缩小
    }

    // 在离屏画布中心绘制圆角矩形（作为阴影形状）
    val localRect = RectF(
        padding * s,  // 左边距
        padding * s,  // 上边距
        (padding + rect.width()) * s,  // 右边距
        (padding + rect.height()) * s  // 下边距
    )
    shadowCanvas.drawRoundRect(localRect, cornerRadius * s, cornerRadius * s, shadowPaint)

    // 将阴影绘制到主画布（带 Y 轴偏移，模拟光源从上方照射）
    val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)  // 放大回原尺寸需双线性过滤
    canvas.save()  // 保存画布状态
    canvas.translate(
        rect.left - padding,  // X 轴对齐到主体图左边
        rect.top - padding + offsetY  // Y 轴对齐并向下偏移
    )
    canvas.drawBitmap(shadowBmp, null, RectF(0f, 0f, shadowW.toFloat(), shadowH.toFloat()), drawPaint)  // 放大回原尺寸
    canvas.restore()  // 恢复画布状态
    shadowBmp.recycle()  // 回收阴影 Bitmap
}

// ==================== 第3层：水印文字 ====================

/**
 * 绘制水印文字
 * 在主体图底边与画布底边之间的边框区域内居中显示
 * @param unifyWatermark 是否统一两行文字的字体格式与透明度
 * @param customTypeface 用户导入的字体，null 表示使用系统字体
 * @param watermark 用户可调的水印样式（字号倍数与墨色）
 */
private fun drawWatermarkText(canvas: Canvas, W: Int, H: Int, lines: List<String>, mainScale: Float, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, watermark: WatermarkStyle = WatermarkStyle()) {
    // 如果没有水印文字，直接返回
    if (lines.isEmpty()) return

    // 统一风格时的共用字体（存在文案则套用其斜体/加粗）
    val unified = unifiedTypeface(caption, customTypeface)

    // 计算主体图底边位置（与 drawMainImage 保持一致）
    val mainH = (H * mainScale).toFloat()  // 主体图高度
    val mainBottom = (H - mainH) / 2f + mainH  // 主体图底边 Y 坐标

    // 边框区域：主体图底边 → 画布底边
    val borderH = H - mainBottom  // 边框区域高度
    val borderCenterY = mainBottom + borderH / 2f  // 边框区域垂直中心
    val centerX = W / 2f  // 画布水平中心 X 坐标

    // 文字投影随边框高度等比：固定 2px 在 4096 导出下等于没有投影
    val shadowBlur = (borderH * 0.02f).coerceAtLeast(1f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER  // 文字居中对齐
        typeface = Typeface.DEFAULT  // 跟随系统默认字体
        setShadowLayer(shadowBlur, 0f, shadowBlur / 2f, Color.argb(100, 0, 0, 0))
    }

    if (lines.size == 1) {
        // 单行水印：在边框区域垂直居中；若该行是日期文案则应用自定义格式
        val captionStyle = caption?.takeIf { it.text == lines[0] }?.style
        paint.typeface = when {
            unifyWatermark -> unified  // 统一风格：所有行共用字体
            captionStyle != null -> styledTypeface(customTypeface ?: Typeface.DEFAULT, captionStyle)  // 文案行自定义格式
            customTypeface != null -> customTypeface  // 单行水印使用导入字体
            else -> Typeface.DEFAULT  // 系统默认字体
        }
        paint.textSize = watermark.sizeOf(borderH * 0.3f, captionStyle?.sizeScale ?: 1f)  // 字号：边框高度的 30%，再叠全局倍数与文案行倍数
        paint.color = watermark.inkOr(Color.WHITE)  // 白色文字（自定义墨色时替换）
        // 自定义墨色自带透明度：与行透明度相乘而非整体覆盖
        paint.alpha = if (watermark.ink != null) Color.alpha(watermark.ink) * 200 / 255 else 200
        // 用字体度量居中，与多行分支同一套公式，不同字体下不再偏移
        val fm = paint.fontMetrics
        val textY = borderCenterY - (fm.ascent + fm.descent) / 2f
        canvas.drawText(lines[0], centerX, textY, paint)  // 绘制文字
    } else {
        // 双行/三行水印：第1行标题，第2行参数/日期文案，第3行（可选）单独成行的拍摄时间
        val threeRows = lines.size >= 3  // 是否三行版式
        // 各行字号占边框高度的比例：无论两行还是三行都按标题 > 参数（文案）> 时间递减，与白框、暗色同一套层级
        val sizeRatios = if (threeRows) floatArrayOf(0.22f, 0.20f, 0.17f) else floatArrayOf(0.34f, 0.24f)
        // 各行中心相对边框中心的偏移比例：三行等距分布并整体略向下，避免标题贴住照片底边
        val posOffsets = if (threeRows) floatArrayOf(-0.28f, 0.04f, 0.36f) else floatArrayOf(-0.1f, 0.3f)
        // 各行透明度：标题略淡，日期文案最实，时间为辅助信息略淡
        val alphas = if (threeRows) intArrayOf(180, 240, 190) else intArrayOf(170, 240)

        // 逐行绘制，日期文案行按用户设置应用字体格式
        lines.forEachIndexed { index, line ->
            // 公开 API 可能传入超出版式的行数：下标钳制防数组越界
            val row = index.coerceAtMost(sizeRatios.lastIndex)
            val rowStyle = caption?.takeIf { it.text == line }?.style  // 该行是否为日期文案
            paint.typeface = when {
                unifyWatermark -> unified  // 统一风格：所有行共用字体
                rowStyle != null -> styledTypeface(customTypeface ?: Typeface.DEFAULT, rowStyle)  // 文案行自定义格式
                customTypeface != null -> customTypeface  // 其他行使用导入字体
                else -> Typeface.DEFAULT  // 系统默认字体
            }
            paint.textSize = watermark.sizeOf(borderH * sizeRatios[row], rowStyle?.sizeScale ?: 1f)  // 字号按边框高度计算，再叠全局倍数
            paint.color = watermark.inkOr(Color.WHITE)  // 白色文字（自定义墨色时替换）
            val rowAlpha = if (unifyWatermark) 240 else alphas[row.coerceAtMost(alphas.lastIndex)]  // 统一风格时所有行同透明度
            paint.alpha = if (watermark.ink != null) Color.alpha(watermark.ink) * rowAlpha / 255 else rowAlpha
            // 用字体度量把行的视觉中心对齐到目标位置，避免不同字号下基线偏差
            val fm = paint.fontMetrics  // 字体度量
            val textY = borderCenterY + borderH * posOffsets[row.coerceAtMost(posOffsets.lastIndex)] - (fm.ascent + fm.descent) / 2f  // 该行基线 Y 坐标
            canvas.drawText(line, centerX, textY, paint)  // 绘制该行文字
        }
    }
}

// ==================== 图片保存见 ImageSaver.kt ====================
// saveComposedImage / saveToGallery / saveToTreeDir / ExportFormat 已拆分至独立文件，
// 本文件只负责相框合成渲染。
