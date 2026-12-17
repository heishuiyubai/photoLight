package com.hongwu.light

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/**
 * 应用偏好统一存取：水印/日期文案/字体设置 + 自定义保存目录与导出文件名前缀
 * 原 WatermarkPrefs 与 SaveLocationPrefs 两个对象共用同一个 SharedPreferences
 * 文件却各自定义实例入口，现已合并为单一入口，避免键名冲突与重复的 prefs() 样板。
 * 命名约定：按配置分槽的键用 slotKey() 生成，如 day_count_start_1。
 */
object AppPrefs {

    /** SharedPreferences 文件名 */
    private const val PREFS_NAME = "frame_prefs"

    /** 日志标签 */
    private const val TAG = "AppPrefs"

    /** 日期文案配置数量：设置页提供三个可选配置 */
    const val CAPTION_PRESET_COUNT = 3

    // -------- 水印与日期文案 --------

    /** 是否展示拍摄时间的键，未写入时默认关闭 */
    private const val KEY_SHOW_SHOT_TIME = "show_shot_time"

    /** 是否启用日期文案（天数计数）的键，默认关闭 */
    private const val KEY_DAY_COUNT_ENABLED = "day_count_enabled"

    /** 日期文案配置起始时间（epochDay）的键前缀，-1 表示未设置 */
    private const val KEY_DAY_COUNT_START = "day_count_start"

    /** 日期文案配置模板的键前缀，用 {0} 表示天数 */
    private const val KEY_DAY_COUNT_TEXT = "day_count_text"

    /** 日期文案配置是否斜体的键前缀 */
    private const val KEY_CAPTION_ITALIC = "caption_italic"

    /** 日期文案配置是否加粗的键前缀 */
    private const val KEY_CAPTION_BOLD = "caption_bold"

    /** 日期文案配置字号倍数的键前缀（默认 1.0） */
    private const val KEY_CAPTION_SIZE = "caption_size_scale"

    /** 日期文案配置是否按年月日展示的键前缀（默认关闭，按纯天数） */
    private const val KEY_CAPTION_YMD = "caption_ymd"

    /** 日期文案配置别名的键前缀（默认空串，界面回退为"配置 N"） */
    private const val KEY_CAPTION_NAME = "caption_name"

    /** 当前选中的日期文案配置序号键 */
    private const val KEY_DAY_COUNT_ACTIVE = "day_count_active"

    /** 是否统一水印文字风格的键，默认关闭 */
    private const val KEY_UNIFY_ENABLED = "unify_style_enabled"

    /** 统一风格生效的相框风格集合键（存风格名，未写入时默认全部风格） */
    private const val KEY_UNIFY_STYLES = "unify_styles"

    /** 自定义字体文件路径的键，null 表示使用系统默认字体 */
    private const val KEY_FONT_PATH = "custom_font_path"

    /** 自定义字体展示名称的键 */
    private const val KEY_FONT_NAME = "custom_font_name"

    /** 是否按原图分辨率导出的键，默认关闭（导出预览同款 2048 上限图） */
    private const val KEY_EXPORT_FULL_RES = "export_full_res"

    /** 水印字号全局倍数的键，默认 1（各风格沿用自带字号比例） */
    private const val KEY_WATERMARK_SCALE = "watermark_size_scale"

    /** 水印墨色预设名的键，未写入或名字无效时跟随风格/底板默认墨色 */
    private const val KEY_WATERMARK_INK = "watermark_ink"

    // -------- 保存位置 --------

    /** 自定义保存目录的键，未写入时表示保存到系统相册 */
    private const val KEY_TREE_URI = "custom_tree_uri"

    /** 导出文件名前缀的键，空串表示沿用默认前缀 */
    private const val KEY_FILE_PREFIX = "file_name_prefix"

    // -------- 读取与写入 --------

    /** 读取"展示拍摄时间"开关，默认关闭以保持原有参数水印 */
    fun loadShowShotTime(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_SHOT_TIME, false)

