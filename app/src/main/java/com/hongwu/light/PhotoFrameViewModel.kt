package com.hongwu.light

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 水印输入防抖时长（毫秒）：停止输入该时长后才重新渲染 */
private const val WATERMARK_DEBOUNCE_MS = 500L

/** 旧位图延迟回收时长（毫秒）：等待 Compose 重组完成、切换到绘制新图后再回收 */
private const val RECYCLE_DELAY_MS = 200L

/** 风格预览条的一项：风格标识 + 对应的小尺寸成图 */
data class StyleThumb(val style: FrameStyle, val bitmap: Bitmap)

/** 日期文案配置：三个配置各自保存起始时间、模板与字体格式，切换后立即生效 */
data class CaptionPreset(
    val start: Long? = null,        // 起始日期（epochDay），null 表示未设置
    val text: String = "",          // 文案模板，用 {0} 表示天数或时长
    val italic: Boolean = false,    // 日期文案是否斜体
    val bold: Boolean = false,      // 日期文案是否加粗
    val sizeScale: Float = 1f,      // 日期文案字号倍数（0.5-1.5）
    val yearMonthDay: Boolean = false,  // 是否把天数差换算为年月日展示
    val name: String = ""           // 配置别名，空串时界面显示"配置 N"
)

/** 应用内页面：不引入导航组件，用状态切换 */
enum class AppScreen { FRAME, SETTINGS }

/** 相框界面 UI 状态 */
data class FrameUiState(
    val originalBitmap: Bitmap? = null,       // 原始图片
    val imageUri: Uri? = null,                // 所选图片的 Uri
    val frameBitmap: Bitmap? = null,          // 合成后的相框预览图
    val styleThumbs: List<StyleThumb> = emptyList(),  // 各风格的小尺寸预览图
    val watermarkLines: List<String> = emptyList(),  // 当前渲染使用的水印
    val captionPreview: String? = null,       // 当前生效的日期文案文本，用于设置页实时预览
    val customWatermark: String = "",         // 用户输入的水印
    val style: FrameStyle = FrameStyle.GRADIENT,      // 当前相框风格
    val screen: AppScreen = AppScreen.FRAME,          // 当前显示的页面
    val saveTreeUri: Uri? = null,             // 自定义保存目录，null 表示保存到系统相册
    val saveDirLabel: String = "",            // 自定义目录的可读路径文本
    val saveDirGranted: Boolean = true,       // 自定义目录的持久化授权是否仍有效
    val showShotTime: Boolean = false,        // 是否在拍摄参数位置展示拍摄时间
    val dayCountEnabled: Boolean = false,     // 是否启用日期文案（如"小朋友出生88天"）
    val captionPresets: List<CaptionPreset> = List(WatermarkPrefs.CAPTION_PRESET_COUNT) { CaptionPreset() },  // 三套可切换的日期文案配置
    val captionPresetIndex: Int = 0,          // 当前选中并生效的日期文案配置序号
    val unifyStyleEnabled: Boolean = false,   // 是否统一各水印行的字体格式、字间距与透明度
    val unifyStyles: Set<FrameStyle> = FrameStyle.entries.toSet(),  // 统一风格生效的相框风格
    val customFontName: String? = null,       // 已导入字体的展示名称，null 表示系统默认字体
    val customFontPath: String? = null,       // 已导入字体的私有文件路径
    val bgAlpha: Float = DEFAULT_BG_ALPHA.toFloat(),  // 背景透明度 (0-255)
    val mainScale: Float = DEFAULT_MAIN_SCALE,        // 主体图大小 (0.5-1.0)
    val rotation: Int = 0,                    // 尚未烘焙进原图的旋转角度（烘焙成功后为 0，渲染时仅此角度生效）
    val totalRotation: Int = 0,               // 相对原始解码图的累计旋转角度（原分辨率导出时对新鲜解码应用）
    val renderedScale: Float = DEFAULT_MAIN_SCALE,    // 当前 frameBitmap 实际渲染时对应的 mainScale
    val exportFormat: ExportFormat = ExportFormat.JPG,  // 导出图片格式规则（PNG/JPG）
    val exportFullRes: Boolean = false,       // 是否按原图分辨率导出（保存时全分辨率重新合成）
    val isLoading: Boolean = false,           // 是否正在加载/保存
    val messageResId: Int? = null,            // 一次性提示消息的字符串资源 ID
    val messageArgs: List<String> = emptyList()  // 提示消息的格式化参数（如格式名称）。用 List 而非 Array：data class 对数组按引用比较，会让 StateFlow 的相等性判断失真
)

