package com.hongwu.light

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

// ==================== 图片保存 ====================
// 从 FrameRenderer 拆出的独立职责：只负责把渲染完成的相框位图写入
// 系统相册（MediaStore）或用户授权的 SAF 自定义目录，不参与任何合成逻辑。

/** 保存日志标签 */
private const val TAG = "ImageSaver"

/** JPEG 保存质量 (0-100)，照片类图像 95 可在体积与画质间取得平衡 */
private const val SAVE_QUALITY = 95

/** 未设置前缀时使用的默认文件名前缀 */
const val DEFAULT_FILE_PREFIX = "framed"

/** 文件名前缀的最大保留长度，避免文件名过长被系统截断出意外后缀 */
private const val PREFIX_MAX_LEN = 32

/** 文件系统不接受的姓名字符（路径分隔符与 Windows 保留字符） */
private const val ILLEGAL_NAME_CHARS = "/\\:*?\"<>|"

/**
 * 净化用户输入的文件名前缀：过滤非法字符，空输入回退默认前缀
 * 只过滤字符不改大小写，用户写什么前缀落盘就是什么前缀
 */
fun sanitizeFilePrefix(raw: String?): String {
    // 去掉非法字符与控制字符（中间空格保留，首尾的空白与点一起裁掉，避免 ". ." 裁完点又露出空白）
    val cleaned = raw
        .orEmpty()
        .filterNot { it in ILLEGAL_NAME_CHARS || it.code < 32 }
        .trim { it == ' ' || it == '.' }
    // 超长前缀截断，避免文件名过长被系统改名；截断不能把表情符号的代理对切一半
    val cut = cleaned.take(PREFIX_MAX_LEN).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    // 全被过滤掉时回退默认前缀，避免出现 "_时间戳" 这种无主文件名
    return cut.ifEmpty { DEFAULT_FILE_PREFIX }
}

/** 拼出导出文件名：净化后的前缀 + 时间戳 + 格式后缀 */
fun buildExportFileName(prefix: String?, timestamp: Long, ext: String): String =
    "${sanitizeFilePrefix(prefix)}_$timestamp.$ext"

/** 图片导出格式规则：PNG（无损）或 JPG（有损压缩，体积小） */
enum class ExportFormat(val label: String) {
    PNG("PNG"),  // 无损格式，保留 Alpha 通道，文件较大
    JPG("JPG")   // 有损压缩格式，照片类体积小画质好
}

/**
 * 将已渲染好的相框图片保存到系统相册或用户自定义目录
 * 直接复用预览中的位图，避免二次合成（更快且保证与预览一致）
 * @param context Android Context
 * @param bitmap 已合成好的相框图片
 * @param format 导出格式规则（PNG/JPG），默认 JPG
 * @param treeUri 自定义保存目录（SAF 树 Uri），为 null 时保存到系统相册
 * @param prefix 导出文件名前缀（设置页可改），空串或全非法字符时回退默认前缀
 * @return 是否保存成功
 */