    /** 写入"展示拍摄时间"开关 */
    fun saveShowShotTime(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_SHOW_SHOT_TIME, enabled)  // 布尔开关
            .apply()  // 异步落盘
    }

    /** 读取水印字号全局倍数，默认 1 表示跟随各风格原有字号 */
    fun loadWatermarkScale(context: Context): Float =
        prefs(context).getFloat(KEY_WATERMARK_SCALE, 1f)

    /** 写入水印字号全局倍数 */
    fun saveWatermarkScale(context: Context, scale: Float) {
        prefs(context).edit()
            .putFloat(KEY_WATERMARK_SCALE, scale)  // 倍数按 float 存
            .apply()
    }

    /** 读取水印墨色预设，缺失或名字失效时回落到"默认" */
    fun loadWatermarkInk(context: Context): WatermarkInk {
        val name = prefs(context).getString(KEY_WATERMARK_INK, null)  // 存的是枚举名
        return WatermarkInk.entries.firstOrNull { it.name == name } ?: WatermarkInk.DEFAULT
    }

    /** 写入水印墨色预设 */
    fun saveWatermarkInk(context: Context, ink: WatermarkInk) {
        prefs(context).edit()
            .putString(KEY_WATERMARK_INK, ink.name)  // 按枚举名存，增删预设不会串位
            .apply()
    }

    /** 读取日期文案开关，默认关闭 */
    fun loadDayCountEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DAY_COUNT_ENABLED, false)

    /** 写入日期文案开关 */
    fun saveDayCountEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_DAY_COUNT_ENABLED, enabled)
            .apply()
    }

    /** 读取指定配置的起始时间：返回 epochDay，未设置时返回 null */
    fun loadDayCountStart(context: Context, index: Int): Long? {
        val p = prefs(context)
        val key = slotKey(KEY_DAY_COUNT_START, index)  // 该配置的独立键
        // 配置 1 未写入新键时回退读取旧版单配置，保证升级后原有设置不丢失
        val raw = if (index != 0 || p.contains(key)) p.getLong(key, -1L)
        else p.getLong(KEY_DAY_COUNT_START, -1L)
        return raw.takeIf { it >= 0L }  // 负值视为未设置
    }

    /** 写入指定配置的起始时间（epochDay） */
    fun saveDayCountStart(context: Context, index: Int, epochDay: Long) {
        prefs(context).edit()
            .putLong(slotKey(KEY_DAY_COUNT_START, index), epochDay)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置的文案模板，默认空串表示未配置 */
    fun loadDayCountText(context: Context, index: Int): String {
        val p = prefs(context)
        val stored = p.getString(slotKey(KEY_DAY_COUNT_TEXT, index), null)  // 该配置的独立键
        val legacy = if (index == 0) p.getString(KEY_DAY_COUNT_TEXT, "") else null  // 旧版单配置模板
        return stored ?: legacy ?: ""  // 新键优先，其次旧键，最后空串
    }

    /** 写入指定配置的文案模板 */
    fun saveDayCountText(context: Context, index: Int, text: String) {
        prefs(context).edit()
            .putString(slotKey(KEY_DAY_COUNT_TEXT, index), text)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置的日期文案是否斜体，默认关闭 */
    fun loadCaptionItalic(context: Context, index: Int): Boolean {
        val p = prefs(context)
        val key = slotKey(KEY_CAPTION_ITALIC, index)  // 该配置的独立键
        // 配置 1 未写入新键时回退旧版单配置
        return if (index != 0 || p.contains(key)) p.getBoolean(key, false)
        else p.getBoolean(KEY_CAPTION_ITALIC, false)
    }

    /** 写入指定配置的日期文案是否斜体 */
    fun saveCaptionItalic(context: Context, index: Int, italic: Boolean) {
        prefs(context).edit()
            .putBoolean(slotKey(KEY_CAPTION_ITALIC, index), italic)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置的日期文案是否加粗，默认关闭 */
    fun loadCaptionBold(context: Context, index: Int): Boolean {
        val p = prefs(context)
        val key = slotKey(KEY_CAPTION_BOLD, index)  // 该配置的独立键
        // 配置 1 未写入新键时回退旧版单配置
        return if (index != 0 || p.contains(key)) p.getBoolean(key, false)
        else p.getBoolean(KEY_CAPTION_BOLD, false)
    }

    /** 写入指定配置的日期文案是否加粗 */
    fun saveCaptionBold(context: Context, index: Int, bold: Boolean) {
        prefs(context).edit()
            .putBoolean(slotKey(KEY_CAPTION_BOLD, index), bold)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置的日期文案字号倍数，默认 1.0 */
    fun loadCaptionSize(context: Context, index: Int): Float {
        val p = prefs(context)
        val key = slotKey(KEY_CAPTION_SIZE, index)  // 该配置的独立键
        // 配置 1 未写入新键时回退旧版单配置
        return if (index != 0 || p.contains(key)) p.getFloat(key, 1f)
        else p.getFloat(KEY_CAPTION_SIZE, 1f)
    }

    /** 写入指定配置的日期文案字号倍数 */
    fun saveCaptionSize(context: Context, index: Int, scale: Float) {
        prefs(context).edit()
            .putFloat(slotKey(KEY_CAPTION_SIZE, index), scale)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置是否按年月日展示天数差，默认关闭 */
    fun loadCaptionYmd(context: Context, index: Int): Boolean =
        prefs(context).getBoolean(slotKey(KEY_CAPTION_YMD, index), false)  // 新功能无旧键，直接分槽

    /** 写入指定配置是否按年月日展示天数差 */
    fun saveCaptionYmd(context: Context, index: Int, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(slotKey(KEY_CAPTION_YMD, index), enabled)  // 按配置分槽保存
            .apply()
    }

    /** 读取指定配置的别名，默认空串表示未命名 */
    fun loadCaptionName(context: Context, index: Int): String =
        prefs(context).getString(slotKey(KEY_CAPTION_NAME, index), "") ?: ""  // 新功能无旧键，缺失时为空

    /** 写入指定配置的别名 */
    fun saveCaptionName(context: Context, index: Int, name: String) {
        prefs(context).edit()
            .putString(slotKey(KEY_CAPTION_NAME, index), name)  // 按配置分槽保存
            .apply()
    }

    /** 读取当前选中的日期文案配置序号，越界时回退到第一个配置 */
    fun loadDayCountActive(context: Context): Int =
        prefs(context).getInt(KEY_DAY_COUNT_ACTIVE, 0)
            .coerceIn(0, CAPTION_PRESET_COUNT - 1)

    /** 写入当前选中的日期文案配置序号 */
    fun saveDayCountActive(context: Context, index: Int) {
        prefs(context).edit()
            .putInt(KEY_DAY_COUNT_ACTIVE, index)  // 仅记录选中项
            .apply()
    }

    /** 读取"统一水印文字风格"开关，默认关闭 */
    fun loadUnifyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UNIFY_ENABLED, false)

    /** 写入"统一水印文字风格"开关 */
    fun saveUnifyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_UNIFY_ENABLED, enabled)
            .apply()
    }

    /** 读取统一风格生效的相框风格名集合，未写入时默认全部风格 */
    fun loadUnifyStyles(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_UNIFY_STYLES, FrameStyle.entries.map { it.name }.toSet())
            ?.toSet()  // 拷贝一份，避免外部修改内部集合
            ?: FrameStyle.entries.map { it.name }.toSet()

    /** 写入统一风格生效的相框风格名集合 */
    fun saveUnifyStyles(context: Context, styles: Set<String>) {
        prefs(context).edit()
            .putStringSet(KEY_UNIFY_STYLES, styles)
            .apply()
    }

    /** 读取已导入字体的文件路径，未导入时返回 null */
    fun loadFontPath(context: Context): String? =
        prefs(context).getString(KEY_FONT_PATH, null)

    /** 写入已导入字体的文件路径，传 null 表示恢复系统默认字体 */
    fun saveFontPath(context: Context, path: String?) {
        prefs(context).edit()
            .putString(KEY_FONT_PATH, path)  // 空值即清除记录
            .apply()
    }

    /** 读取已导入字体的展示名称，未导入时返回 null */
    fun loadFontName(context: Context): String? =
        prefs(context).getString(KEY_FONT_NAME, null)

    /** 写入已导入字体的展示名称，传 null 表示清除 */
    fun saveFontName(context: Context, name: String?) {
        prefs(context).edit()
            .putString(KEY_FONT_NAME, name)  // 空值即清除记录
            .apply()
    }

    /** 读取"原图分辨率导出"开关，默认关闭 */
    fun loadExportFullRes(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXPORT_FULL_RES, false)

    /** 写入"原图分辨率导出"开关 */
    fun saveExportFullRes(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_EXPORT_FULL_RES, enabled)
            .apply()
    }

    /** 读取导出文件名前缀，未设置时返回空串（由保存逻辑回退默认前缀） */
    fun loadFilePrefix(context: Context): String =
        prefs(context).getString(KEY_FILE_PREFIX, "").orEmpty()

    /** 写入导出文件名前缀：原样存用户输入，落盘文件名时再净化，避免边打字边被裁字符 */
    fun saveFilePrefix(context: Context, prefix: String) {
        prefs(context).edit()
            .putString(KEY_FILE_PREFIX, prefix)
            .apply()
    }

    /** 读取用户设置的自定义目录，未设置或值非法时返回 null */
    fun loadTreeUri(context: Context): Uri? {
        // 取出原始字符串
        val raw = prefs(context).getString(KEY_TREE_URI, null)
        // 空串与空值都视为未设置
        if (raw.isNullOrEmpty()) return null
        return try {
            Uri.parse(raw)  // 还原为 Uri
        } catch (e: Exception) {
            Log.e(TAG, "自定义目录 Uri 解析失败", e)
            null  // 解析失败按未设置处理
        }
    }

    /** 写入自定义目录，传入 null 表示清除设置 */
    fun saveTreeUri(context: Context, uri: Uri?) {
        prefs(context).edit()
            .putString(KEY_TREE_URI, uri?.toString())  // Uri 以字符串形式保存
            .apply()  // 异步落盘
    }

    /** 申请目录的持久化读写授权，应用重启后仍可继续写入 */
    fun takePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,  // 目录树 Uri
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION  // 读写权限位
            )
        } catch (e: SecurityException) {
            // 授权失败不影响保存时的错误提示，记录日志便于排查
            Log.e(TAG, "申请目录持久化授权失败", e)
        }
    }

    /** 释放目录的持久化授权，恢复默认保存位置时调用 */
    fun releasePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                uri,  // 目录树 Uri
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION  // 读写权限位
            )
        } catch (e: SecurityException) {
            // 已失效的授权释放失败可忽略，降级为日志
            Log.d(TAG, "释放目录授权失败（可能已失效）: ${e.message}")
        }
    }

    /** 检查持久化授权是否仍然有效，授权被撤销时设置页需要提示重新选择 */
    fun hasPermission(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    /** 生成按配置序号区分的键名，如 day_count_start_1 */
    private fun slotKey(base: String, index: Int): String = "${base}_$index"

    /** SharedPreferences 实例 */
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/**
 * 把 SAF 目录树 Uri 还原成可读路径文本，如 "内部存储/Pictures/我的相框"
 * 仅用于界面展示，实际写入仍使用原始 Uri
 */
fun describeTreeUri(context: Context, treeUri: Uri): String {
    // 树 Uri 的文档 ID 形如 "primary:Pictures/foo" 或 "<存储卡ID>/Android/..."
    val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        ?: treeUri.lastPathSegment.orEmpty()  // 非标准 Uri 时退回最后一段

    // 按首个冒号拆分存储卷与相对路径
    val volume: String  // 存储卷标识
    val path: String  // 卷内相对路径
    if (docId.contains(':')) {
        volume = docId.substringBefore(':')  // 卷标识
        path = docId.substringAfter(':')  // 相对路径
    } else {
        volume = docId  // 无冒号时整段作为卷标识
        path = ""  // 无相对路径
    }

    // 卷标识转可读名称：主存储与扩展存储卡分别处理
    val volumeLabel = when {
        volume == "primary" -> context.getString(R.string.dir_internal_storage)  // 内部存储
        volume.startsWith("home") -> ""  // 根目录不显示卷名
        volume.isEmpty() -> ""  // 空卷标识
        else -> context.getString(R.string.dir_sd_card)  // 其他卷按存储卡显示
    }

    // 拼接最终展示文本，去掉多余的斜杠
    return listOf(volumeLabel, path.trim('/'))
        .filter { it.isNotEmpty() }  // 丢弃空段
        .joinToString("/")  // 用斜杠连接
}
