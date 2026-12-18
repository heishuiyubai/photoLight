package com.hongwu.light

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** 已导入的字体：私有目录中的文件路径 + 界面展示名称 */
data class ImportedFont(val path: String, val displayName: String)

/** 待提交的字体：临时文件路径 + 最终文件名 + 展示名称，校验通过后才替换旧字体 */
data class PendingFont(val tempPath: String, val fileName: String, val displayName: String)

/**
 * 外部字体管理：把用户选择的字体复制到应用私有目录，校验后再正式启用
 * 复制到私有目录可避免文件选择器的授权失效或原文件被移走导致字体丢失
 */
object FontManager {

    /** 字体存放子目录名 */
    private const val FONT_DIR = "fonts"

    /** 正式字体文件名前缀 */
    private const val FONT_FILE_PREFIX = "custom_font"

    /** 待校验临时文件名前缀 */
    private const val PENDING_FILE_PREFIX = "import_pending"

    /** 支持的字体后缀 */
    private val FONT_EXTENSIONS = setOf("ttf", "otf")

    /** 字形探测样本：水印一定会用到的数字与参数符号（中文来自用户当前文案，另行传入） */
    private const val GLYPH_SAMPLE = "0123456789/:.-·ISOmmtF"

    /**
     * 把文件选择器返回的字体复制为临时文件，等待调用方校验
     * @return 复制成功返回待提交信息；读取失败或文件为空时返回 null
     */
    fun stageFont(context: Context, uri: Uri): PendingFont? {
        // 查询系统提供的文件名，用于确定后缀与展示名称
        val fileName = queryDisplayName(context, uri)
            ?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "font.ttf"  // 都无法获取时按 ttf 兜底
        // 后缀只接受 ttf/otf，其他写法按 ttf 命名（真实格式以能否解析为准）
        val ext = fileName.substringAfterLast('.', "").lowercase().takeIf { it in FONT_EXTENSIONS } ?: "ttf"
        // 展示名去掉后缀，界面更简洁
        val displayName = fileName.substringBeforeLast('.').ifBlank { fileName }
        // 字体目录，不存在时创建
        val dir = fontDir(context)
        // 临时文件：固定前缀 + 后缀，重复导入时覆盖
        val temp = File(dir, "$PENDING_FILE_PREFIX.$ext")
        // 打开系统输入流，失败则视为导入失败
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
        // 复制输入流到临时文件
        val copied = runCatching {
            input.use { source -> temp.outputStream().use { target -> source.copyTo(target) } }
        }.isSuccess
        // 复制失败或得到空文件时清理临时文件
        if (!copied || temp.length() <= 0L) {
            temp.delete()
            return null
        }
        // 返回待校验信息，此时尚未替换已启用的旧字体
        return PendingFont(temp.absolutePath, "$FONT_FILE_PREFIX.$ext", displayName)
    }

    /**
     * 提交字体：先把临时文件重命名为正式文件名，成功后再清理旧文件。
     * 顺序不能反：先删旧字体再 rename 时，rename 失败会让旧字体已丢、偏好指向不存在的文件
     * @return 成功返回最终字体信息，重命名失败返回 null
     */
    fun commitFont(context: Context, pending: PendingFont): ImportedFont? {
        // 字体目录
        val dir = fontDir(context)
        // 临时文件的文件名，用于清理时跳过它
        val tempName = File(pending.tempPath).name
        // 目标文件：正式前缀 + 新后缀
        val target = File(dir, pending.fileName)
        // 重命名临时文件为正式文件（Linux rename 可原子覆盖同名目标，新旧后缀相同时直接替换）
        val renamed = File(pending.tempPath).renameTo(target)
        if (!renamed) {
            // 失败时旧字体仍在，只清理临时文件
            File(pending.tempPath).delete()
            return null
        }
        // 成功后清理其他旧正式字体（不同后缀的残留）与残留临时文件
        dir.listFiles()?.forEach { file ->
            val isOldFont = file.name.startsWith(FONT_FILE_PREFIX) && file.name != target.name
            val isStalePending = file.name.startsWith(PENDING_FILE_PREFIX) && file.name != tempName
            if (isOldFont || isStalePending) file.delete()
        }
        return ImportedFont(target.absolutePath, pending.displayName)
    }

    /** 放弃本次导入：删除临时文件，不影响已启用的字体 */
    fun discardFont(pending: PendingFont?) {
        // 空对象直接返回
        if (pending == null) return
        // 仅删除临时文件
        File(pending.tempPath).delete()
    }

