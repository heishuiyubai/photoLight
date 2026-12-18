package com.hongwu.light

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
enum class AppScreen { FRAME, SETTINGS, COLLAGE }

/** 相框界面 UI 状态 */
data class FrameUiState(
    val originalBitmap: Bitmap? = null,       // 原始图片
    val imageUri: Uri? = null,                // 所选图片的 Uri
    val frameBitmap: Bitmap? = null,          // 合成后的相框预览图
    val styleThumbs: List<StyleThumb> = emptyList(),  // 各风格的小尺寸预览图
    val captionPreview: String? = null,       // 当前生效的日期文案文本，用于设置页实时预览
    val customWatermark: String = "",         // 用户输入的水印
    val style: FrameStyle = FrameStyle.GRADIENT,      // 当前相框风格
    val screen: AppScreen = AppScreen.FRAME,          // 当前显示的页面
    val settingsFrom: AppScreen = AppScreen.FRAME,    // 进入设置页的来源页，退出时原路返回
    val saveTreeUri: Uri? = null,             // 自定义保存目录，null 表示保存到系统相册
    val saveDirLabel: String = "",            // 自定义目录的可读路径文本
    val saveDirGranted: Boolean = true,       // 自定义目录的持久化授权是否仍有效
    val fileNamePrefix: String = "",          // 导出文件名前缀，空串表示沿用默认前缀
    val showShotTime: Boolean = false,        // 是否在拍摄参数位置展示拍摄时间
    val dayCountEnabled: Boolean = false,     // 是否启用日期文案（如"小朋友出生88天"）
    val captionPresets: List<CaptionPreset> = List(AppPrefs.CAPTION_PRESET_COUNT) { CaptionPreset() },  // 三套可切换的日期文案配置
    val captionPresetIndex: Int = 0,          // 当前选中并生效的日期文案配置序号
    val unifyStyleEnabled: Boolean = false,   // 是否统一各水印行的字体格式、字间距与透明度
    val unifyStyles: Set<FrameStyle> = FrameStyle.entries.toSet(),  // 统一风格生效的相框风格
    val watermarkScale: Float = 1f,             // 水印字号全局倍数（相框与拼图共用，1 为各风格原有字号）
    val watermarkInk: WatermarkInk = WatermarkInk.DEFAULT,  // 水印墨色预设，DEFAULT 表示跟随风格/底板原有墨色
    val customFontName: String? = null,       // 已导入字体的展示名称，null 表示系统默认字体
    val customFontPath: String? = null,       // 已导入字体的私有文件路径
    val bgAlpha: Float = DEFAULT_BG_ALPHA.toFloat(),  // 背景透明度 (0-255)
    val mainScale: Float = DEFAULT_MAIN_SCALE,        // 主体图大小 (0.5-1.0)
    val rotation: Int = 0,                    // 尚未烘焙进原图的旋转角度（烘焙成功后为 0，渲染时仅此角度生效）
    val totalRotation: Int = 0,               // 相对原始解码图的累计旋转角度（原分辨率导出时对新鲜解码应用）
    val renderedScale: Float = DEFAULT_MAIN_SCALE,    // 当前 frameBitmap 实际渲染时对应的 mainScale
    val exportFormat: ExportFormat = ExportFormat.JPG,  // 导出图片格式规则（PNG/JPG）
    val exportFullRes: Boolean = false,       // 是否按原图分辨率导出（保存时全分辨率重新合成）
    val collagePhotos: List<CollagePhoto> = emptyList(),  // 拼图各槽位与其预览位图（槽位固定，序号即摆放位置）
    val collageLayout: CollageLayout = CollageLayout.THREE,  // 拼图版式：1主2辅 / 四宫格 / 九宫格
    val collageRatio: CollageRatio = CollageRatio.SQUARE,  // 拼图画幅比例
    val collagePlate: CollagePlate = CollagePlate.DEFAULT,   // 拼图底板色（墨色与投影由它推导）
    val collageGeometry: CollageGeometry = CollageGeometry(),  // 拼图版面：留白与格子圆角（与版式一样不持久化）
    val collageExportSide: CollageExportSide = CollageExportSide.STD,  // 拼图导出画幅档位（与版式一样不持久化）
    val collageMarkPosition: MarkPos = MarkPos.BAR,  // 整体水印锚点：信息栏或画幅四角
    val collagePhotoMarkEnabled: Boolean = false,    // 单图水印层开关：关掉则每格都不印自己的水印
    val collagePhotoMarkPosition: MarkPos = MarkPos.BOTTOM_LEFT,  // 单图水印在所有格子里统一贴哪一角
    val collagePhotoMarkScale: Float = 1f,           // 单图水印的字号倍数（与整体水印各调各的）
    val collagePhotoMarkInk: WatermarkInk = WatermarkInk.DEFAULT,  // 单图水印的墨色，DEFAULT 为白字垫投影
    val collageSelectedSlot: Int? = null,                  // 拼图当前选中的槽位
    val collageExifStamp: Int = 0,  // 主图 EXIF 重读完成的计数：EXIF 本身不在状态里，靠它触发拼图水印重绘
    val isLoading: Boolean = false,           // 是否正在加载/保存
    val messageResId: Int? = null,            // 一次性提示消息的字符串资源 ID
    val messageArgs: List<String> = emptyList(),  // 提示消息的格式化参数（如格式名称）。用 List 而非 Array：data class 对数组按引用比较，会让 StateFlow 的相等性判断失真
    val shareUri: Uri? = null                   // 一次性分享事件：临时图写好后交给界面拉起系统分享面板，消费即清空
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
    private var pickJob: Job? = null  // 选图任务：新选图先取消旧任务并等待，避免并发解码互踩与位图泄漏
    private var rotateJob: Job? = null  // 旋转任务：串行烘焙，避免并发旋转互踩
    private var saveJob: Job? = null  // 导出任务：相框与拼图共用，导出期间禁止重入
    private var collageExifJob: Job? = null  // 主图 EXIF 读取：只保留最后一次
    private var replaceJob: Job? = null  // 单格换图：与批量导入独立，互不打断
    private var exifInfo: ShotInfo = ShotInfo()  // 缓存的 EXIF 信息，切换风格时无需重新读取
    private var customTypeface: Typeface? = null  // 已导入字体对应的 Typeface，null 表示系统字体

    /** 启动期偏好/字体恢复任务（IO 线程）：选图前 join 等待完成，避免按默认设置渲染首帧 */
    private var restoreJob: Job? = null

    /**
     * 正在被导出引用的位图：scheduleRecycle 与 onCleared 都跳过它们，
     * 导出结束后统一解除保护；已不被界面引用的补一次延迟回收。
     * 取代旧的单槽 savingBitmap：拼图导出会同时引用多张预览位图，
     * 导出期间删图/换图/切版式触发的回收不能动它们
     */
    private val exportProtected = mutableSetOf<Bitmap>()

    /** 已消费的外部 intent 内容键：onCreate 重放（旋转/进程重建）按它去重 */
    private var consumedIntentKey: String? = null

    /** 兜底防线：未捕获异常不再击穿进程，转为失败提示并复位加载态 */
    private val crashGuard = CoroutineExceptionHandler { _, e ->
        Log.e("PhotoFrameVM", "未捕获异常", e)
        _uiState.update { it.copy(isLoading = false, messageResId = R.string.operation_failed, messageArgs = emptyList()) }
    }

    /** 拼图主图（0 号槽位）的 EXIF：水印行与日期文案都取自主图 */
    private var collageExif: ShotInfo = ShotInfo()

    /** 拼图解码任务：新导入前取消旧任务 */
    private var collageDecodeJob: Job? = null

    /**
     * 上一次点选「顶掉」的那一格：双击换位要以它为起点
     * 按下即选中是拼图页跟手的前提，等双击判定出来时选中格早已变成被双击的那格，只能提前把上一格记下来
     */
    private var collagePrevSlot: Int? = null

    /**
     * 拼图水印派生状态：只在水印相关输入变化时重算（含 Paint 文本度量）。
     * 手势帧只改 zoom/pan/rotation，不在键里，拖动/捏合不再逐帧重算水印——
     * 取代旧版在组合期直接调 collageWatermark() 的每帧全量度量。
     * 声明放在全部字段之后：初始值计算要读 collageExif/customTypeface，先于它们初始化会读到空值
     */
    val collageWatermark: StateFlow<CollageWatermark> = _uiState
        .map { s ->
            listOf(
                s.style, s.customWatermark, s.showShotTime, s.dayCountEnabled,
                s.captionPresets, s.captionPresetIndex, s.unifyStyleEnabled, s.unifyStyles,
                s.watermarkScale, s.watermarkInk, s.customFontPath, s.collageExifStamp,
                s.collageMarkPosition, s.collagePhotoMarkEnabled, s.collagePhotoMarkPosition,
                s.collagePhotoMarkScale, s.collagePhotoMarkInk, s.collageRatio,
                // 逐格只取水印相关字段：手势改 zoom/pan 不触发重算
                s.collagePhotos.map { p -> listOf(p.slot, p.uri, p.markText, p.info) }
            )
        }
        .distinctUntilChanged()
        .map { computeCollageWatermark() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, computeCollageWatermark())

    init {
        // 偏好读取、字体解析、SAF 授权查询都是磁盘/ binder IO，
        // 放到 IO 线程执行，避免拖慢首帧（冷启动卡顿）
        restoreJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            // 保存位置与导出文件名前缀
            val treeUri = AppPrefs.loadTreeUri(app)
            val filePrefix = AppPrefs.loadFilePrefix(app)
            // 水印与日期文案设置
            val showShotTime = AppPrefs.loadShowShotTime(app)
            val dayCountEnabled = AppPrefs.loadDayCountEnabled(app)
            val presets = List(AppPrefs.CAPTION_PRESET_COUNT) { i ->
                CaptionPreset(
                    start = AppPrefs.loadDayCountStart(app, i),
                    text = AppPrefs.loadDayCountText(app, i),
                    italic = AppPrefs.loadCaptionItalic(app, i),
                    bold = AppPrefs.loadCaptionBold(app, i),
                    sizeScale = AppPrefs.loadCaptionSize(app, i),
                    yearMonthDay = AppPrefs.loadCaptionYmd(app, i),
                    name = AppPrefs.loadCaptionName(app, i)
                )
            }
            val activePreset = AppPrefs.loadDayCountActive(app)
            val unifyEnabled = AppPrefs.loadUnifyEnabled(app)
            val unifyStyles = AppPrefs.loadUnifyStyles(app)
                .mapNotNull { name -> FrameStyle.entries.firstOrNull { it.name == name } }
                .toSet()
            val fullResExport = AppPrefs.loadExportFullRes(app)
            // 水印字号倍数与墨色预设（相框与拼图共用一份）
            val wmScale = AppPrefs.loadWatermarkScale(app)
            val wmInk = AppPrefs.loadWatermarkInk(app)
            // 自定义字体（大字体文件解析可达上百毫秒）
            val fontPath = AppPrefs.loadFontPath(app)
            val typeface = FontManager.loadTypeface(fontPath)
            // 记录存在但加载失败时视为失效，清除偏好避免重复尝试
            if (fontPath != null && typeface == null) {
                AppPrefs.saveFontPath(app, null)
                AppPrefs.saveFontName(app, null)
            }
            val fontName = if (typeface != null) AppPrefs.loadFontName(app) else null
            // 一次性写回全部恢复的状态
            customTypeface = typeface
            _uiState.update {
                it.copy(
                    saveTreeUri = treeUri,  // 自定义目录
                    saveDirLabel = treeUri?.let { u -> describeTreeUri(app, u) } ?: "",  // 可读路径
                    saveDirGranted = treeUri?.let { u -> AppPrefs.hasPermission(app, u) } ?: true,  // 授权状态
                    fileNamePrefix = filePrefix,  // 导出文件名前缀
                    showShotTime = showShotTime,
                    dayCountEnabled = dayCountEnabled,
                    captionPresets = presets,
                    captionPresetIndex = activePreset,
                    unifyStyleEnabled = unifyEnabled,
                    unifyStyles = unifyStyles,
                    watermarkScale = wmScale,
                    watermarkInk = wmInk,
                    exportFullRes = fullResExport,
                    customFontPath = if (typeface != null) fontPath else null,
                    customFontName = fontName
                )
            }
        }
    }

    /** 打开设置页：记下来源页，退出时才能回拼图页而不是相框页 */
    fun openSettings() {
        refreshSaveLocation()  // 进入前刷新，反映用户在系统里撤销授权等外部变化
        val from = _uiState.value.screen  // 当前页即来源页
        _uiState.update { it.copy(screen = AppScreen.SETTINGS, settingsFrom = from) }
    }

    /** 后台刷新自定义保存目录的展示信息与授权状态 */
    private fun refreshSaveLocation() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val uri = AppPrefs.loadTreeUri(app)
            _uiState.update {
                it.copy(
                    saveTreeUri = uri,
                    saveDirLabel = uri?.let { u -> describeTreeUri(app, u) } ?: "",
                    saveDirGranted = uri?.let { u -> AppPrefs.hasPermission(app, u) } ?: true
                )
            }
        }
    }

    /** 退出设置页：回到进入前的那一页（相框或拼图） */
    fun closeSettings() {
        _uiState.update { it.copy(screen = it.settingsFrom) }
    }

    /** 用户选定自定义保存目录：申请持久化授权并写入偏好 */
    fun onSaveDirPicked(uri: Uri) {
        val app = getApplication<Application>()
        // 授权申请/查询是 binder IPC，目录描述也要查文档树，全部放 IO，状态回写留在主线程
        viewModelScope.launch {
            val (label, granted) = withContext(Dispatchers.IO) {
                AppPrefs.takePermission(app, uri)  // 申请重启后仍可写的持久化授权
                AppPrefs.saveTreeUri(app, uri)  // 保存目录设置
                describeTreeUri(app, uri) to AppPrefs.hasPermission(app, uri)
            }
            _uiState.update { it.copy(saveTreeUri = uri, saveDirLabel = label, saveDirGranted = granted) }
        }
    }

    /** 清除自定义目录设置，恢复为保存到系统相册 */
    fun onResetSaveDir() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                _uiState.value.saveTreeUri?.let { AppPrefs.releasePermission(app, it) }  // 释放持久化授权（binder）
                AppPrefs.saveTreeUri(app, null)  // 清空偏好
            }
            _uiState.update { it.copy(saveTreeUri = null, saveDirLabel = "", saveDirGranted = true) }
        }
    }

    /** 修改导出文件名前缀：原样持久化用户输入，非法字符在拼文件名时才过滤，便于用户看清自己写了什么 */
    fun onFileNamePrefixChanged(text: String) {
        if (_uiState.value.fileNamePrefix == text) return  // 文本未变化不写盘
        AppPrefs.saveFilePrefix(getApplication(), text)  // 持久化前缀
        _uiState.update { it.copy(fileNamePrefix = text) }  // 更新状态（不影响预览，无需重渲染）
    }

    /** 选中图片后：加载图片、读取 EXIF、合成相框 */
    fun onImagePicked(uri: Uri) {
        val app = getApplication<Application>()
        // 同一张图片已在画布上时跳过：外部"打开方式"重复投递、旋转重建都会再给一次 uri
        if (_uiState.value.imageUri == uri && _uiState.value.originalBitmap?.isRecycled == false) return
        val previous = pickJob
        pickJob = viewModelScope.launch(crashGuard) {
            previous?.cancelAndJoin()  // 等上一次选图结束：快速连选两张时并发协程会互踩结果并泄漏位图
            _uiState.update { it.copy(isLoading = true) }

            // 等待启动期偏好/字体恢复完成，避免按默认设置渲染首帧后再返工
            restoreJob?.join()

            // 取消进行中的渲染/旋转/防抖任务并等待其结束，避免旧任务继续操作即将回收的位图
            renderJob?.cancelAndJoin()
            rotateJob?.cancelAndJoin()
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

            // 初始合成也登记进 renderJob：后续旋转/参数变化能统一取消它，避免旧结果覆盖新结果
            reRenderFrame(refreshThumbs = true)
            renderJob?.join()  // 等合成完成再关加载提示
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    /**
     * 消费外部"打开方式/分享"图片：replay（旋转/进程重建后的 onCreate 重放）按内容去重，
     * 避免顶掉用户已在应用内另选的图或重置拼图版式；新分享（onNewIntent）始终处理
     */
    fun consumeIncoming(uris: List<Uri>, replay: Boolean) {
        if (uris.isEmpty()) return
        val key = uris.joinToString("|")
        if (replay && key == consumedIntentKey) return
        consumedIntentKey = key
        if (uris.size == 1) onImagePicked(uris.first()) else openCollageWith(uris)
    }

    /**
     * 顺时针旋转 90°：直接把旋转烘焙进原图缓存（一次性成本），
     * 后续所有渲染（主图 + 4 张缩略图）不再重复旋转整幅位图
     */
    fun rotate() {
        val cur = _uiState.value.originalBitmap ?: return
        val previous = rotateJob
        rotateJob = viewModelScope.launch(crashGuard) {
            previous?.cancelAndJoin()  // 串行烘焙：并发旋转会互相覆盖且泄漏位图
            renderJob?.cancelAndJoin()  // 等当前渲染结束，避免其仍在使用即将被替换的旧原图
            // 上次旋转可能烘焙失败留下了未烘焙角度，这次一并烘焙，避免角度丢失导致预览与导出差 90°
            val degrees = (90 + _uiState.value.rotation) % 360
            if (degrees == 0) {
                // 累计恰好满一圈：无需动位图，清掉未烘焙角度即可
                _uiState.update { it.copy(rotation = 0, totalRotation = (it.totalRotation + 90) % 360) }
                reRenderFrame(refreshThumbs = true)
                return@launch
            }
            val rotated = withContext(Dispatchers.IO) { rotateBaked(cur, degrees) }
            // 烘焙期间新选图可能已替换原图：丢弃本次结果，不能用旧图覆盖新图
            if (_uiState.value.originalBitmap !== cur) {
                rotated?.recycle()
                return@launch
            }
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
     * 切换相框风格（背景模糊 / 白框 / 暗色 / 无框）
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
        AppPrefs.saveExportFullRes(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(exportFullRes = enabled) }  // 更新状态（不影响预览，无需重渲染）
    }

    /** 切换"展示拍摄时间"：开启后用拍摄时间替换快门、光圈等参数，需重新合成水印 */
    fun onShowShotTimeChanged(enabled: Boolean) {
        if (_uiState.value.showShotTime == enabled) return  // 状态未变化不处理
        AppPrefs.saveShowShotTime(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(showShotTime = enabled) }  // 更新状态
        reRenderFrame()  // 水印内容变化，重新渲染
    }

    /** 切换"日期文案"：开启后用起始日期与拍摄时间的天数差替换参数行 */
    fun onDayCountEnabledChanged(enabled: Boolean) {
        if (_uiState.value.dayCountEnabled == enabled) return  // 状态未变化不处理
        AppPrefs.saveDayCountEnabled(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(dayCountEnabled = enabled) }  // 更新状态
        reRenderFrame()  // 水印内容变化，重新渲染
    }

    /** 选择日期文案配置：切换后立即用该配置的文案重新渲染 */
    fun onCaptionPresetSelected(index: Int) {
        if (index !in _uiState.value.captionPresets.indices) return  // 防御越界下标
        if (_uiState.value.captionPresetIndex == index) return  // 重复选择当前配置不处理
        AppPrefs.saveDayCountActive(getApplication(), index)  // 持久化选中项
        _uiState.update { it.copy(captionPresetIndex = index) }  // 更新选中配置
        reRenderFrame()  // 配置变化，重新渲染
    }

    /** 设置当前配置的起始日期（epochDay），如宝宝出生日期 */
    fun onDayCountStartChanged(epochDay: Long) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].start == epochDay) return  // 日期未变化不处理
        AppPrefs.saveDayCountStart(getApplication(), index, epochDay)  // 持久化到当前配置
        updateActivePreset { it.copy(start = epochDay) }  // 更新界面状态
        reRenderFrame()  // 天数变化，重新渲染
    }

    /** 当前配置的文案模板输入：立即持久化，停止输入 500ms 后再重新渲染 */
    fun onDayCountTextChanged(text: String) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].text == text) return  // 文本未变化不写盘（与文件名前缀输入同一套纪律）
        AppPrefs.saveDayCountText(getApplication(), index, text)  // 模板持久化到当前配置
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
        AppPrefs.saveCaptionItalic(getApplication(), index, italic)  // 持久化到当前配置
        updateActivePreset { it.copy(italic = italic) }  // 更新界面状态
        reRenderFrame()  // 字体格式变化，重新渲染
    }

    /** 切换当前配置的日期文案加粗 */
    fun onCaptionBoldChanged(bold: Boolean) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].bold == bold) return  // 状态未变化不处理
        AppPrefs.saveCaptionBold(getApplication(), index, bold)  // 持久化到当前配置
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
        AppPrefs.saveCaptionSize(getApplication(), index, scale)  // 持久化倍数
        reRenderFrame()  // 字号变化，重新渲染
    }

    /** 水印字号全局倍数拖动中：只改内存状态（拼图预览实时跟变），相框等松手再重渲染 */
    fun onWatermarkScaleChanged(scale: Float) {
        _uiState.update {
            it.copy(watermarkScale = scale.coerceIn(WATERMARK_SCALE_MIN, WATERMARK_SCALE_MAX))  // 夹在可用区间
        }
    }

    /** 水印字号全局倍数拖动结束：持久化并重渲染相框成图与风格预览条 */
    fun onWatermarkScaleChangeFinished() {
        AppPrefs.saveWatermarkScale(getApplication(), _uiState.value.watermarkScale)  // 落盘最终倍数
        reRenderFrame()  // 字号变化，重新渲染
    }

    /** 切换水印墨色预设：立即持久化并重渲染，相框与拼图同时跟变 */
    fun onWatermarkInkChanged(ink: WatermarkInk) {
        if (_uiState.value.watermarkInk == ink) return  // 重复选择不处理
        AppPrefs.saveWatermarkInk(getApplication(), ink)  // 按枚举名持久化
        _uiState.update { it.copy(watermarkInk = ink) }  // 更新界面状态
        reRenderFrame()  // 墨色变化，重新渲染
    }

    /** 当前水印样式（字号倍数 + 自定义墨色）：相框四条绘制路径与拼图共用这一份 */
    private fun wmStyle(): WatermarkStyle =
        WatermarkStyle(_uiState.value.watermarkScale, _uiState.value.watermarkInk.color)

    /** 切换当前配置是否按年月日展示天数差 */
    fun onCaptionYmdChanged(enabled: Boolean) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].yearMonthDay == enabled) return  // 状态未变化不处理
        AppPrefs.saveCaptionYmd(getApplication(), index, enabled)  // 持久化到当前配置
        updateActivePreset { it.copy(yearMonthDay = enabled) }  // 更新界面状态
        reRenderFrame()  // 文案内容变化，重新渲染
    }

    /** 当前配置的别名输入：仅用于设置页区分配置，立即持久化，不影响成图 */
    fun onCaptionPresetNameChanged(name: String) {
        val index = _uiState.value.captionPresetIndex  // 当前选中的配置序号
        if (_uiState.value.captionPresets[index].name == name) return  // 名称未变化不处理
        AppPrefs.saveCaptionName(getApplication(), index, name)  // 持久化到当前配置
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
        AppPrefs.saveUnifyEnabled(getApplication(), enabled)  // 持久化开关
        _uiState.update { it.copy(unifyStyleEnabled = enabled) }  // 更新状态
        reRenderFrame()  // 水印风格变化，重新渲染
    }

    /** 勾选/取消某种相框风格是否应用统一水印风格 */
    fun onUnifyStyleToggled(style: FrameStyle, selected: Boolean) {
        val current = _uiState.value.unifyStyles  // 当前生效风格集合
        val next = if (selected) current + style else current - style  // 勾选为加入，取消为移除
        if (next == current) return  // 集合未变化不处理
        AppPrefs.saveUnifyStyles(getApplication(), next.map { it.name }.toSet())  // 持久化名称集合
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
            // 提交涉及目录清理/重命名等磁盘 IO，与偏好落盘一起放 IO 线程
            val imported = withContext(Dispatchers.IO) {
                FontManager.commitFont(app, pending).also {
                    if (it != null) {
                        AppPrefs.saveFontPath(app, it.path)
                        AppPrefs.saveFontName(app, it.displayName)
                    }
                }
            }
            if (imported == null) {
                FontManager.discardFont(pending)  // 提交失败时清理临时文件
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.font_import_failed) }
                return@launch
            }
            // 字形覆盖探测：缺字时系统会逐字回退成系统字体，主动提示避免用户以为字体没生效
            // 只查当前会画出来的文字：固定数字符号 + 自定义水印 + 日期文案
            val probeText = _uiState.value.let { it.customWatermark + (it.captionPreview ?: "") }
            val gaps = withContext(Dispatchers.IO) { FontManager.missingGlyphs(imported.path, probeText) }
            // 更新内存中的字体与界面状态
            customTypeface = typeface
            _uiState.update {
                it.copy(
                    isLoading = false,
                    customFontPath = imported.path,
                    customFontName = imported.displayName,
                    messageResId = if (gaps == null) null else R.string.font_missing_glyphs,  // 无缺字时不弹提示
                    messageArgs = if (gaps == null) emptyList() else listOf(gaps)  // 提示里带上缺失样本
                )
            }
            reRenderFrame()  // 字体变化后重新合成
        }
    }

    /** 恢复系统默认字体：清除记录并删除已导入的字体文件 */
    fun onResetFont() {
        val app = getApplication<Application>()
        val path = _uiState.value.customFontPath  // 当前字体文件路径
        customTypeface = null  // 内存中立即回退系统字体
        AppPrefs.saveFontPath(app, null)  // 清除路径记录
        AppPrefs.saveFontName(app, null)  // 清除名称记录
        _uiState.update { it.copy(customFontPath = null, customFontName = null) }  // 更新界面状态
        // 删除磁盘上的字体文件，避免占用空间
        viewModelScope.launch(Dispatchers.IO) { FontManager.deleteFont(app, path) }
        reRenderFrame()  // 字体变化后重新合成
    }

    /** 保存当前相框图到相册或自定义目录 */
    fun save() = exportFrame(share = false)

    /** 分享当前相框图：与保存同一套导出质量，只是写临时图交给系统面板，不落相册也不动自定义目录 */
    fun share() = exportFrame(share = true)

    /**
     * 导出当前相框图：share=false 写入相册/自定义目录，share=true 写分享临时图
     * 开启"原图分辨率导出"时对 imageUri 全分辨率重新解码并按当前参数重新合成；
     * 解码或合成失败（内存不足等）时自动回退为当前预览图，保证导出总能完成
     */
    private fun exportFrame(share: Boolean) {
        if (saveJob?.isActive == true) return  // 上一次导出未结束：忽略重入，避免两次导出互踩同一张预览图
        val state = _uiState.value
        val preview = state.frameBitmap ?: return
        if (preview.isRecycled) return  // 极端时序下位图已被回收，直接忽略本次保存
        val format = state.exportFormat  // 用户所选的导出格式
        val treeUri = state.saveTreeUri  // 自定义目录，为 null 时保存到系统相册
        val wantFullRes = state.exportFullRes && state.imageUri != null && state.originalBitmap != null
        val app = getApplication<Application>()
        exportProtected.add(preview)  // 标记正在导出，期间禁止延迟回收预览图
        saveJob = viewModelScope.launch(crashGuard) {
            try {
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
                                    customTypeface = customTypeface,
                                    watermark = wmStyle()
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

                // 分享写临时文件（与保存目录无关），保存才写相册/自定义目录
                val shareTarget = if (share) {
                    withContext(Dispatchers.IO) { writeShareImage(app, exportBmp, format, state.fileNamePrefix) }
                } else null
                val success = if (share) shareTarget != null else {
                    withContext(Dispatchers.IO) { saveComposedImage(app, exportBmp, format, treeUri, state.fileNamePrefix) }
                }

                // 临时导出图 Compose 从未绘制过，无需延迟直接回收
                if (tempExport) exportBmp.recycle()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        shareUri = shareTarget,  // 分享成功才带 Uri，界面据此拉起系统面板
                        // 失败提示区分场景：自定义目录失败需引导用户重新选择；分享成功不弹提示，面板本身就是反馈
                        messageResId = when {
                            share -> if (shareTarget == null) R.string.share_failed else null
                            success -> R.string.save_success
                            treeUri != null -> R.string.save_failed_custom
                            else -> R.string.save_failed
                        },
                        messageArgs = if (success && !share) listOf(format.label) else emptyList()  // 保存成功时提示携带格式名
                    )
                }
            } finally {
                // 导出结束解除保护；若预览图已被新渲染替换，补一次延迟回收
                exportProtected.remove(preview)
                if (_uiState.value.frameBitmap !== preview) scheduleRecycle(preview)
            }
        }
    }

    /** 提示消息展示后清除，避免重组时重复弹出 */
    fun onMessageShown() {
        _uiState.update { it.copy(messageResId = null, messageArgs = emptyList()) }
    }

    /** 分享面板拉起后清除事件，避免旋转重建时重复弹出 */
    fun onShareShown() {
        _uiState.update { it.copy(shareUri = null) }
    }

    // ==================== 拼图 ====================

    /** 进入拼图页 */
    fun openCollage() {
        _uiState.update { it.copy(screen = AppScreen.COLLAGE) }
    }

    /**
     * 从图库多选分享直接进九宫格拼图：切页、换成九宫格、把这批图按格子顺序填进去
     * @param uris 分享出来的图片地址，超过格子数只取前 9 张并提示
     */
    fun openCollageWith(uris: List<Uri>) {
        if (uris.isEmpty()) return  // 没带图就当没这回事，别把用户从当前页面踢走
        val known = _uiState.value.collagePhotos.map { it.uri }.toSet()  // 已经在格子上的图
        val fresh = uris.filterNot { it in known }  // 旋转重建、重复投递都会把同一批 uri 再给一次，别导入两遍
        _uiState.update { it.copy(screen = AppScreen.COLLAGE) }  // 直接落到拼图页
        if (fresh.isEmpty()) return  // 这批图早就拼好了，只切页就够，别重置用户已选的版式
        onCollageLayoutChanged(CollageLayout.NINE)  // 九宫格是格子最多的版式，复用它自己的槽位与回收处理最稳
        onCollageImagesPicked(fresh)
        if (fresh.size > COLLAGE_MAX_PHOTOS) {  // 按去重后的数量判断，避免把已在格子上的图也算进超量提示
            _uiState.update {
                it.copy(messageResId = R.string.collage_max_photos, messageArgs = listOf(COLLAGE_MAX_PHOTOS.toString()))
            }
        }
    }

    /** 退出拼图页，回到相框页 */
    fun closeCollage() {
        _uiState.update { it.copy(screen = AppScreen.FRAME) }
    }

    /** 拼图多选图片：按空槽位顺序填入（先选的是主图），满槽或解码失败的图片跳过 */
    fun onCollageImagesPicked(uris: List<Uri>) {
        val app = getApplication<Application>()
        val current = _uiState.value.collagePhotos                 // 已占用槽位的图片
        val slotCount = _uiState.value.collageLayout.slotCount     // 当前版式的格子数
        val free = (0 until slotCount).filter { slot ->            // 还没放图的槽位
            current.none { it.slot == slot }
        }
        val pending = uris.distinct().take(free.size)              // 去重并按空槽数量截断
        if (pending.isEmpty()) {                                   // 没选图或槽位已满
            _uiState.update {
                it.copy(messageResId = R.string.collage_max_photos, messageArgs = listOf(slotCount.toString()))
            }
            return
        }
        collageDecodeJob?.cancel()  // 取消上一次未完成的导入，避免结果错序
        collageDecodeJob = viewModelScope.launch {
            restoreJob?.join()  // 等启动期偏好恢复完成，避免按默认字体绘制水印
            _uiState.update { it.copy(isLoading = true) }
            // 逐张解码到预览尺寸（IO 线程），失败的图片直接跳过；顺手读该张自己的 EXIF 供单图水印用
            val decoded = mutableListOf<Triple<Uri, Bitmap, ShotInfo>>()
            withContext(Dispatchers.IO) {
                pending.forEach { uri ->
                    if (!isActive) return@withContext  // 任务已取消则停止继续解码
                    val bitmap = loadBitmapFromUri(app, uri, COLLAGE_PREVIEW_LONG_SIDE, capToTarget = true) ?: return@forEach
                    decoded += Triple(uri, bitmap, readExifInfo(app, uri))
                }
            }
            // 任务被取消时回收已解码位图并放弃本次导入
            if (!coroutineContext.isActive) {
                decoded.forEach { it.second.recycle() }
                return@launch
            }
            if (decoded.isEmpty()) {
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.load_failed) }
                return@launch
            }
            // 解码期间可能删过图或切换过版式，这里按"当下"的空格子重新分配，避免占进已不存在的格
            val now = _uiState.value
            val freeNow = (0 until now.collageLayout.slotCount).filter { slot ->   // 当前版式仍然空着的格子
                now.collagePhotos.none { it.slot == slot }
            }
            val slots = freeNow.take(decoded.size)
            decoded.drop(slots.size).forEach { it.second.recycle() }  // 没分到格子的图片当场回收
            if (slots.isEmpty()) {                                   // 解码这段时间里格子被占满
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        messageResId = R.string.collage_max_photos,
                        messageArgs = listOf(now.collageLayout.slotCount.toString())
                    )
                }
                return@launch
            }
            val added = decoded.take(slots.size).mapIndexed { index, triple ->
                CollagePhoto(slots[index], triple.first, triple.second, info = triple.third)  // 带上该张的 EXIF，单图水印按格取文案
            }
            _uiState.update {
                it.copy(
                    collagePhotos = (it.collagePhotos + added).sortedBy { photo -> photo.slot },  // 按槽位排序保持可读
                    collageSelectedSlot = added.first().slot,   // 选中刚填入的第一格便于继续操作
                    isLoading = false
                )
            }
            refreshCollageExif()  // 主图可能刚建立，重读其 EXIF
        }
    }

    /** 重读主图 EXIF：拼图的水印行与日期文案始终跟随主图（最小槽位） */
    private fun refreshCollageExif() {
        val app = getApplication<Application>()
        val uri = _uiState.value.collagePhotos.minByOrNull { it.slot }?.uri
        collageExifJob?.cancel()  // 只保留最后一次读取，避免并发完成顺序不定把旧主图 EXIF 留在最后
        collageExifJob = viewModelScope.launch(Dispatchers.IO) {
            val info = if (uri == null) ShotInfo() else readExifInfo(app, uri)
            if (!isActive) return@launch
            // 写回前校验主图没有再次变化，旧结果不得覆盖新结果
            if (_uiState.value.collagePhotos.minByOrNull { it.slot }?.uri != uri) return@launch
            collageExif = info
            // EXIF 是普通字段而非状态，读完后计数 +1 让拼图页重新组合，水印行才会换成新主图的内容
            _uiState.update { it.copy(collageExifStamp = it.collageExifStamp + 1) }
        }
    }

    /**
     * 拼图当前应绘制的水印参数（两层一起给）：
     * 整体层的文本行取自主图 EXIF、样式取自全局设置；单图层的文本按格取自各自 EXIF、样式拼图页自调
     * 风格、自定义水印、拍摄时间开关、天数文案及其字体格式、统一风格、导入字体因此全部与相框共用一套设置
     * 绘制与保存都调用这里，保证预览和导出一致
     */
    private fun computeCollageWatermark(): CollageWatermark {
        val state = _uiState.value
        val style = state.style  // 相框页当前风格（背景模糊/白框/暗色/无框）
        val wm = CollageWatermark(
            lines = watermarkLinesFor(collageExif, style),  // 该风格的水印文本行
            caption = captionFor(collageExif),  // 日期文案行与字体格式
            unify = isUnified(style),  // 该风格是否启用统一水印风格
            typeface = customTypeface,  // 已导入字体
            style = wmStyle(),  // 整体层字号倍数与墨色与相框完全同源
            position = state.collageMarkPosition,  // 整体层锚点
            photoEnabled = state.collagePhotoMarkEnabled,  // 单图层的开关
            photoPosition = state.collagePhotoMarkPosition,  // 单图层统一贴哪一角
            photoStyle = WatermarkStyle(state.collagePhotoMarkScale, state.collagePhotoMarkInk.color),  // 单图层独立样式
            photoMarks = collagePhotoMarks(style)  // 逐格的单图水印内容
        )
        // 色带高度按真实文本与字体度量现量，文字越少照片能占的高度越大（角锚时为 0）；
        // 文字顶破色带上限时逐档缩小字号，避免压到格子
        return fitCollageWatermark(state.collageRatio, wm)
    }

    /**
     * 逐格准备单图水印内容：覆写文本优先（覆写成空白即这格不印），没覆写就用该张自己的 EXIF 行
     * 开关关掉时直接返回空表，渲染层也整层跳过
     */
    private fun collagePhotoMarks(style: FrameStyle): Map<Int, PhotoMark> {
        val state = _uiState.value
        if (!state.collagePhotoMarkEnabled) return emptyMap()  // 开关关掉，整层不必准备内容
        return state.collagePhotos.associate { photo ->
            val text = photo.markText  // 该格的覆写内容，null 表示跟随该张的 EXIF
            photo.slot to when {
                text == null -> PhotoMark(photoMarkLinesFor(photo.info, style), captionFor(photo.info))
                text.isBlank() -> PhotoMark()  // 覆写成空白即这格不印水印
                else -> PhotoMark(listOf(text.trim()))  // 覆写内容按单行展示
            }
        }
    }

    // 单格的自动水印行：只读该张自己的 EXIF，刻意不吃全局自定义水印
    // 全局自定义是整体层的内容，若单格也用它，每格会印出完全相同的一句话，失去"每图独立"的意义
    private fun photoMarkLinesFor(info: ShotInfo, style: FrameStyle): List<String> =
        buildWatermarkLines(
            info,  // 该张的拍摄信息
            style,  // 风格决定行的结构
            "",  // 自定义水印不参与
            _uiState.value.showShotTime,  // 展示拍摄时间
            dayCaptionFor(info)  // 该张自己的日期文案
        )

    /** 点按画布选中某格，传 null 取消选中 */
    fun onCollageSlotTapped(slot: Int?) {
        if (_uiState.value.collageSelectedSlot == slot) return  // 重复选中不处理
        collagePrevSlot = _uiState.value.collageSelectedSlot     // 记下被顶掉的那一格，双击换位要用
        _uiState.update { it.copy(collageSelectedSlot = slot) }
    }

    /** 逐帧更新某格的照片参数（缩放/平移/旋转），空格子忽略 */
    private fun updateCollagePhoto(slot: Int, block: (CollagePhoto) -> CollagePhoto) {
        _uiState.update { state ->
            if (state.collagePhotos.none { it.slot == slot }) return@update state  // 格子已空
            state.copy(collagePhotos = state.collagePhotos.map { if (it.slot == slot) block(it) else it })
        }
    }

    /**
     * 双指捏合缩放某格的画面（以画面中心为锚点，缩到 1 倍以下会露出底板）
     * @param factor 相对上一帧的倍数
     */
    fun zoomCollage(slot: Int, factor: Float) {
        if (!factor.isFinite() || factor == 1f) return  // 无变化或异常倍数
        updateCollagePhoto(slot) { it.zoomedBy(factor) }
    }

    /**
     * 拖动平移某格的画面：与手指位移 1:1 跟手，不锁在格子范围内，拖出去就露出底板
     * @param dxFrac 手指水平位移占画幅宽的比例
     * @param dyFrac 手指垂直位移占画幅高的比例
     * @param band 绘制该帧用的水印带比例，保证平移换算与画面完全同源
     */
    fun panCollage(slot: Int, dxFrac: Float, dyFrac: Float, band: Float) {
        if (dxFrac == 0f && dyFrac == 0f) return  // 没有位移
        val current = _uiState.value  // 平移换算按当前版式与版面参数的格子尺寸，各版式格子大小不同
        updateCollagePhoto(slot) {
            it.pannedBy(dxFrac, dyFrac, current.collageLayout, band, current.collageGeometry)
        }
    }

    /** 把某格的画面顺时针转 90 度：铺满格子的比例按旋转后重算，所以转完仍然是满格 */
    fun rotateCollage(slot: Int) {
        updateCollagePhoto(slot) { it.rotatedBy(90) }
    }

    /** 还原某格的画面：缩放、位置与旋转回到居中铺满格子 */
    fun resetCollageCrop(slot: Int) {
        updateCollagePhoto(slot) { it.resetCrop() }
    }

    /** 给指定槽位放图（不存在则新增，已存在则替换），并回收被换下的预览位图 */
    private fun setCollagePhoto(slot: Int, uri: Uri, bitmap: Bitmap, info: ShotInfo) {
        val replaced = _uiState.value.collagePhotos.firstOrNull { it.slot == slot }?.bitmap
        _uiState.update { state ->
            val next = state.collagePhotos.filter { it.slot != slot } +
                CollagePhoto(slot, uri, bitmap, info = info)  // 新图重读 EXIF，旧的覆写文本随之丢弃
            state.copy(
                collagePhotos = next.sortedBy { it.slot },
                collageSelectedSlot = slot,  // 操作完停在这格，方便连续换图
                isLoading = false
            )
        }
        replaced?.let { scheduleRecycle(it) }  // 延迟回收，避免当前帧仍在绘制
        if (slot == 0) refreshCollageExif()     // 主图换了，水印行要跟着重读
    }

    /** 替换选中格的图片：解码失败时保留原图并提示 */
    fun replaceCollagePhoto(uri: Uri) {
        val slot = _uiState.value.collageSelectedSlot ?: return  // 没选中格子
        val app = getApplication<Application>()
        val previous = replaceJob
        replaceJob = viewModelScope.launch(crashGuard) {
            previous?.cancelAndJoin()  // 只保留最后一次替换；与批量导入分 job，互不打断
            restoreJob?.join()  // 等偏好恢复完成，避免按默认字体绘制水印
            _uiState.update { it.copy(isLoading = true) }
            val decoded = withContext(Dispatchers.IO) {
                val bitmap = loadBitmapFromUri(app, uri, COLLAGE_PREVIEW_LONG_SIDE, capToTarget = true)
                    ?: return@withContext null  // 解码失败，保留原图
                bitmap to readExifInfo(app, uri)  // EXIF 与位图同批读好，回主线程只写一次状态
            }
            if (!coroutineContext.isActive) {  // 等待期间被新任务取消：回收已解码位图
                decoded?.first?.recycle()
                return@launch
            }
            if (decoded == null) {
                _uiState.update { it.copy(isLoading = false, messageResId = R.string.load_failed) }
                return@launch
            }
            // 解码期间该格可能已被删除或版式缩小：不把图"复活"进已不存在的格子
            if (_uiState.value.collagePhotos.none { it.slot == slot }) {
                decoded.first.recycle()
                _uiState.update { it.copy(isLoading = false) }
                return@launch
            }
            setCollagePhoto(slot, uri, decoded.first, decoded.second)
        }
    }

    /**
     * 两格互换图片：只改槽位序号，两张图的位图对象与各自的画面参数（缩放/平移/旋转/水印覆写）都跟着图走，不涉及回收
     * @param to 目标格；它空着时就等于把 from 的图挪过去、from 腾成空格
     * @return 是否真的动了（源格为空格或两格同号都不动）
     */
    private fun swapCollageSlots(from: Int, to: Int): Boolean {
        if (from == to) return false  // 原地不动
        val picked = _uiState.value.collagePhotos.firstOrNull { it.slot == from } ?: return false  // 源格本就空
        val occupant = _uiState.value.collagePhotos.firstOrNull { it.slot == to }  // 目标格里的图，可能为空
        _uiState.update { state ->
            state.copy(
                collagePhotos = state.collagePhotos.mapNotNull { photo ->
                    when (photo.slot) {
                        from -> occupant?.copy(slot = from)  // 有对家就互换，目标格空着则这格腾出来
                        to -> picked.copy(slot = to)          // 这张图挪进目标格
                        else -> photo                         // 其余格子不受影响
                    }
                }.sortedBy { photo -> photo.slot }            // 按槽位排序保持可读
            )
        }
        return true
    }

    /** 把选中格设为主图：与 0 号槽位互换图片，主图为空时直接挪过去 */
    fun onCollageSwapWithMain(slot: Int) {
        if (slot == 0) return  // 已经是主图
        if (!swapCollageSlots(slot, 0)) return  // 选中格是空格，没什么可设
        _uiState.update { it.copy(collageSelectedSlot = 0) }  // 设完把选中落到主图格，便于接着调
        refreshCollageExif()  // 主图换了，水印行要跟着重读
    }

    /**
     * 双击某格 = 让它与「上一格」互换，上一格就是这次点选之前选中的那格
     * 判定放在界面那边（要看两次抬起的间隔），这里只管换；换完把上一格作废，省得第三下连着点又换回去
     */
    fun onCollageSlotDoubleTapped(slot: Int) {
        val other = collagePrevSlot ?: return  // 之前没选过别的格子，没有可换的对象
        collagePrevSlot = null                 // 本次双击用掉这个锚点
        if (!swapCollageSlots(other, slot)) return  // 上一格已经被删空，就不折腾了
        refreshCollageExif()  // 换进来的可能是新的主图（最小槽位），整体水印行要跟着重读
    }

    /** 移除某格图片并回收其预览位图 */
    fun onCollagePhotoRemoved(slot: Int) {
        val removed = _uiState.value.collagePhotos.firstOrNull { it.slot == slot } ?: return
        _uiState.update { state ->
            val next = state.collagePhotos.filter { it.slot != slot }  // 去掉该格
            state.copy(
                collagePhotos = next,
                // 只有所选格被删时才改选，否则保持当前选中不变
                collageSelectedSlot = if (state.collageSelectedSlot == slot) next.minByOrNull { it.slot }?.slot else state.collageSelectedSlot
            )
        }
        scheduleRecycle(removed.bitmap)  // 延迟回收，避免当前帧仍在绘制
        refreshCollageExif()             // 主图被删时主图换成剩下最小槽位
    }

    /** 切换拼图画幅比例 */
    fun onCollageRatioChanged(ratio: CollageRatio) {
        if (_uiState.value.collageRatio == ratio) return  // 重复选择不处理
        _uiState.update { it.copy(collageRatio = ratio) }
    }

    /** 切换拼图底板（同时切换水印的默认墨色与投影） */
    fun onCollagePlateChanged(plate: CollagePlate) {
        if (_uiState.value.collagePlate == plate) return  // 重复选择不处理
        _uiState.update { it.copy(collagePlate = plate) }
    }

    /**
     * 自定义底板色：HSV 滑杆调出来的颜色记作"自定义"档
     * @param color 不透明 ARGB，墨色与投影仍按亮度自动配
     */
    fun onCollagePlateColorChanged(color: Int) {
        val current = _uiState.value.collagePlate
        if (current.color == color) return  // 同一色不触发重绘
        // 色板里正好有同一档时沿用它的名，按钮文案就能显示"底板 酒红"而不是"底板 自定义"
        val named = COLLAGE_PLATE_PALETTE.firstOrNull { it.color == color }
        _uiState.update {
            it.copy(collagePlate = named ?: CollagePlate(COLLAGE_PLATE_CUSTOM_LABEL, color))
        }
    }

    /**
     * 调整拼图留白：格子区随之外扩或内缩，格间缝按固定比例一起变化
     * 只是版面参数改变，逐帧重绘预览就够，不涉及位图重解码
     * @param margin 留白占该轴画幅长度的比例，夹在 0 与 COLLAGE_MARGIN_MAX 之间
     */
    fun onCollageMarginChanged(margin: Float) {
        if (!margin.isFinite()) return  // 滑杆偶发的非数直接忽略
        val next = margin.coerceIn(0f, COLLAGE_MARGIN_MAX)
        if (_uiState.value.collageGeometry.margin == next) return  // 数值没变就不触发重绘
        _uiState.update { it.copy(collageGeometry = it.collageGeometry.copy(margin = next)) }
    }

    /**
     * 调整格子圆角：半径占格子短边的比例，0 为直角，0.5 在正方形格子上就是整圆
     * @param corner 圆角比例，夹在 COLLAGE_CORNER_MIN 与 COLLAGE_CORNER_MAX 之间
     */
    fun onCollageCornerChanged(corner: Float) {
        if (!corner.isFinite()) return  // 滑杆偶发的非数直接忽略
        val next = corner.coerceIn(COLLAGE_CORNER_MIN, COLLAGE_CORNER_MAX)
        if (_uiState.value.collageGeometry.corner == next) return  // 数值没变就不触发重绘
        _uiState.update { it.copy(collageGeometry = it.collageGeometry.copy(corner = next)) }
    }

    /**
     * 切换拼图导出的画幅档位：画布长边越大，每格分到的像素越多，放过的格子也就越清楚
     * 只影响保存时那张导出画布，预览不变；档位越高解码与合成越慢、越吃内存
     */
    fun onCollageExportSideChanged(side: CollageExportSide) {
        if (_uiState.value.collageExportSide == side) return  // 重复选择不处理
        _uiState.update { it.copy(collageExportSide = side) }
    }

    /** 整体水印锚点：信息栏或画幅四角，选角时不再预留底部色带 */
    fun onCollageMarkPositionChanged(pos: MarkPos) {
        if (_uiState.value.collageMarkPosition == pos) return  // 重复选择不处理
        _uiState.update { it.copy(collageMarkPosition = pos) }
    }

    /** 单图水印层的总开关：关掉即所有格子都不印各自的水印 */
    fun onCollagePhotoMarkEnabledChanged(enabled: Boolean) {
        if (_uiState.value.collagePhotoMarkEnabled == enabled) return  // 状态未变化不处理
        _uiState.update { it.copy(collagePhotoMarkEnabled = enabled) }
    }

    /** 单图水印在所有格子里统一贴哪一角 */
    fun onCollagePhotoMarkPositionChanged(pos: MarkPos) {
        if (_uiState.value.collagePhotoMarkPosition == pos) return  // 重复选择不处理
        _uiState.update { it.copy(collagePhotoMarkPosition = pos) }
    }

    /** 单图水印的字号倍数：与整体水印各调各的，只影响单图这一层 */
    fun onCollagePhotoMarkScaleChanged(scale: Float) {
        if (!scale.isFinite()) return  // 滑杆偶发的非数直接忽略
        val next = scale.coerceIn(WATERMARK_SCALE_MIN, WATERMARK_SCALE_MAX)
        if (_uiState.value.collagePhotoMarkScale == next) return  // 数值没变就不触发重绘
        _uiState.update { it.copy(collagePhotoMarkScale = next) }
    }

    /** 单图水印的墨色：DEFAULT 表示白字垫柔和投影 */
    fun onCollagePhotoMarkInkChanged(ink: WatermarkInk) {
        if (_uiState.value.collagePhotoMarkInk == ink) return  // 重复选择不处理
        _uiState.update { it.copy(collagePhotoMarkInk = ink) }
    }

    /**
     * 覆写某一格的水印文本
     * @param text 输入框里的内容；空串记作空白，渲染层据此让这格不印水印
     */
    fun onCollagePhotoMarkTextChanged(slot: Int, text: String) {
        updateCollagePhoto(slot) { if (it.markText == text) it else it.copy(markText = text) }
    }

    /** 让某格回到自动文案：清掉覆写，重新按该张 EXIF 生成 */
    fun onCollagePhotoMarkTextReset(slot: Int) {
        updateCollagePhoto(slot) { if (it.markText == null) it else it.copy(markText = null) }
    }

    /**
     * 切换拼图版式（1 主 2 辅 / 四宫格 / 九宫格）
     * 格子变少时超出容量的槽位连同位图一起丢弃，0 号格（供水印 EXIF 的那格）永远保留
     */
    fun onCollageLayoutChanged(layout: CollageLayout) {
        val current = _uiState.value                                  // 切换瞬间的状态快照
        if (current.collageLayout == layout) return                   // 重复选择不处理
        val kept = current.collagePhotos.filter { it.slot < layout.slotCount }        // 新版式仍然存在的格子
        val dropped = current.collagePhotos.filter { it.slot >= layout.slotCount }.map { it.bitmap }  // 越界格子的位图
        _uiState.update { state ->
            state.copy(
                collageLayout = layout,
                collagePhotos = kept,
                // 选中的格子被裁掉时改选剩下最小的格子，否则保持当前选中
                collageSelectedSlot = state.collageSelectedSlot?.takeIf { it < layout.slotCount }
                    ?: kept.minByOrNull { it.slot }?.slot
            )
        }
        dropped.forEach { scheduleRecycle(it) }  // 延迟回收，避免当前帧仍在绘制
    }

    /** 保存拼图到相册或自定义目录 */
    fun saveCollage() = exportCollage(share = false)

    /** 分享拼图：与保存同一档位、同一套逐格解码，只是写临时图交给系统面板 */
    fun shareCollage() = exportCollage(share = true)

    /**
     * 导出拼图：按所选分辨率档位的画布尺寸，一格一局地现场解码高清图、画完立刻回收（不受预览 1024 限制）
     * 单格解码失败时退回该格的预览位图，保证导出总能完成；内存峰值只有「画布 + 当前这一格」
     * @param share true 写分享临时图，false 写相册/自定义目录
     */
    private fun exportCollage(share: Boolean) {
        if (saveJob?.isActive == true) return  // 上一次导出未结束：忽略重入
        val state = _uiState.value
        val photos = state.collagePhotos  // 当前槽位
        if (photos.isEmpty()) return  // 没有图片不保存
        val app = getApplication<Application>()
        val format = state.exportFormat  // 导出格式
        val treeUri = state.saveTreeUri  // 自定义目录，null 表示系统相册
        val longSide = state.collageExportSide.longSide  // 本次导出的画布长边档位
        // 导出期间这些预览位图可能被回退路径绘制：删图/换图/切版式触发的回收一律跳过它们
        photos.forEach { exportProtected.add(it.bitmap) }
        saveJob = viewModelScope.launch(crashGuard) {
            try {
                _uiState.update { it.copy(isLoading = true) }
                // 保存瞬间取一份水印快照，避免与设置页最新值不一致
                val wm = computeCollageWatermark()
                // 色带比例按本次画幅重新量一次：档位换了画布高度，让位的像素数也该跟着变
                val exportWm = fitCollageWatermark(state.collageRatio, wm, longSide)
                val composed = try {
                    withContext(Dispatchers.IO) {
                        createCollage(
                            photos, state.collageLayout, state.collageRatio, state.collagePlate, exportWm,
                            state.collageGeometry,  // 版面参数与预览同源，导出的留白圆角才和屏幕上看到的一致
                            longSide,
                            acquire = { photo, side ->
                                // 逐张按「这格占多少像素 × 这格放大了几倍」定解码尺寸；已在 IO 线程，走阻塞入口
                                val hi = loadBitmapFromUriBlocking(
                                    app, photo.uri, side, capToTarget = true,
                                    maxBytes = COLLAGE_EXPORT_DECODE_BYTES
                                )
                                // 内存不够时先降预算再解一次（宁可少些细节），彻底解不动才退回这格的预览位图
                                hi ?: loadBitmapFromUriBlocking(
                                    app, photo.uri, side, capToTarget = true,
                                    maxBytes = COLLAGE_EXPORT_DECODE_BYTES / 4
                                )
                            },
                            release = { it.recycle() }  // 画完这格就回收，下一格才有地方放
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 含 OutOfMemoryError 与绘制期异常：报失败而不是让保存把进程顶崩
                    Log.e("PhotoFrameVM", "拼图导出合成失败", e)
                    null
                }
                if (composed == null) {  // 提示用户降到低一档重来
                    _uiState.update {
                        it.copy(isLoading = false, messageResId = R.string.collage_export_oom, messageArgs = emptyList())
                    }
                    return@launch
                }
                // 分享写临时文件（与保存目录无关），保存才写相册/自定义目录
                val shareTarget = if (share) {
                    withContext(Dispatchers.IO) { writeShareImage(app, composed, format, state.fileNamePrefix) }
                } else null
                val ok = if (share) shareTarget != null else {
                    withContext(Dispatchers.IO) { saveComposedImage(app, composed, format, treeUri, state.fileNamePrefix) }
                }
                // 逐格临时位图已在合成过程中回收干净，这里只剩合成图；预览位图仍显示在界面上，不能在这里回收
                composed.recycle()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        shareUri = shareTarget,  // 分享成功才带 Uri，界面据此拉起系统面板
                        messageResId = when {
                            share -> if (shareTarget == null) R.string.share_failed else null  // 分享成功不弹提示，面板即反馈
                            ok -> R.string.save_success
                            else -> R.string.save_failed
                        },
                        messageArgs = if (ok && !share) listOf(format.label) else emptyList()  // 与 save() 一致：失败不带格式参数
                    )
                }
            } finally {
                // 解除保护；导出期间被移出格子的预览位图在这里补一次延迟回收
                photos.forEach { p ->
                    exportProtected.remove(p.bitmap)
                    if (_uiState.value.collagePhotos.none { it.bitmap === p.bitmap }) scheduleRecycle(p.bitmap)
                }
            }
        }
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
        watermarkLinesFor(exifInfo, style)

    // 按给定拍摄信息拼装水印文本：相框用主图 EXIF，拼图用第一张图的 EXIF，逻辑完全共用
    private fun watermarkLinesFor(info: ShotInfo, style: FrameStyle): List<String> =
        buildWatermarkLines(
            info,  // 拍摄信息
            style,  // 风格
            _uiState.value.customWatermark,  // 自定义水印
            _uiState.value.showShotTime,  // 展示拍摄时间
            dayCaptionFor(info)  // 日期文案（未启用时为 null）
        )

    // 计算当前生效的日期文案：开关关闭、当前配置未设置起始日期或照片无拍摄时间时返回 null
    private fun resolveDayCaption(): String? = dayCaptionFor(exifInfo)

    // 按给定拍摄信息计算日期文案
    private fun dayCaptionFor(info: ShotInfo): String? {
        val state = _uiState.value
        if (!state.dayCountEnabled) return null  // 开关关闭不生成
        val preset = state.captionPresets[state.captionPresetIndex]  // 当前选中的配置
        val start = preset.start ?: return null  // 未设置起始日期不生成
        return buildDayCountCaption(info, start, preset.text, preset.yearMonthDay)  // 天数或年月日模板替换
    }

    // 计算当前生效的日期文案及其字体格式，供渲染端按文本匹配应用样式
    private fun resolveCaption(): CaptionLine? = captionFor(exifInfo)

    // 按给定拍摄信息生成文案行（含字体格式）
    private fun captionFor(info: ShotInfo): CaptionLine? {
        val text = dayCaptionFor(info) ?: return null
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
        val composed = try {
            withContext(Dispatchers.IO) {
                createFrame(b, wmLines, state.style, state.bgAlpha.toInt(), state.mainScale, state.rotation, caption, unifyWatermark, customTypeface, wmStyle())
            }
        } catch (e: CancellationException) {
            throw e  // 取消属于正常流程控制，继续向上抛
        } catch (e: Throwable) {
            // 内存不足等：保留旧图并提示，最高频的预览路径不能把进程顶崩
            Log.e("PhotoFrameVM", "预览合成失败", e)
            _uiState.update { it.copy(messageResId = R.string.render_failed, messageArgs = emptyList()) }
            return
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
        val thumbs = try {
            withContext(Dispatchers.IO) {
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
                            customTypeface,  // 已导入字体
                            watermark = wmStyle()  // 水印字号倍数与墨色
                        )
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 缩略图失败不影响主图：保留旧预览条，不额外弹提示
            Log.e("PhotoFrameVM", "风格缩略图生成失败", e)
            return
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
        if (bitmap in exportProtected) return
        viewModelScope.launch {
            delay(RECYCLE_DELAY_MS)
            // 等待期间用户可能点了保存，回收前再次确认未被导出引用
            if (bitmap in exportProtected) return@launch
            bitmap.recycle()
        }
    }

    override fun onCleared() {
        super.onCleared()
        // ViewModel 销毁时释放位图内存；正在被导出引用的位图跳过——
        // 阻塞中的导出 IO 不会被 scope 取消立即打断，回收它们会让导出线程画到已回收位图。
        // 受保护位图在导出线程用完后随 GC 正常释放（Android 8+ 位图内存由 GC 管理）
        val state = _uiState.value
        listOfNotNull(state.originalBitmap, state.frameBitmap).forEach {
            if (it !in exportProtected) it.recycle()
        }
        state.styleThumbs.forEach { if (it.bitmap !in exportProtected) it.bitmap.recycle() }
        state.collagePhotos.forEach { if (it.bitmap !in exportProtected) it.bitmap.recycle() }
    }
}