fun saveComposedImage(
    context: Context,
    bitmap: Bitmap,
    format: ExportFormat = ExportFormat.JPG,
    treeUri: Uri? = null,
    prefix: String? = null
): Boolean {
    val timestamp = System.currentTimeMillis()  // 时间戳：用于文件名与 EXIF 时间
    // 根据所选格式确定文件扩展名、MIME 类型与压缩格式
    val ext = if (format == ExportFormat.PNG) "png" else "jpg"  // 文件扩展名
    val mime = if (format == ExportFormat.PNG) "image/png" else "image/jpeg"  // MIME 类型
    val compressFormat = if (format == ExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG  // 系统压缩格式
    // 本次导出统一的文件名：相册与自定义目录用同一个，便于对照
    val fileName = buildExportFileName(prefix, timestamp, ext)

    // 未设置自定义目录时走 MediaStore，保证图片一定进入系统相册
    return if (treeUri == null) {
        saveToGallery(context, bitmap, timestamp, fileName, mime, compressFormat)
    } else {
        // 已设置自定义目录时写入用户授权的文件夹
        saveToTreeDir(context, bitmap, treeUri, fileName, mime, compressFormat)
    }
}

/** 分享临时图所在子目录（cacheDir 下），必须与 res/xml/share_paths.xml 的 cache-path 一致 */
private const val SHARE_DIR_NAME = "share"

/** 分享临时图的保留时长：超过它的旧图才清理，避免删掉接收方可能还在读的那一张 */
private const val SHARE_KEEP_MS = 60L * 60 * 1000

/**
 * 把合成图写成分享用的临时文件，返回可直接交给系统分享面板的 FileProvider Uri
 * 与保存目录解耦：不论图存到相册还是 SAF 自定义目录，分享一律走 cache——
 * SAF 的文档 Uri 常被接收方按文件路径解析而读不到，FileProvider 的 content Uri 兼容性最好
 * @return 写入或转换失败时返回 null
 */
fun writeShareImage(context: Context, bitmap: Bitmap, format: ExportFormat, prefix: String?): Uri? {
    val dir = File(context.cacheDir, SHARE_DIR_NAME)  // 临时图目录
    if (!dir.exists() && !dir.mkdirs()) {  // 目录建不出来就没法分享
        Log.e(TAG, "分享失败：无法创建临时目录")
        return null
    }
    // 只清一小时前的旧图：缓存不会无限增长，也不会打断上一次分享的异步上传
    val cutoff = System.currentTimeMillis() - SHARE_KEEP_MS
    dir.listFiles()?.forEach { if (it.lastModified() < cutoff) runCatching { it.delete() } }

    val ext = if (format == ExportFormat.PNG) "png" else "jpg"  // 与保存同一套扩展名规则
    val compressFormat = if (format == ExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
    val file = File(dir, buildExportFileName(prefix, System.currentTimeMillis(), ext))  // 文件名沿用前缀_时间戳
    return try {
        FileOutputStream(file).use { os ->
            // compress 返回 false（如位图已被回收）按失败处理，不能把 0 字节文件交给接收方
            if (!bitmap.compress(compressFormat, SAVE_QUALITY, os)) throw java.io.IOException("图片压缩失败")
        }
        // authority 与 manifest 声明一致；FileProvider 只放行 share_paths.xml 里开放的路径
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (e: Exception) {
        Log.e(TAG, "写入分享临时图失败", e)
        runCatching { file.delete() }  // 清掉半成品
        null
    }
}

/**
 * 保存到系统相册（MediaStore Pictures 目录，无需任何存储权限）
 */
private fun saveToGallery(
    context: Context,
    bitmap: Bitmap,
    timestamp: Long,
    fileName: String,
    mime: String,
    compressFormat: Bitmap.CompressFormat
): Boolean {
    val contentValues = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)  // 文件名（前缀_时间戳.后缀）
        put(MediaStore.Images.Media.MIME_TYPE, mime)  // MIME 类型
        // 保存路径：Pictures/Light 子目录，导出图在相册里自动归组，不与用户照片混排
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Light")
        put(MediaStore.Images.Media.DATE_ADDED, timestamp / 1000)  // 添加时间（秒）
        put(MediaStore.Images.Media.DATE_TAKEN, timestamp)  // 拍摄时间（毫秒）
        put(MediaStore.Images.Media.IS_PENDING, 1)  // 标记为待完成，防止相册提前拉取未写完的图片
    }

    val resolver = context.contentResolver  // 获取内容解析器
    // insert 在部分机型/异常状态下也会抛异常（SecurityException 等），统一按保存失败处理
    val uri = try {
        resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
    } catch (e: Exception) {
        Log.e(TAG, "保存图片失败：创建相册记录异常", e)
        null
    }
    if (uri == null) {
        Log.e(TAG, "保存图片失败：无法创建相册记录")
        return false
    }

    return try {
        // 打开输出流，按所选格式写入图片数据（PNG 无损、忽略质量参数；JPG 按 SAVE_QUALITY 压缩）
        val os = resolver.openOutputStream(uri) ?: throw java.io.IOException("无法打开输出流")
        // compress 返回 false 即压缩失败（如位图已被回收）：必须按失败处理，否则相册留下 0 字节图还提示成功
        val ok = os.use { bitmap.compress(compressFormat, SAVE_QUALITY, it) }
        if (!ok) throw java.io.IOException("图片压缩失败")

        // 写入完成后解除 IS_PENDING 状态，相册即可见
        contentValues.clear()  // 清空内容值
        contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)  // 标记为完成
        // 解除失败时图片永远 pending 不可见，同样按失败处理
        if (resolver.update(uri, contentValues, null, null) <= 0) throw java.io.IOException("更新相册记录失败")
        true
    } catch (e: Exception) {
        Log.e(TAG, "保存图片失败", e)
        // 写入失败时删除记录，避免相册留下空/孤儿条目；清理动作自身再抛异常也不能崩溃
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

/**
 * 保存到用户通过 SAF 授权的自定义目录
 * 依赖目录选择时拿到的持久化读写授权，授权被撤销或目录被删除时返回失败
 */
private fun saveToTreeDir(
    context: Context,
    bitmap: Bitmap,
    treeUri: Uri,
    fileName: String,
    mime: String,
    compressFormat: Bitmap.CompressFormat
): Boolean {
    val resolver = context.contentResolver  // 获取内容解析器

    // 由树 Uri 还原出该目录的文档 Uri，作为创建文件的父节点
    val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
    if (treeDocId == null) {
        Log.e(TAG, "保存失败：自定义目录 Uri 不合法")
        return false
    }
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)  // 父目录文档 Uri

    // 在自定义目录内创建新文件，返回 null 表示目录不可写或授权已失效
    val fileUri = try {
        DocumentsContract.createDocument(resolver, parentUri, mime, fileName)
    } catch (e: Exception) {
        Log.e(TAG, "创建文件失败：自定义目录不可用或授权已失效", e)
        null
    } ?: return false

    return try {
        // 打开输出流写入图片数据
        val os = resolver.openOutputStream(fileUri) ?: throw java.io.IOException("无法打开输出流")
        val ok = os.use { bitmap.compress(compressFormat, SAVE_QUALITY, it) }
        if (!ok) throw java.io.IOException("图片压缩失败")  // 压缩失败按保存失败处理，不留 0 字节文件
        true
    } catch (e: Exception) {
        Log.e(TAG, "写入自定义目录失败", e)
        // 写入失败时删除半成品文件，避免目录里留下 0 字节图片
        runCatching { resolver.delete(fileUri, null, null) }
        false
    }
}