    /**
     * 从文件路径加载字体：以导入字体为主字体，缺失字形自动回退系统字体
     * @return 加载失败时返回 null（调用方回退系统默认字体）
     */
    fun loadTypeface(path: String?): Typeface? {
        // 空路径视为未导入
        val file = path?.let { File(it) }?.takeIf { it.exists() } ?: return null
        // 读取字体文件构造 Font，再挂上系统回退链，避免缺字时显示方框
        return runCatching {
            val font = Font.Builder(file).build()  // 从字体文件构造 Font
            val family = FontFamily.Builder(font).build()  // 构造字体家族
            Typeface.CustomFallbackBuilder(family).build()  // 组合系统回退字体
        }.getOrNull()
    }

    /**
     * 探测导入字体自身缺了哪些字形：缺字部分绘制时会被系统字体逐字补上，导致一行里混排两种字体
     * 不用 Paint.hasGlyph——它把系统回退算进去，永远查不出缺字；这里直接读字体文件的 cmap 表
     * @param extraText 当前水印会真实绘制的文字（自定义水印与日期文案），只查这些字才不会误报
     * @return 缺失字符样本串（最多 6 个，空格分隔）；覆盖完整、文件或表结构无法解析时返回 null
     */
    fun missingGlyphs(path: String?, extraText: String?): String? {
        val file = path?.let { File(it) }?.takeIf { it.exists() } ?: return null  // 字体文件缺失无需检测
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null  // 读取失败放弃检测
        val cmapOffset = findTable(bytes, "cmap") ?: return null  // 没有 cmap 表说明不是 sfnt 字体
        val sub = pickCmapSubtable(bytes, cmapOffset) ?: return null  // 选不出可读子表同样放弃
        val format = u16(bytes, sub)  // 子表格式决定按哪套算法查字形
        if (format != 4 && format != 12) return null  // 其余格式少见，不在此支持范围内
        // 固定样本 + 用户当前文案，去空白后逐字探测
        val probe = GLYPH_SAMPLE + (extraText?.filterNot { it.isWhitespace() } ?: "")
        // 按码点遍历：emoji/生僻字是代理对，按 UTF-16 Char 遍历会拆成两个孤立 surrogate，
        // format4 必判"缺字"且提示串里显示乱码
        val missing = LinkedHashSet<String>()  // 缺失字符，保持出现顺序并自动去重
        var i = 0
        while (i < probe.length) {
            val cp = probe.codePointAt(i)
            val covered = if (format == 4) coversFormat4(bytes, sub, cp) else coversFormat12(bytes, sub, cp)
            if (!covered) missing.add(String(Character.toChars(cp)))  // 字体自身没有该字形即记为缺失
            i += Character.charCount(cp)
        }
        if (missing.isEmpty()) return null  // 全覆盖时无需提示
        // 只取前六个样本，避免提示语过长
        return missing.take(6).joinToString(" ")
    }