/**
 * 相框界面 ViewModel
 * 持有全部状态与业务逻辑，状态不会因屏幕旋转等配置变更而丢失
 */
class PhotoFrameViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(FrameUiState())
    val uiState: StateFlow<FrameUiState> = _uiState.asStateFlow()

    private var renderJob: Job? = null  // 渲染任务：新渲染启动前取消旧任务
    private var inputDebounceJob: Job? = null  // 文本输入防抖任务（自定义水印 / 日期文案）
    private var exifInfo: ShotInfo = ShotInfo()  // 缓存的 EXIF 信息，切换风格时无需重新读取
    private var customTypeface: Typeface? = null  // 已导入字体对应的 Typeface，null 表示系统字体

    /** 启动期偏好/字体恢复任务（IO 线程）：选图前 join 等待完成，避免按默认设置渲染首帧 */
    private var restoreJob: Job? = null

    /**
     * 正在导出的位图：保存期间 scheduleRecycle 跳过它，
     * 避免用户在压缩过程中改动参数触发重渲染、把仍在写入的位图回收导致崩溃
     */
    private var savingBitmap: Bitmap? = null

    init {
        // 偏好读取、字体解析、SAF 授权查询都是磁盘/ binder IO，
        // 放到 IO 线程执行，避免拖慢首帧（冷启动卡顿）
        restoreJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            // 保存位置
            val treeUri = SaveLocationPrefs.loadTreeUri(app)
            // 水印与日期文案设置
            val showShotTime = WatermarkPrefs.loadShowShotTime(app)
            val dayCountEnabled = WatermarkPrefs.loadDayCountEnabled(app)
            val presets = List(WatermarkPrefs.CAPTION_PRESET_COUNT) { i ->
                CaptionPreset(
                    start = WatermarkPrefs.loadDayCountStart(app, i),
                    text = WatermarkPrefs.loadDayCountText(app, i),
                    italic = WatermarkPrefs.loadCaptionItalic(app, i),
                    bold = WatermarkPrefs.loadCaptionBold(app, i),
                    sizeScale = WatermarkPrefs.loadCaptionSize(app, i),
                    yearMonthDay = WatermarkPrefs.loadCaptionYmd(app, i),
                    name = WatermarkPrefs.loadCaptionName(app, i)
                )
            }
            val activePreset = WatermarkPrefs.loadDayCountActive(app)
            val unifyEnabled = WatermarkPrefs.loadUnifyEnabled(app)
            val unifyStyles = WatermarkPrefs.loadUnifyStyles(app)
                .mapNotNull { name -> FrameStyle.entries.firstOrNull { it.name == name } }
                .toSet()
            val fullResExport = WatermarkPrefs.loadExportFullRes(app)
            // 自定义字体（大字体文件解析可达上百毫秒）
            val fontPath = WatermarkPrefs.loadFontPath(app)
            val typeface = FontManager.loadTypeface(fontPath)
            // 记录存在但加载失败时视为失效，清除偏好避免重复尝试
            if (fontPath != null && typeface == null) {
                WatermarkPrefs.saveFontPath(app, null)
                WatermarkPrefs.saveFontName(app, null)
            }
            val fontName = if (typeface != null) WatermarkPrefs.loadFontName(app) else null
            // 一次性写回全部恢复的状态
            customTypeface = typeface
            _uiState.update {
                it.copy(
                    saveTreeUri = treeUri,  // 自定义目录
                    saveDirLabel = treeUri?.let { u -> describeTreeUri(app, u) } ?: "",  // 可读路径
                    saveDirGranted = treeUri?.let { u -> SaveLocationPrefs.hasPermission(app, u) } ?: true,  // 授权状态
                    showShotTime = showShotTime,
                    dayCountEnabled = dayCountEnabled,
                    captionPresets = presets,
                    captionPresetIndex = activePreset,
                    unifyStyleEnabled = unifyEnabled,
                    unifyStyles = unifyStyles,
                    exportFullRes = fullResExport,
                    customFontPath = if (typeface != null) fontPath else null,
                    customFontName = fontName
                )
            }
        }
    }

    /** 打开设置页 */
    fun openSettings() {
        refreshSaveLocation()  // 进入前刷新，反映用户在系统里撤销授权等外部变化
        _uiState.update { it.copy(screen = AppScreen.SETTINGS) }
    }

    /** 后台刷新自定义保存目录的展示信息与授权状态 */
    private fun refreshSaveLocation() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val uri = SaveLocationPrefs.loadTreeUri(app)
            _uiState.update {
                it.copy(
                    saveTreeUri = uri,
                    saveDirLabel = uri?.let { u -> describeTreeUri(app, u) } ?: "",
                    saveDirGranted = uri?.let { u -> SaveLocationPrefs.hasPermission(app, u) } ?: true
                )
            }
        }
    }

    /** 返回相框页 */
    fun closeSettings() {
        _uiState.update { it.copy(screen = AppScreen.FRAME) }
    }

    /** 用户选定自定义保存目录：申请持久化授权并写入偏好 */
    fun onSaveDirPicked(uri: Uri) {
        val app = getApplication<Application>()
        SaveLocationPrefs.takePermission(app, uri)  // 申请重启后仍可写的持久化授权
        SaveLocationPrefs.saveTreeUri(app, uri)  // 保存目录设置
        _uiState.update {
            it.copy(
                saveTreeUri = uri,  // 新目录
                saveDirLabel = describeTreeUri(app, uri),  // 可读路径
                saveDirGranted = SaveLocationPrefs.hasPermission(app, uri)  // 授权结果
            )
        }
    }

    /** 清除自定义目录设置，恢复为保存到系统相册 */
    fun onResetSaveDir() {
        val app = getApplication<Application>()
        _uiState.value.saveTreeUri?.let { SaveLocationPrefs.releasePermission(app, it) }  // 释放持久化授权
        SaveLocationPrefs.saveTreeUri(app, null)  // 清空偏好
        _uiState.update { it.copy(saveTreeUri = null, saveDirLabel = "", saveDirGranted = true) }
    }

    /** 选中图片后：加载图片、读取 EXIF、合成相框 */
    fun onImagePicked(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            // 等待启动期偏好/字体恢复完成，避免按默认设置渲染首帧后再返工
            restoreJob?.join()

            // 取消进行中的渲染/防抖任务并等待其结束，避免旧任务继续操作即将回收的位图
            renderJob?.cancelAndJoin()
            inputDebounceJob?.cancel()

            // 先解除旧位图引用，再延迟回收，避免其仍在当前帧被绘制时就被回收
            scheduleRecycle(_uiState.value.frameBitmap)
            scheduleRecycle(_uiState.value.originalBitmap)
            _uiState.value.styleThumbs.forEach { scheduleRecycle(it.bitmap) }  // 回收旧的各风格缩略图
            // 新图片重置旋转角度与缩略图
            _uiState.update { it.copy(frameBitmap = null, originalBitmap = null, rotation = 0, totalRotation = 0, styleThumbs = emptyList()) }

            // 在后台线程加载图片（预览用 2048 上限）
            val bmp = withContext(Dispatchers.IO) { loadBitmapFromUri(app, uri) }
            if (bmp == null) {
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.load_failed) }
                return@launch
            }

            // 读取 EXIF 信息并缓存，水印文本按风格在渲染时再拼装
            exifInfo = withContext(Dispatchers.IO) { readExifInfo(app, uri) }
            _uiState.update { it.copy(originalBitmap = bmp, imageUri = uri) }

            // 合成相框并显示（同时生成各风格缩略图）
            composeAndShow(bmp, resolveWatermark(_uiState.value.style), resolveCaption(), isUnified(_uiState.value.style), customTypeface, refreshThumbs = true)
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    /**
     * 顺时针旋转 90°：直接把旋转烘焙进原图缓存（一次性成本），
     * 后续所有渲染（主图 + 4 张缩略图）不再重复旋转整幅位图
     */
    fun rotate() {
        val cur = _uiState.value.originalBitmap ?: return
        viewModelScope.launch {
            renderJob?.cancelAndJoin()  // 等当前渲染结束，避免其仍在使用即将被替换的旧原图
            val rotated = withContext(Dispatchers.IO) { rotateBaked(cur, 90) }
            // 旋转失败时回退旧方案：仅累加角度，由渲染端逐次旋转
            if (rotated == null) {
                _uiState.update { it.copy(rotation = (it.rotation + 90) % 360, totalRotation = (it.totalRotation + 90) % 360) }
                reRenderFrame(refreshThumbs = true)
                return@launch
            }
            // 替换缓存：rotation 清零（已烘焙），累计角度保留给原分辨率导出使用；
            // 旧成图先保留显示，等新渲染完成后无缝替换，避免闪烁
            _uiState.update {
                it.copy(
                    originalBitmap = rotated,
                    rotation = 0,
                    totalRotation = (it.totalRotation + 90) % 360
                )
            }
            scheduleRecycle(cur)
            reRenderFrame(refreshThumbs = true)
        }
    }

    fun onBgAlphaChanged(value: Float) {
        _uiState.update { it.copy(bgAlpha = value) }
    }

    fun onBgAlphaChangeFinished() = reRenderFrame()

    fun onMainScaleChanged(value: Float) {
        _uiState.update { it.copy(mainScale = value) }
    }

    fun onMainScaleChangeFinished() = reRenderFrame()

    /** 水印输入：停止输入 500ms 后才重新渲染，避免每次击键都全量合成位图 */
    fun onWatermarkChanged(text: String) {
        _uiState.update { it.copy(customWatermark = text) }
        inputDebounceJob?.cancel()
        inputDebounceJob = viewModelScope.launch {
            delay(WATERMARK_DEBOUNCE_MS)
            reRenderFrame()
        }
    }

    /**
     * 切换相框风格（渐变 / 白框 / 暗色 / 无框）
     * 缩略图覆盖全部 4 种风格、与当前选中风格无关，切换时跳过缩略图重渲染（优化：省 4 次离屏合成）
     */
    fun onStyleChanged(style: FrameStyle) {
        if (_uiState.value.style == style) return  // 重复点击当前风格不做处理
        _uiState.update { it.copy(style = style) }  // 更新选中风格
        reRenderFrame(refreshThumbs = false)  // 按新风格重新合成成图，缩略图保持不动
    }

    /** 切换导出图片格式规则（PNG/JPG） */
    fun onExportFormatChanged(format: ExportFormat) {
        _uiState.update { it.copy(exportFormat = format) }
    }

    /** 切换"原图分辨率导出"：开启后保存时对原图全分辨率重新合成，画质不再受预览 2048 上限限制 */
    fun onExportFullResChanged(enabled: Boolean) {
        if (_uiState.value.exportFullRes == enabled) return  // 状态未变化不处理
        WatermarkPrefs.saveExportFullRes(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(exportFullRes = enabled) }  // 更新状态（不影响预览，无需重渲染）
    }

    /** 切换"展示拍摄时间"：开启后用拍摄时间替换快门、光圈等参数，需重新合成水印 */
    fun onShowShotTimeChanged(enabled: Boolean) {
        if (_uiState.value.showShotTime == enabled) return  // 状态未变化不处理
        WatermarkPrefs.saveShowShotTime(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(showShotTime = enabled) }  // 更新状态
        reRenderFrame()  // 水印内容变化，重新渲染
    }

    /** 切换"日期文案"：开启后用起始日期与拍摄时间的天数差替换参数行 */
    fun onDayCountEnabledChanged(enabled: Boolean) {
        if (_uiState.value.dayCountEnabled == enabled) return  // 状态未变化不处理
        WatermarkPrefs.saveDayCountEnabled(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(dayCountEnabled = enabled) }  // 更新状态
        reRenderFrame()  // 水印内容变化，重新渲染
    }

    /** 选择日期文案配置：切换后立即用该配置的文案重新渲染 */
    fun onCaptionPresetSelected(index: Int) {
        if (_uiState.value.captionPresetIndex == index) return  // 重复选择当前配置不处理
        WatermarkPrefs.saveDayCountActive(getApplication(), index)  // 持久化选中项
        _uiState.update { it.copy(captionPresetIndex = index) }  // 更新选中配置
        reRenderFrame()  // 配置变化，重新渲染
    }

    /** 设置当前配置的起始日期（epochDay），如宝宝出生日期 */
    fun onDayCountStartChanged(epochDay: Long) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].start == epochDay) return  // 日期未变化不处理
        WatermarkPrefs.saveDayCountStart(getApplication(), index, epochDay)  // 持久化到当前配置
        updateActivePreset { it.copy(start = epochDay) }  // 更新界面状态
        reRenderFrame()  // 天数变化，重新渲染
    }

    /** 当前配置的文案模板输入：立即持久化，停止输入 500ms 后再重新渲染 */
    fun onDayCountTextChanged(text: String) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        WatermarkPrefs.saveDayCountText(getApplication(), index, text)  // 模板持久化到当前配置
        updateActivePreset { it.copy(text = text) }  // 更新界面状态
        inputDebounceJob?.cancel()  // 取消上一次防抖任务
        inputDebounceJob = viewModelScope.launch {
            delay(WATERMARK_DEBOUNCE_MS)  // 等待输入停顿
            reRenderFrame()  // 重新合成
        }
    }

    /** 切换当前配置的日期文案斜体 */
    fun onCaptionItalicChanged(italic: Boolean) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].italic == italic) return  // 状态未变化不处理
        WatermarkPrefs.saveCaptionItalic(getApplication(), index, italic)  // 持久化到当前配置
        updateActivePreset { it.copy(italic = italic) }  // 更新界面状态
        reRenderFrame()  // 字体格式变化，重新渲染
    }

    /** 切换当前配置的日期文案加粗 */
    fun onCaptionBoldChanged(bold: Boolean) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].bold == bold) return  // 状态未变化不处理
        WatermarkPrefs.saveCaptionBold(getApplication(), index, bold)  // 持久化到当前配置
        updateActivePreset { it.copy(bold = bold) }  // 更新界面状态
        reRenderFrame()  // 字体格式变化，重新渲染
    }

    /** 当前配置的日期文案字号拖动中：仅更新状态，松手后再渲染 */
    fun onCaptionSizeChanged(scale: Float) {
        updateActivePreset { it.copy(sizeScale = scale) }  // 拖动中只更新内存状态
    }

    /** 当前配置的日期文案字号拖动结束：持久化并重新渲染 */
    fun onCaptionSizeChangeFinished() {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        val scale = _uiState.value.captionPresets[index].sizeScale  // 当前配置的字号倍数
        WatermarkPrefs.saveCaptionSize(getApplication(), index, scale)  // 持久化倍数
        reRenderFrame()  // 字号变化，重新渲染
    }

    /** 切换当前配置是否按年月日展示天数差 */
    fun onCaptionYmdChanged(enabled: Boolean) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].yearMonthDay == enabled) return  // 状态未变化不处理
        WatermarkPrefs.saveCaptionYmd(getApplication(), index, enabled)  // 持久化到当前配置
        updateActivePreset { it.copy(yearMonthDay = enabled) }  // 更新界面状态
        reRenderFrame()  // 文案内容变化，重新渲染
    }

    /** 当前配置的别名输入：仅用于设置页区分配置，立即持久化，不影响成图 */
    fun onCaptionPresetNameChanged(name: String) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].name == name) return  // 名称未变化不处理
        WatermarkPrefs.saveCaptionName(getApplication(), index, name)  // 持久化到当前配置
        updateActivePreset { it.copy(name = name) }  // 更新界面状态
    }

    /** 更新当前选中配置并同步到界面状态 */
    private fun updateActivePreset(transform: (CaptionPreset) -> CaptionPreset) {
        _uiState.update { state ->
            val presets = state.captionPresets.toMutableList()  // 拷贝列表以便替换单项
            val index = state.captionPresetIndex  // 当前选中的配置序号
            presets[index] = transform(presets[index])  // 应用配置变更
            state.copy(captionPresets = presets)  // 写回新列表
        }
    }

    /** 切换"统一水印文字风格"：开启后各水印行使用相同字体格式、字间距与透明度 */
    fun onUnifyStyleEnabledChanged(enabled: Boolean) {
        if (_uiState.value.unifyStyleEnabled == enabled) return  // 状态未变化不处理
        WatermarkPrefs.saveUnifyEnabled(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(unifyStyleEnabled = enabled) }  // 更新状态
        reRenderFrame()  // 水印风格变化，重新渲染
    }

    /** 勾选/取消某种相框风格是否应用统一水印风格 */
    fun onUnifyStyleToggled(style: FrameStyle, selected: Boolean) {
        val current = _uiState.value.unifyStyles  // 当前生效风格集合
        val next = if (selected) current + style else current - style  // 勾选为加入，取消为移除
        if (next == current) return  // 集合未变化不处理
        WatermarkPrefs.saveUnifyStyles(getApplication(), next.map { it.name }.toSet())  // 持久化名称集合
        _uiState.update { it.copy(unifyStyles = next) }  // 更新状态
        reRenderFrame()  // 当前风格的统一状态可能变化，重新渲染
    }

    /** 用户选定外部字体：复制到私有目录、校验通过后启用并重新渲染 */
    fun onFontPicked(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }  // 导入期间显示进度
            // 复制字体到临时文件（IO 线程）
            val pending = withContext(Dispatchers.IO) { FontManager.stageFont(app, uri) }
            // 复制失败时提示并结束
            if (pending == null) {
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.font_import_failed) }
                return@launch
            }
            // 校验字体能否加载，失败时删除临时文件并保留原有字体
            val typeface = withContext(Dispatchers.IO) {
                FontManager.loadTypeface(pending.tempPath).also { tf ->
                    if (tf == null) FontManager.discardFont(pending)
                }
            }
            if (typeface == null) {
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.font_import_failed) }
                return@launch
            }
            // 校验通过后提交：删除旧字体并把临时文件转为正式文件
            val imported = FontManager.commitFont(app, pending)
            if (imported == null) {
                FontManager.discardFont(pending)  // 提交失败时清理临时文件
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.font_import_failed) }
                return@launch
            }
            // 持久化字体路径与展示名称
            WatermarkPrefs.saveFontPath(app, imported.path)
            WatermarkPrefs.saveFontName(app, imported.displayName)
            // 更新内存中的字体与界面状态
            customTypeface = typeface
            _uiState.update {
                it.copy(isLoading = false, customFontPath = imported.path, customFontName = imported.displayName)
            }
            reRenderFrame()  // 字体变化后重新合成
        }
    }

    /** 恢复系统默认字体：清除记录并删除已导入的字体文件 */
    fun onResetFont() {
        val app = getApplication<Application>()
        val path = _uiState.value.customFontPath  // 当前字体文件路径
        customTypeface = null  // 内存中立即回退系统字体
        WatermarkPrefs.saveFontPath(app, null)  // 清除路径记录
        WatermarkPrefs.saveFontName(app, null)  // 清除名称记录
        _uiState.update { it.copy(customFontPath = null, customFontName = null) }  // 更新界面状态
        // 删除磁盘上的字体文件，避免占用空间
        viewModelScope.launch(Dispatchers.IO) { FontManager.deleteFont(path) }
        reRenderFrame()  // 字体变化后重新合成
    }

    /**
     * 保存当前预览的相框图到相册或自定义目录
     * 开启"原图分辨率导出"时对 imageUri 全分辨率重新解码并按当前参数重新合成；
     * 解码或合成失败（内存不足等）时自动回退为当前预览图，保证保存总能完成
     */
    fun save() {
        val state = _uiState.value
        val preview = state.frameBitmap ?: return
        if (preview.isRecycled) return  // 极端时序下位图已被回收，直接忽略本次保存
        val format = state.exportFormat  // 用户所选的导出格式
        val treeUri = state.saveTreeUri  // 自定义目录，为 null 时保存到系统相册
        val wantFullRes = state.exportFullRes && state.imageUri != null && state.originalBitmap != null
        val app = getApplication<Application>()
        savingBitmap = preview  // 标记正在导出，期间禁止延迟回收预览图
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            // 实际写入的位图：默认用预览图；全分辨率导出时替换为临时合成图（保存后立刻回收）
            var exportBmp = preview
            var tempExport = false
            if (wantFullRes) {
                val uri = state.imageUri!!
                val full = withContext(Dispatchers.IO) { loadBitmapFromUri(app, uri, EXPORT_TARGET_SIZE, capToTarget = true) }
                if (full != null) {
                    // 按当前参数重新合成：水印/文案现场重算，避免与保存瞬间的最新状态不一致；
                    // 累计旋转角度直接交给渲染端处理（全分辨率下只做一次旋转）
                    val composed = try {
                        withContext(Dispatchers.IO) {
                            createFrame(
                                source = full,
                                watermarkLines = resolveWatermark(state.style),
                                style = state.style,
                                bgAlpha = state.bgAlpha.toInt(),
                                mainScale = state.mainScale,
                                rotation = state.totalRotation,
                                caption = resolveCaption(),
                                unifyWatermark = isUnified(state.style),
                                customTypeface = customTypeface
                            )
                        }
                    } catch (e: Throwable) {  // 含 OutOfMemoryError：大图合成失败回退预览图
                        null
                    }
                    full.recycle()
                    if (composed != null && !composed.isRecycled) {
                        exportBmp = composed
                        tempExport = true
                    }
                }
            }

            val success = withContext(Dispatchers.IO) { saveComposedImage(app, exportBmp, format, treeUri) }

            // 临时导出图 Compose 从未绘制过，无需延迟直接回收
            if (tempExport) exportBmp.recycle()
            // 导出结束解除保护；若预览图已被新渲染替换，补一次延迟回收
            savingBitmap = null
            if (_uiState.value.frameBitmap !== preview) scheduleRecycle(preview)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    // 失败提示区分场景：自定义目录失败需引导用户重新选择
                    messageResId = when {
                        success -> R.string.save_success
                        treeUri != null -> R.string.save_failed_custom
                        else -> R.string.save_failed
                    },
                    messageArgs = if (success) listOf(format.label) else emptyList()  // 成功时提示携带格式名
                )
            }
        }
    }

    /** 提示消息展示后清除，避免重组时重复弹出 */
    fun onMessageShown() {
        _uiState.update { it.copy(messageResId = null, messageArgs = emptyList()) }
    }

    // 重新渲染相框（透明度、大小、旋转、风格或水印变化时调用）
    // refreshThumbs=false 时跳过风格预览条重算（仅切换风格的场景成立：缩略图与选中风格无关）
    private fun reRenderFrame(refreshThumbs: Boolean = true) {
        val b = _uiState.value.originalBitmap ?: return
        renderJob?.cancel()  // 取消进行中的渲染，保证只有最新一次渲染的结果生效
        renderJob = viewModelScope.launch {
            composeAndShow(b, resolveWatermark(_uiState.value.style), resolveCaption(), isUnified(_uiState.value.style), customTypeface, refreshThumbs)
        }
    }

    // 指定风格是否启用统一水印风格：开关打开且该风格被勾选时生效
    private fun isUnified(style: FrameStyle): Boolean =
        _uiState.value.unifyStyleEnabled && style in _uiState.value.unifyStyles

    // 确定指定风格实际生效的水印文本（自定义水印、时间开关与日期文案优先规则在各风格内部处理）
    private fun resolveWatermark(style: FrameStyle): List<String> =
        buildWatermarkLines(
            exifInfo,  // EXIF 信息
            style,  // 风格
            _uiState.value.customWatermark,  // 自定义水印
            _uiState.value.showShotTime,  // 展示拍摄时间
            resolveDayCaption()  // 日期文案（未启用时为 null）
        )

    // 计算当前生效的日期文案：开关关闭、当前配置未设置起始日期或照片无拍摄时间时返回 null
    private fun resolveDayCaption(): String? {
        val state = _uiState.value
        if (!state.dayCountEnabled) return null  // 开关关闭不生成
        val preset = state.captionPresets[state.captionPresetIndex]  // 当前选中的配置
        val start = preset.start ?: return null  // 未设置起始日期不生成
        return buildDayCountCaption(exifInfo, start, preset.text, preset.yearMonthDay)  // 天数或年月日模板替换
    }

    // 计算当前生效的日期文案及其字体格式，供渲染端按文本匹配应用样式
    private fun resolveCaption(): CaptionLine? {
        val text = resolveDayCaption() ?: return null
        val preset = _uiState.value.captionPresets[_uiState.value.captionPresetIndex]  // 当前选中的配置
        return CaptionLine(
            text = text,
            style = CaptionStyle(preset.italic, preset.bold, preset.sizeScale)  // 使用该配置的字体格式
        )
    }

    // 合成相框并更新预览
    // 注意：这里不设置 isLoading，保持旧图继续显示，等新图渲染完无缝替换，避免闪烁
    // refreshThumbs=false 时跳过风格缩略图重算（仅切换风格时传入，缩略图不依赖选中风格）
    private suspend fun composeAndShow(b: Bitmap, wmLines: List<String>, caption: CaptionLine?, unifyWatermark: Boolean, customTypeface: Typeface?, refreshThumbs: Boolean) {
        val state = _uiState.value
        val composed = withContext(Dispatchers.IO) {
            createFrame(b, wmLines, state.style, state.bgAlpha.toInt(), state.mainScale, state.rotation, caption, unifyWatermark, customTypeface)
        }
        // 已被更新的渲染任务取消时，丢弃本次结果，避免旧结果覆盖新结果
        if (!coroutineContext.isActive) {
            composed.recycle()
            return
        }
        // 先更新缩放记录，再替换图片，保证 graphicsLayer 比例平滑过渡
        val oldFrame = _uiState.value.frameBitmap
        _uiState.update {
            it.copy(
                frameBitmap = composed,  // 新成图
                renderedScale = state.mainScale,  // 记录本次缩放比例
                watermarkLines = wmLines,  // 本次使用的水印行
                captionPreview = caption?.text  // 设置页预览的日期文案
            )
        }
        scheduleRecycle(oldFrame)
        // 参数（水印/透明度/旋转等）变化时同步刷新风格预览条；仅切换风格时跳过
        if (refreshThumbs) renderStyleThumbs(b)
    }

    // 生成各风格的小尺寸预览图：先缩小原图再走同一套渲染逻辑，成本很低
    private suspend fun renderStyleThumbs(b: Bitmap) {
        val state = _uiState.value
        // 日期文案与风格无关，先算一次供所有缩略图复用（含字体格式）
        val caption = resolveCaption()
        val dayCaption = caption?.text
        val thumbs = withContext(Dispatchers.IO) {
            FrameStyle.entries.map { style ->
                // 每种风格的水印文本不同，需各自拼装
                val lines = buildWatermarkLines(exifInfo, style, state.customWatermark, state.showShotTime, dayCaption)
                StyleThumb(
                    style = style,  // 风格标识
                    bitmap = createStyleThumb(  // 小尺寸成图
                        b,
                        style,
                        lines,
                        state.bgAlpha.toInt(),
                        state.mainScale,
                        state.rotation,
                        caption,  // 日期文案字体格式
                        isUnified(style),  // 该风格是否启用统一水印风格
                        customTypeface  // 已导入字体
                    )
                )
            }
        }
        // 任务被取消时丢弃结果并回收，避免新任务的缩略图被旧结果覆盖
        if (!coroutineContext.isActive) {
            thumbs.forEach { it.bitmap.recycle() }
            return
        }
        val oldThumbs = _uiState.value.styleThumbs
        _uiState.update { it.copy(styleThumbs = thumbs) }
        oldThumbs.forEach { scheduleRecycle(it.bitmap) }  // 延迟回收旧缩略图
    }

    // 旋转烘焙：把指定角度直接应用到原图缓存，失败（含 OOM）时返回 null 由调用方回退
    private fun rotateBaked(source: Bitmap, degrees: Int): Bitmap? = try {
        rotateBitmap(source, degrees)
    } catch (e: Throwable) {
        null
    }

    // 延迟回收旧位图：旧位图可能仍在当前帧被 Compose 绘制，
    // 立即回收会触发 "trying to use a recycled bitmap"，等重组切换到新图后再回收。
    // 正在保存的位图跳过回收，压缩写入完成后由 save() 统一处理
    private fun scheduleRecycle(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        if (bitmap === savingBitmap) return
        viewModelScope.launch {
            delay(RECYCLE_DELAY_MS)
            // 等待期间用户可能点了保存，回收前再次确认未被导出引用
            if (bitmap === savingBitmap) return@launch
            bitmap.recycle()
        }
    }

    override fun onCleared() {
        super.onCleared()
        // ViewModel 销毁时释放位图内存（正在导出的位图由 save() 协程结束时回收，
        // 且 viewModelScope 已取消，不会执行到那里——此场景下随进程/GC 正常释放）
        _uiState.value.originalBitmap?.recycle()
        if (savingBitmap !== _uiState.value.frameBitmap) _uiState.value.frameBitmap?.recycle()
        _uiState.value.styleThumbs.forEach { it.bitmap.recycle() }  // 释放各风格缩略图
    }
}