    /** 大端读字体文件里的 uint16，越界返回 -1 便于上层直接放弃 */
    private fun u16(bytes: ByteArray, at: Int): Int =
        if (at < 0 || at + 1 >= bytes.size) -1
        else ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    /** 大端读字体文件里的 uint32，越界返回 -1 */
    private fun u32(bytes: ByteArray, at: Int): Int {
        if (at < 0 || at + 3 >= bytes.size) return -1  // 越界视为不可用
        return ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)
    }

    /**
     * 在 sfnt 表目录里定位指定表：字体集合（ttcf）时取第一份子字体
     * @return 该表在文件内的起始偏移，找不到返回 null
     */
    private fun findTable(bytes: ByteArray, tag: String): Int? {
        if (bytes.size < 12) return null  // 连表头都不完整
        var start = 0  // 表目录起始偏移
        // 字体集合头部：tag(4) + version(4) + numFonts(4) + offsets[]，取第一个偏移
        if (String(bytes, 0, 4, Charsets.ISO_8859_1) == "ttcf") {
            start = u32(bytes, 12).takeIf { it > 0 } ?: return null
        }
        val numTables = u16(bytes, start + 4).takeIf { it in 1..512 } ?: return null  // 表数量合理性检查
        for (i in 0 until numTables) {
            val record = start + 12 + i * 16  // 每条表记录 16 字节
            if (record + 12 > bytes.size) return null  // 文件被截断，表目录读不完
            if (String(bytes, record, 4, Charsets.ISO_8859_1) == tag) return u32(bytes, record + 8)  // 偏移在第 8~11 字节
        }
        return null
    }

    /**
     * 从 cmap 编码记录里挑一个可读子表：优先 Unicode 全量映射，其次 BMP 映射
     * @return 子表起始偏移，没有可用子表返回 null
     */
    private fun pickCmapSubtable(bytes: ByteArray, cmapOffset: Int): Int? {
        val numTables = u16(bytes, cmapOffset + 2).takeIf { it in 1..64 } ?: return null  // 编码记录条数
        var best: Int? = null  // 目前最优子表偏移
        var bestScore = 0  // 优先级分值
        for (i in 0 until numTables) {
            val record = cmapOffset + 4 + i * 8  // 每条记录 8 字节
            val platform = u16(bytes, record)  // 平台号
            val encoding = u16(bytes, record + 2)  // 编码号
            // 分值：Windows Unicode 全量 > 其他 Unicode > Windows BMP
            val score = when {
                platform == 3 && encoding == 10 -> 3
                platform == 0 -> 2
                platform == 3 && encoding == 1 -> 1
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = cmapOffset + u32(bytes, record + 4)  // 子表偏移相对 cmap 表起始
            }
        }
        return best?.takeIf { it > 0 }
    }

    /** format 4（BMP 分段映射）：定位码点所属分段并按 idDelta / idRangeOffset 还原字形编号 */
    private fun coversFormat4(bytes: ByteArray, sub: Int, codePoint: Int): Boolean {
        if (codePoint > 0xFFFF) return false  // 该子表不含辅助平面
        val rawSeg = u16(bytes, sub + 6)  // segCountX2：字段存的是段数的两倍
        if (rawSeg !in 2..0xFFFE || rawSeg % 2 != 0) return false  // 非偶数或明显异常时不可信
        val segCount = rawSeg / 2  // 实际分段数
        val ends = sub + 14  // endCode[] 起始（子表头共 14 字节）
        val starts = ends + segCount * 2 + 2  // endCode[] 之后只有 2 字节保留区
        val deltas = starts + segCount * 2  // idDelta[] 起始
        val ranges = deltas + segCount * 2  // idRangeOffset[] 起始
        if (ranges + segCount * 2 > bytes.size) return false  // 数组超出文件长度说明表不可读
        for (i in 0 until segCount) {
            val end = u16(bytes, ends + i * 2)  // 本段结束码点
            if (end < 0 || codePoint > end) continue  // 码点不在本段
            val start = u16(bytes, starts + i * 2)  // 本段起始码点
            if (start < 0 || codePoint < start) return false  // 落在段间隙，视为缺字
            val delta = u16(bytes, deltas + i * 2)  // 字形编号偏移
            val rangeOffset = u16(bytes, ranges + i * 2)  // 字形数组偏移
            if (rangeOffset < 0) return false  // 越界读不出，按缺字处理
            if (rangeOffset == 0) return ((codePoint + delta) and 0xFFFF) != 0  // 整段按 delta 直接映射
            // glyphIdArray 位置 = 本项地址 + idRangeOffset + 2×(码点 − 段首)
            val gid = u16(bytes, ranges + i * 2 + rangeOffset + (codePoint - start) * 2)
            return gid > 0 && ((gid + delta) and 0xFFFF) != 0  // 0 表示 .notdef
        }
        return false
    }

    /** format 12（全码点分段映射）：顺序扫描分组区间，命中且起始字形非 0 即覆盖 */
    private fun coversFormat12(bytes: ByteArray, sub: Int, codePoint: Int): Boolean {
        val nGroups = u32(bytes, sub + 12).takeIf { it in 1..100000 } ?: return false  // 分组数量
        for (i in 0 until nGroups) {
            val group = sub + 16 + i * 12  // 每组 12 字节
            val start = u32(bytes, group)  // 起始码点
            val end = u32(bytes, group + 4)  // 结束码点
            if (start < 0 || end < 0 || codePoint < start || codePoint > end) continue
            return u32(bytes, group + 8) > 0  // 起始字形编号为 0 即 .notdef，视为缺字
        }
        return false
    }

    /** 删除指定字体文件（恢复默认或清理失效配置时调用） */
    fun deleteFont(context: Context, path: String?) {
        // 空路径直接返回
        val file = path?.let { File(it) } ?: return
        // 仅删除应用私有字体目录内的文件：按规范化路径校验，
        // 任意路径下名为 fonts 的目录（如 /sdcard/fonts）不再能通过
        val dir = fontDir(context)
        val inside = runCatching {
            file.canonicalPath.startsWith(dir.canonicalPath + File.separator)
        }.getOrDefault(false)
        if (inside) file.delete()
    }

    /** 字体存放目录，不存在时创建 */
    private fun fontDir(context: Context): File =
        File(context.filesDir, FONT_DIR).apply { if (!exists()) mkdirs() }

    /** 查询系统文件选择器返回的文件展示名 */
    private fun queryDisplayName(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
}
