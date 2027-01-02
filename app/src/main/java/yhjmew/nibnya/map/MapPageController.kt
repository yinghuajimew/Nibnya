package yhjmew.nibnya.map

import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.util.FontAlertDialog
import yhjmew.nibnya.util.GridMenuDialog
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yhjmew.nibnya.MainActivity
import yhjmew.nibnya.R
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.world.WorldViewModel

/**
 * 「地图」页控制器。
 *
 * ## 交互
 * 1. **不单独选世界**：跟随主页的 `currentWorldFolder`。
 * 2. **没有「生成地形」按钮**：切到地图页就自动加载。
 * 3. **范围 = 预加载半径**（2026-11-19 改）：
 *    - 旧语义「渲染多大一张图」已经不成立了 —— 图是瓦片，没有边界
 *    - 现在选的是「打开世界后先预热多大范围」，滑出这个范围只是首次慢一拍
 *    - `自动` = 完全不预取，只渲染视野内
 *
 * ## 从「一次性渲染」到「瓦片」的迁移
 * 旧流程：`session.render()` → 一张 Bitmap → `mapView.setMap(bmp)`
 * 新流程：`session.createTiles()` → `SaveTiles` → `mapView.setTileSource(tiles)`
 *         然后视图自己按视野请求瓦片，控制器只负责 `centerOn` 和预取。
 *
 * 预取用**空闲时逐块 request** 的方式做，而不是一次性 `request` 全范围：
 * `SaveTiles` 只有 2 个线程，一次性投几千个任务会让首屏都排到后面去。
 */
class MapPageController(
    private val activity: MainActivity,
    private val vm: WorldViewModel,
) {

    private val mapView: MapView? = activity.findViewById(R.id.map_view)
    private val tvWorld: TextView? = activity.findViewById(R.id.tv_map_world)
    private val tvStatus: TextView? = activity.findViewById<TextView>(R.id.tv_map_status)
        ?.apply { AppFont.apply(this) }
    private val tvRadius: TextView? = activity.findViewById(R.id.tv_map_radius)
    private val tvGrid: android.widget.ImageButton? = activity.findViewById(R.id.tv_map_grid)
    private val tvDim: TextView? = activity.findViewById(R.id.tv_map_dim)
    private val btnMore: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_more)

    // ── 抽屉（2026-12-09）──
    private val rowHandle: android.view.View? = activity.findViewById(R.id.row_map_handle)
    private val drawerBody: android.view.View? = activity.findViewById(R.id.layout_drawer_body)
    private val tvDrawerDim: TextView? = activity.findViewById(R.id.tv_drawer_dim)
    private val tvDrawerChunk: TextView? = activity.findViewById(R.id.tv_drawer_chunk)
    /**
     * 视口中心（方块坐标）—— 读数条和抽屉行的**唯一数据源**（2026-12-20）。
     *
     * 由 MapView.onViewportChanged 更新。null = 还没收到过第一帧。
     */
    private var viewCenterX: Int? = null
    private var viewCenterZ: Int? = null

    /** 当前缩放（每方块像素数），抽屉那一行显示用。 */
    private var currentBpp: Float = 0f

    private val tvDrawerBlock: TextView? = activity.findViewById(R.id.tv_drawer_block)
    private val tvDrawerZoom: TextView? = activity.findViewById(R.id.tv_drawer_zoom)
    private val tvAxisStepUnit: TextView? = activity.findViewById(R.id.tv_axis_step_unit)

    /**
     * 抽屉里 ± 按钮的步长单位（2026-12-20）。
     *
     * 0 = 单层（1 格），1 = 分区（16 格）。默认**分区**（用户指定）。
     * 和跳转对话框里的「单格增减」复选框各管各的 —— 那个只作用于弹窗内。
     */
    private var axisUnit = 1
    private val tvDrawerCaret: android.widget.ImageView? = activity.findViewById(R.id.tv_drawer_caret)
    private val etX: android.widget.EditText? = activity.findViewById(R.id.et_axis_x)
    private val etY: android.widget.EditText? = activity.findViewById(R.id.et_axis_y)
    private val etZ: android.widget.EditText? = activity.findViewById(R.id.et_axis_z)
    private val tvAxisChunkX: TextView? = activity.findViewById(R.id.tv_axis_chunk_x)
    private val tvAxisChunkY: TextView? = activity.findViewById(R.id.tv_axis_chunk_y)
    private val tvAxisChunkZ: TextView? = activity.findViewById(R.id.tv_axis_chunk_z)
    private val chipGrid: TextView? = activity.findViewById(R.id.chip_drawer_grid)
    private val chipSelection: TextView? = activity.findViewById(R.id.chip_drawer_selection)
    private val rowSelection: android.view.View? = activity.findViewById(R.id.row_drawer_selection)
    private val tvDrawerSelection: TextView? = activity.findViewById(R.id.tv_drawer_selection)
    private val chipPlayer: TextView? = activity.findViewById(R.id.chip_drawer_player)
    private val chipEntities: TextView? = activity.findViewById(R.id.chip_drawer_entities)
    private val chipBiomes: TextView? = activity.findViewById(R.id.chip_drawer_biomes)
    private val chipSlime: TextView? = activity.findViewById(R.id.chip_drawer_slime)
    private val chipBoundary: TextView? = activity.findViewById(R.id.chip_drawer_boundary)
    private val chipStructures: TextView? = activity.findViewById(R.id.chip_drawer_structures)

    private val btnLocate: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_locate)
    private val btnFit: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_fit)
    private val btnJump: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_jump)
    private val btnSave: TextView? = activity.findViewById(R.id.btn_map_save)

    private val tvPlayerLine: TextView? =
        activity.findViewById(R.id.tv_drawer_player_line)
    private val tvSpawnLine: TextView? =
        activity.findViewById(R.id.tv_drawer_spawn_line)
    private val tvPendingInline: TextView? =
        activity.findViewById(R.id.tv_drawer_pending_inline)
    private val btnMapUndo: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_undo)
    private val btnMapRedo: android.widget.ImageButton? = activity.findViewById(R.id.btn_map_redo)

    /**
     * 存档的图层状态快照（2027-01-02）。
     *
     * 用户：「图层，比如说我在存档里选择了一些图层进行展示，但是我切换
     * 到种子好像是会给他们带过来，应该是各自独立的」。
     * 进入种子预览前存一份存档的图层状态，退出预览时原样恢复；
     * 预览期间使用自己的一套默认值，互不影响。
     */
    private data class LayerSnapshot(
        val gridOn: Boolean,
        val labelsOn: Boolean,
        val playerOn: Boolean,
        val entitiesOn: Boolean,
        val biomesOn: Boolean,
        val slimeOn: Boolean,
        val structuresOn: Boolean,
        val biomeFilter: Set<Int>,
        val biomeFilterExclude: Boolean,
        val entityFilter: Set<String>,
        val entityFilterExclude: Boolean,
        val structureFilterByDim: HashMap<Int, Set<String>>,
        val structureFilterExcludeByDim: HashMap<Int, Boolean>,
        val structureFilterTouchedByDim: HashMap<Int, Boolean>,
    )
    private var previewSavedLayers: LayerSnapshot? = null

    private var gridOn = false
    private var labelsOn = true
    private var playerOn = true
    private var entitiesOn = true

    /**
     * 结构图层（2026-12-23）。
     *
     * 默认关闭 —— 这是唯一一个「推算」出来的图层，开了之后
     * 画的是「按种子应该在这」，不保证游戏里真的生成了
     * （群系不对时结构不会生成）。
     */
    private var structuresOn = false

    /*
     * 结构筛选按维度分开记（2026-12-31）。
     *
     * 用户原话：「我在主世界选择了两个结构，切换到地狱，那么他就会记住
     * 我在主世界选择的展示结构或者是排除……可以在玩家还没有切换掉存档
     * 之前，就可以给每个维度记录单独玩家选择的结构，这样就不会串在一起」。
     *
     * 所以每个维度各存一份「选中集合 + 包含/排除 + 是否手动改过」，
     * 切维度时读的是目标维度那一份；换存档才全部清空。
     */
    private val structureFilterByDim = HashMap<Int, Set<String>>()
    private val structureFilterExcludeByDim = HashMap<Int, Boolean>()
    private val structureFilterTouchedByDim = HashMap<Int, Boolean>()

    /** 当前维度的结构筛选：空集 = 全部。 */
    private var structureFilter: Set<String>
        get() = structureFilterByDim[currentDim] ?: emptySet()
        set(v) { structureFilterByDim[currentDim] = v }

    private var structureFilterExclude: Boolean
        get() = structureFilterExcludeByDim[currentDim] ?: false
        set(v) { structureFilterExcludeByDim[currentDim] = v }

    /**
     * 用户有没有手动改过结构筛选（2026-12-27）。
     *
     * 没改过 → 用 [StructureFinder.Kind.defaults] 的「每维度固定默认」：
     *   主世界：出生点 / 村庄 / 林地府邸 / 要塞
     *   下界：猪灵堡垒(堡垒遗迹) / 下界要塞
     *   末地：末地城
     *
     * 用户原话：「现在不是一点击就会展示全部吗？我的建议是固定一下，
     * 就显示一些固定的……如果需要显示别的，让用户自己去长按出弹窗选择」。
     * 以前 structureFilter 为空 = 显示全部（几十种，一点开满屏）。
     */
    private var structureFilterTouched: Boolean
        get() = structureFilterTouchedByDim[currentDim] ?: false
        set(v) { structureFilterTouchedByDim[currentDim] = v }

    /** 当前维度实际生效的结构筛选集合。 */
    private fun effectiveStructureFilter(): Set<String> =
        if (structureFilterTouched) structureFilter
        else StructureFinder.Kind.defaults(currentDim)

    /**
     * 结构查找用的版本档位（2026-12-23）。
     *
     * null = 自动（跟随存档版本）。用户可以在结构菜单里手动指定。
     */
    private var structureVerManual: StructureFinder.Version? = null
    private var biomesOn = false

    /** 已选的群系 id；空 = 全部（2026-12-12）。 */
    private var biomeFilter: Set<Int> = emptySet()

    /** 群系筛选是「排除」还是「包含」（2026-12-20）。 */
    private var biomeFilterExclude: Boolean = false

    /** 已选的实体 id；空 = 全部（2026-12-18）。同样是会话内临时状态。 */
    private var entityFilter: Set<String> = emptySet()

    /** 实体筛选是「排除」还是「包含」（2026-12-20）。 */
    private var entityFilterExclude: Boolean = false

    /** 遮罩浓度（0..255）。默认 0x8C ≈ 55%，用户可在选择器里调。 */
    private var biomeMaskAlpha: Int = 0x8C
    private var slimeOn = false
    private var drawerExpanded = false

    /** 视图 Y。现在只用于显示和输入；将来「按层查看」才会真正消费它。 */
    private var currentY = 64

    /** 设置页改描边开关时不用重启 —— 直接听 prefs 变化。 */
    private val mapPrefs: android.content.SharedPreferences =
        activity.getSharedPreferences("nibnya_map", android.content.Context.MODE_PRIVATE)

    private val mapPrefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "boundary_loaded" || key == "boundary_visited") {
                syncBoundaryFromSettings()
            }
        }
    private val emptyOverlay: android.view.View? = activity.findViewById(R.id.layout_map_empty)

    /** 种子预览（2027-01-02）：不选存档，直接用种子看群系与结构。 */
    private var previewSeed: Long? = null
    private var previewSource: SeedTerrainSource? = null
    private var previewMask: BiomeMask? = null

    /** 地图页自己的实体编辑器（2026-12-20）。懒加载。 */
    private val entityEditor: EntityEditorOverlay by lazy {
        EntityEditorOverlay(activity as yhjmew.nibnya.MainActivity)
    }

    /** 实体编辑层是否打开（地图页返回键先问它）。 */
    fun isEntityEditorOpen(): Boolean = entityEditor.isOpen

    /** 把返回键交给实体编辑器。@return true = 已消费 */
    fun handleEntityEditorBack(): Boolean = entityEditor.handleBack()

    /** 地址栏等地方需要用到的位置（占位，保持与既有 API 一致）。 */

    /** 当前维度（0 主世界 / 1 下界 / 2 末地）。 */
    private var currentDim: Int = MapSettings.DIM_OVERWORLD

    /**
     * 下次 openWorld 时是否把维度重置回主世界（2026-12-31）。
     *
     * 用户要求重新选择存档时默认回主世界；但内部 reloadMap（删区块、
     * 改群系、区块修复后刷新）也在调 openWorld，那些不该改变维度。
     */
    private var resetDimOnOpen = true

    /** 当前世界目录。null = 主页还没打开世界。 */
    private var folder: String? = null

    /** 预加载半径（区块）。null = 自动（不预取）。 */
    private var preloadRadius: Int? = null

    private var session: MapSession? = null

    /** 地图准备任务（开库、定位、接瓦片）。 */
    private var loadJob: Job? = null

    /** 预取任务。滑动 / 换世界时要取消。 */
    private var preloadJob: Job? = null

    /** 最近一次成功打开的世界，避免重复打开同一个。 */
    private var loadedFolder: String? = null

    /**
     * 地图页不可见时收到「世界重新加载」—— 记下来，等 onShown 再处理
     * （2026-12-18）。
     *
     * 用户是在**主页**重新点世界的，那时地图页 visible=false。
     * 如果 collector 直接跳过，切回地图页时 loadedFolder 仍等于 folder，
     * onShown 的 `if (folder != loadedFolder) openWorld()` 不会触发 ——
     * 结果就是用户看到的「地图没刷新」。所以要有一个待办标记。
     */
    private var pendingReload = false

    /** 页面当前是否可见。底部导航切走时不加载。 */
    private var visible = false

    /*
     * 图层 chip 的固定顺序（2027-01-02）。
     * ⚠️ 必须在 init 之前声明：init 里会调 reflowLayerChips()，
     *    Kotlin 属性初始化按声明顺序执行，声明在后面的话这里读到
     *    null（用户：安装后一打开就崩，Attempt to get length of null array）。
     */
    private val layerChipOrder = intArrayOf(
        R.id.chip_drawer_grid,
        R.id.chip_drawer_selection,
        R.id.chip_drawer_player,
        R.id.chip_drawer_entities,
        R.id.chip_drawer_biomes,
        R.id.chip_drawer_slime,
        R.id.chip_drawer_structures,
        R.id.chip_drawer_boundary,
    )
    private var layerChipsSig: String = ""

    /**
     * 未保存的玩家位置。null = 没有改动。
     *
     * ## 为什么地图页要「攒着改」
     *
     * 之前是「改一次就写一次盘」，用户反馈太碎。BedrockMap 的做法是
     * 攒着改、最后按一次保存 —— 这里照做。
     *
     * 现在只有「玩家位置」一类改动，所以就是一份位置；将来加方块编辑时，
     * 这里会变成一组改动，[updateDirtyUi] 里的计数也随之增加。
     */
    private var pendingPos: MapPlayerPos.Pos? = null

    /** 未保存的重生点改动：(x, y, z)；null = 没改。 */
    private var pendingSpawn: Triple<Int, Int, Int>? = null

    /**
     * 未保存项的出现顺序（2026-12-31）。
     *
     * 用户：「如果用户是先修改出生点，然后再修改玩家，那么就这样显示
     * 『玩家位置待保存   出生点设置待保存』就按照谁先来的顺序」。
     * 存 "pos" / "spawn"，首次修改时加进来，保存或清空时移除。
     */
    private val pendingOrder = ArrayList<String>(2)


    init {
        sweepStaleCopies()

        tvRadius?.setOnClickListener { showRadiusMenu() }
        updateRadiusLabel()

        /* 种子预览按钮（2027-01-02） */
        activity.findViewById<android.widget.Button?>(R.id.btn_map_seed_preview)
            ?.setOnClickListener {
                val et = activity.findViewById<android.widget.EditText?>(R.id.et_map_seed)
                val raw = et?.text?.toString()?.trim().orEmpty()
                val seed = raw.toLongOrNull()
                if (seed == null) {
                    android.widget.Toast.makeText(
                        activity, R.string.map_seed_invalid, android.widget.Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                startSeedPreview(seed, MapSettings.DIM_OVERWORLD)
            }
        /* 种子历史按钮（2027-01-03） */
        activity.findViewById<android.widget.ImageButton?>(R.id.btn_map_seed_history)
            ?.setOnClickListener { showSeedHistoryDialog() }

        /* 随机种子预览（2027-01-02）：不用手输，直接随机一个 64 位种子 */
        activity.findViewById<android.widget.Button?>(R.id.btn_map_seed_random)
            ?.setOnClickListener {
                val seed = randomSeed()
                val et = activity.findViewById<android.widget.EditText?>(R.id.et_map_seed)
                et?.setText(seed.toString())
                startSeedPreview(seed, MapSettings.DIM_OVERWORLD, manual = false)
            }

        /*
         * 点顶栏标题（2027-01-02 用户要求）：无论在未选择存档 / 种子预览 /
         * 正常世界，都可以点左上角标题切换到「选择存档」或「输入种子预览」。
         */
        tvWorld?.setOnClickListener { showWorldTitleMenu() }
        /*
         * 长按左上角标题（2027-01-02）：种子预览时复制完整种子。
         * 标题里显示的种子会被中间省略（7238...969），所以长按复制
         * 必须是 previewSeed 的完整值。非预览时仍弹标题菜单。
         */
        tvWorld?.setOnLongClickListener {
            val seed = previewSeed
            if (seed != null) {
                copyText(seed.toString())
                setStatus(activity.getString(R.string.map_seed_copied, seed))
                true
            } else {
                showWorldTitleMenu()
                true
            }
        }

        /*
         * 装维度配置表（2026-12-18）。
         *
         * ChunkReader 扫子区块用的 yIndex 范围从这张表来 ——
         * 自定义维度可以有自己 min/max 高度，不再写死主世界的 -4..19。
         */
        yhjmew.nibnya.map.DimensionConfig.install(activity)

        /*
         * 维度不跨会话记忆（2026-12-31）。
         *
         * 用户原话：「在上一次存档选择了末地查看完后关闭，再选同样或
         * 别的存档，不会回到主世界而是其他维度」—— 默认每次进来都是
         * 主世界，只有本次会话里手动切维度才改。
         */
        currentDim = MapSettings.DIM_OVERWORLD
        updateDimLabel()
        tvDim?.setOnClickListener { showDimMenu() }
        btnMore?.setOnClickListener { showMoreMenu() }

        /*
         * 用户手动拖动 / 缩放 → 定位按钮退回「未定位」（2026-12-19）。
         *
         * 用户原话：「就像地图应用那样，就是当点击后使用 my_location，
         * 当你滑动的时候，那么会变成 location_searching，
         * 就相当于类似一个失去目标的样子」。
         */
        mapView?.onUserMovedViewport = {
            if (locateFound) setLocateFound(false)
        }

        // 视口读数：中心坐标 + 缩放
        mapView?.onViewportChanged = { cx, cz, bpp ->
            /*
             * 2026-12-09：补上区块坐标。
             *
             * 为什么两个都要：网格和坐标标签都是按区块画的，
             * 但玩家说「我要去 -784」时用的是方块坐标。
             * 以前只有方块坐标，用户得自己除以 16 才能对上网格；
             * 现在两段并排，看哪段都行。
             *
             * 负数用 floorDiv 而不是普通除法：-17 / 16 应该是 -2
             * （属于区块 -2），普通整除会得到 -1。
             */
            /*
             * 视口变了 → 先把最新位置记下来，再统一刷新两处读数（2026-12-20）。
             *
             * 用户原话：「把上面那个读数条和下面的坐标行改成同一个数据源」。
             *
             * 以前是两条各算各的：
             *   · 读数条读 onViewportChanged 的 (cx, cz)
             *   · 抽屉行读 refreshAxisLabels() 里的 baseX/baseZ()（玩家坐标）
             * 两者语义本来就不同，界面上却都用「区块 / 方块」的字样，
             * 用户看到两个不一样的数字只会更困惑。
             *
             * 现在统一以**视口中心**为准：拖动地图时两处一起动，
             * 读数条和抽屉行永远是同一组数字。
             */
            viewCenterX = cx
            viewCenterZ = cz
            currentBpp = bpp
            refreshAxisLabels()
        }
        // 没有世界时不显示读数 —— 空页面上显示「x 0 z 0」只会让人困惑

        /*
         * 区块网格 / 坐标标签 / 玩家标记。状态都存 prefs，下次进来保持。
         *
         * ⚠️ 网格与标签已合并成一个开关（2026-12-17）：点击时两者一起变，
         * 长按只关标签。所以初值必须一致 —— 以前 grid 默认 false、
         * labels 默认 true，会一上来就是「没网格却显示标签」。
         */
        gridOn = activity.prefs?.getBoolean("map_show_grid", false) ?: false
        labelsOn = activity.prefs?.getBoolean("map_show_labels", gridOn) ?: gridOn
        playerOn = activity.prefs?.getBoolean("map_show_player", true) ?: true
        entitiesOn = activity.prefs?.getBoolean("map_show_entities", true) ?: true
        /*
         * 结构层和群系高亮一样是**临时操作**，不跨会话保留（2026-12-24）。
         *
         * 用户原话：「关于结构就像之前的某一个一样。好像是群系。只记录
         * 在内存里，下次再打开同样的存档，而不是记住上次……需要用户自己
         * 每次大退出来软件再次使用的时候，自己手动点击结构进行查找」。
         *
         * 以前 structuresOn 存 prefs、重开还开着；结构查找（尤其 wasm
         * 那几个）是实打实的计算，重开就自动跑一遍既慢又没有预期 ——
         * 改成每次都从关着开始，用户点了才找。
         */
        structuresOn = false
        activity.prefs?.getString("structure_version", null)?.let {
            structureVerManual = runCatching { StructureFinder.Version.valueOf(it) }.getOrNull()
        }
        biomesOn = activity.prefs?.getBoolean("map_show_biomes", false) ?: false
        // 群系高亮是**临时操作**，不跨会话保留（2026-12-12）
        biomeFilter = emptySet()
        // 实体筛选同理（2026-12-18）
        entityFilter = emptySet()
        slimeOn = activity.prefs?.getBoolean("map_show_slime", false) ?: false
        currentY = activity.prefs?.getInt("map_view_y", 64) ?: 64

        mapView?.showGridLabels = labelsOn
        mapView?.showPlayerMarker = playerOn
        mapView?.showEntities = entitiesOn
        mapView?.showBiomes = biomesOn
        mapView?.showSlime = slimeOn && currentDim == 0

        /*
         * 地图页控件跟随主题配色（2026-12-19）。
         *
         * 用户原话：「关于第二张图也可以随着被自定义主题控制着颜色」。
         * 之前 chip / 维度胶囊 / 坐标输入框 / 浮动按钮的颜色全是写死的，
         * 换成粉色主题就变成「粉界面 + 蓝白控件」。见 [MapPalette]。
         *
         * ⚠️ 必须在 applyGrid/applyChips **之前**调用：那两个会用到
         *    chip 的前景/背景色，背景对象要先准备好。
         */
        runCatching {
            val p = activity.prefs ?: activity.getSharedPreferences(
                "nbt_config", android.content.Context.MODE_PRIVATE,
            )
            yhjmew.nibnya.map.MapPalette.apply(activity, p, this)
        }
            .onFailure { yhjmew.nibnya.util.AppLogger.warn("MapPalette", "配色应用失败：${it.message}") }

        applyGrid()
        applyChips()
        applyCrosshair()

        /*
         * 顶栏网格图标与抽屉里那个「网格」chip 是同一个开关的两处入口
         * （2026-12-17）：点击 = 网格+坐标标签一起开/关，
         * 长按 = 只关坐标标签。两处行为必须一致，否则用户会以为坏了。
         */
        tvGrid?.setOnClickListener {
            gridOn = !gridOn
            labelsOn = gridOn
            activity.prefs?.edit()?.putBoolean("map_show_grid", gridOn)?.apply()
            activity.prefs?.edit()?.putBoolean("map_show_labels", labelsOn)?.apply()
            mapView?.showGridLabels = labelsOn
            applyGrid()
            applyChips()
        }
        /*
         * 长按 = 切换坐标标签（2026-12-18 改）。
         *
         * 用户原话：「我点击后它确实有网格坐标，但是我长按确实没问题，
         * 关闭了，但是再次长按就不会展示，我得需要重新开关，它才会展示」。
         *
         * 之前是**单向**的：只有 labelsOn 为 true 时才关，其余情况什么
         * 都不做 —— 第一次长按关掉了标签，第二次长按就永远回不来，
         * 只能靠单击把整个网格重开。现在改成 toggle：
         * 关 → 开 → 关，随便按。
         */
        tvGrid?.setOnLongClickListener {
            labelsOn = !labelsOn
            activity.prefs?.edit()?.putBoolean("map_show_labels", labelsOn)?.apply()
            mapView?.showGridLabels = labelsOn
            applyChips()
            true
        }

        setupDrawer()
        setupFabs()
        reflowLayerChips()
        bindUndoVisibility()
        bindInteractionPause()
        updateDirtyUi()

        /*
         * 玩家头像（2026-12-09）：用图标集里的 player.png（Steve）。
         *
         * decodeResource 失败时返回 null，MapView 会退回自己画的
         * 简易 Steve —— 不会因为一张图缺失就看不见自己。
         */
        try {
            mapView?.setPlayerAvatar(
                android.graphics.BitmapFactory.decodeResource(
                    activity.resources, MinecraftIcons.playerAvatar
                )
            )
        } catch (_: Throwable) {
        }

        /*
         * 设置页里的描边开关只写 prefs，不会通知地图。
         * 以前用户必须在设置里打开、再退出应用重开才能看到线 ——
         * 这里直接监听，改了立刻生效（2026-12-09）。
         */
        mapPrefs.registerOnSharedPreferenceChangeListener(mapPrefsListener)

        // 跟随主页世界
        activity.lifecycleScope.launch {
            vm.currentWorldFolder.collect { f ->
                val changed = f != folder
                folder = f
                updateWorldLabel()
                if (changed) {
                    resetDimOnOpen = true
                    activity.lifecycleScope.launch {
                        dropSessionAndWait()
                        if (visible && folder == f && f != null) openWorld()
                    }
                    return@collect
                }
                if (visible && f != null && f != loadedFolder) openWorld()
            }
        }

        activity.lifecycleScope.launch {
            vm.worldList.collect { updateWorldLabel() }
        }

        /*
         * 编辑器要换掉工作副本时（2026-12-18）。
         *
         * 地图现在会直接借用编辑器的 working_db_*（见 [MapSession] 的
         * sharedFromEditor）。编辑器保存后会把旧工作副本删掉、换一个新
         * 目录 —— 如果地图还握着旧的，句柄就指向一个已被删除的目录。
         *
         * 收到通知：丢弃会话并重开一次（会重新借新目录）。
         */
        vm.onSharedWorkingReplaced = onShared@{ oldDir ->
            val s = session ?: return@onShared
            /*
             * 两种情况都要处理（2026-12-18）：
             *   · sharedFromEditor：借的是编辑器的工作副本
             *   · 编辑器认领了地图的 working_db_map_*：现在那份目录归编辑器了，
             *     它要被换掉 —— 地图也得先放手，否则句柄悬空
             *
             * oldDir == null 表示「Works 整片要清掉了」（clearAllCache），
             * 此时不管借的是哪个目录都得丢会话。
             */
            if (oldDir == null || s.workDir.absolutePath == oldDir) {
                activity.lifecycleScope.launch {
                    if (visible) {
                        dropSessionAndWait()
                        if (folder != null) openWorld()
                    } else {
                        pendingReload = true
                    }
                }
            }
        }

        /*
         * 「重新打开同一个世界」（2026-12-18）。
         *
         * 用户原话：「我重新点击了当前的世界，已经被再次拉取，从游戏里
         * 拿的新的世界存档，但是地图却不会随着用户所选择的地图重新刷新」。
         *
         * `currentWorldFolder` 是 StateFlow：重复赋同一个值不会发射，
         * 所以在主页再点一次同一个世界时，上面那个 collector 根本没反应。
         * 这里改 collect 一个自增计数 —— 每次主动重开都会 +1。
         *
         * ⚠️ 先 dropSessionAndWait()：`openWorld()` 里有
         *    `session ?: ...` 短路，不先丢掉旧会话就不会重抄 db。
         */
        activity.lifecycleScope.launch {
            vm.worldReloadTick.collect { tick ->
                if (tick <= 0) return@collect
                if (!visible || folder == null) {
                    /*
                     * 地图页不可见（用户在主页点的）→ 先记下，等 onShown。
                     * 直接跳过会让切回地图页时什么都不重来。
                     */
                    pendingReload = true
                    return@collect
                }
                activity.lifecycleScope.launch {
                    dropSessionAndWait()
                    if (visible && folder != null) openWorld()
                }
            }
        }
    }

    fun applyBoundary() {
        mapView?.setBoundaryVisible(
            loaded = MapSettings.loadedBoundaryEnabled(activity),
            visited = MapSettings.visitedBoundaryEnabled(activity),
        )
    }

    /** 底部导航切到地图页时调用。 */
    fun onShown() {
        visible = true
        syncBoundaryFromSettings()

        /*
         * 把持久化的图层开关重新灌一遍并强制重绘（2026-12-10）。
         *
         * setter 在值没变时会提前 return、不触发 invalidate ——
         * 从设置页/主页切回来时，如果期间没有任何状态变化，
         * 画面就停在旧的一帧。用户看到的就是「开关是开着的，
         * 但下次打开应用不显示，得重新点一下」。
         */
        mapView?.let { mv ->
            /*
             * 遮罩可能因为「首帧早于 openWorld 的挂载」而缺席，这里补一次。
             *
             * ⚠️ 不能直接在主线程调 s.biomeMask()（2026-12-17 修）。
             *
             * biomeMask() 内部是 `getOrPut { BiomeMask(database().rawDb()) }`
             * —— 第一次会**打开 LevelDB**（删 LOCK/LOG + 可能重试 3 次）。
             * 这一行原来在 UI 线程上跑，切页时若正好要建遮罩，主线程
             * 就被数据库初始化卡住，表现就是「切换页签时无响应/卡死，
             * 也不跳系统 ANR 对话框」。
             *
             * 拆成：后台拿遮罩 → 主线程挂上去。拿不到就不设，不阻塞界面。
             */
            val s = session
            val dim = currentDim
            if (s != null) {
                activity.lifecycleScope.launch {
                    val mask = withContext(Dispatchers.IO) {
                        try {
                            s.biomeMask(dim)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    if (mask != null && s === session && dim == currentDim) {
                        mv.setBiomeMask(mask)
                        mv.invalidate()
                    }
                }
            }
            mv.showEntities = entitiesOn
            mv.showBiomes = biomesOn
            mv.showSlime = slimeOn && currentDim == 0
            mv.invalidate()
        }

        /*
         * 长按地图 → 信息 + 操作（U5-1，2026-12-08）。
         *
         * 挂在 onShown 而不是 init：MapView 在 onHidden 之后仍然存在，
         * 重复挂同一个 lambda 会叠加。这里先置空再设，保证只有一份。
         */
        mapView?.onLongPress = { bx, bz -> showBlockMenu(bx, bz) }

        /*
         * 单击结构图标 → 复制坐标 / 复制传送指令（2026-12-25）。
         */
        mapView?.onStructureTap = { group -> onStructureGroupTap(group) }

        /*
         * 选区变化（2026-12-17）。挂在这里的理由和 onLongPress 一样：
         * onShown 可能被多次调用，重复挂会叠加。
         */
        mapView?.onSelectionChanged = { _ -> updateSelectionUi() }

        /*
         * 选区超过上限时的提示（2026-12-18）。
         *
         * 用户原话：「超过 1024 区块时目前静默丢弃，应明确告知」。
         * 这里只在「真的没选上」时冒一句，多选区超限时不会漏。
         */
        mapView?.onSelectionOverflow = { wanted ->
            setStatus(activity.getString(R.string.map_selection_overflow, wanted, MapView.MAX_SELECTION_CHUNKS))
        }

        /*
         * 没有世界时，视口回到原点并且**禁用拖动/缩放**。
         *
         * 以前这里只改状态栏文字就 return，但 MapView 仍然吃触摸事件 ——
         * 用户在一片黑的空页面上随手一滑，坐标读数就开始跑（截图里
         * x -68 z -287 → x -114 z -309），看起来像地图在动，
         * 实际上什么数据都没有。
         *
         * 锁住手势比「允许滑但什么都不画」诚实：页面本来就是空的。
         */
        if (previewSeed != null) {
            // 种子预览还在：不要退回空态，也不要禁用拖动（无论之前有没有开过存档）
            showEmptyOverlay(false)
            setPreviewUi(true)
            mapView?.setGesturesEnabled(true)
            return
        }
        if (folder == null) {
            mapView?.setGesturesEnabled(false)
            mapView?.resetViewport()
                showEmptyOverlay(true)
            /*
             * 不调用 setStatus：空态层本身已经写着「点击选择存档」，
             * 再冒一个「请先在主页打开一个世界」会自相矛盾 ——
             * 现在根本不需要回主页。
             */
            return
        }
        showEmptyOverlay(false)
        mapView?.setGesturesEnabled(true)

        /*
         * 地图页不可见期间被要求过重载（2026-12-18）→ 现在补做一次。
         *
         * ⚠️ 必须先丢会话：`openWorld()` 里 `session ?: ...` 会短路，
         *    而且 loadedFolder 还是旧值，光 `folder != loadedFolder`
         *    判断不到「内容换了」这件事。
         */
        if (pendingReload) {
            pendingReload = false
            activity.lifecycleScope.launch {
                dropSessionAndWait()
                if (visible && folder != null) openWorld()
            }
            return
        }

        if (folder != loadedFolder) openWorld()
    }

    fun onHidden() {
        visible = false
        // 页面不可见时停掉预取，省电省 IO；瓦片缓存保留，回来还是热的
        preloadJob?.cancel()
        preloadJob = null
    }

    // ── 预加载半径菜单 ──

    /**
     * 让用户选一个存档并打开地图。
     *
     * 由 [MainActivity] 在「地图页黑色区域被点击」时调用 ——
     * 走的是和侧边栏统一的那套 ensureDbLoaded 流程，
     * 所以选完档不需要再回主页点一次。
     */
    fun pickWorld() {
        activity.pickWorldForMap {
            // 选完档：若没在预览且还没打开会话，直接开世界（同存档不触发 collector）
            if (previewSeed == null && folder != null && session == null &&
                loadJob?.isActive != true && visible) {
                openWorld()
            }
        }
    }

    /**
     * 切换「没有打开世界」的空态（2026-12-17 扩展）。
     *
     * ## 为什么不只隐藏覆盖层
     * 以前这里只控制那块黑色覆盖层。但顶栏的维度胶囊、⋮ 菜单、
     * 网格图标、两个浮动按钮都还在 —— 用户在没有存档的页面上
     * 点它们，要么弹出「请先打开世界」，要么干脆什么都不发生。
     *
     * 这就是「永远不可用的菜单项」：它们看着能点，实际无意义。
     * 按上下文直接隐藏，比点了给一句提示更诚实。
     *
     * ## 保留什么
     * 世界名那一栏保留 —— 它是「点击选择存档」的入口。
     */
    private fun showEmptyOverlay(on: Boolean) {
        emptyOverlay?.visibility =
            if (on) android.view.View.VISIBLE else android.view.View.GONE

        val v = if (on) android.view.View.GONE else android.view.View.VISIBLE
        tvDim?.visibility = v
        tvGrid?.visibility = v
        btnMore?.visibility = v
        btnLocate?.visibility = v
        btnFit?.visibility = v
        btnJump?.visibility = v
        // 抽屉在空态下也没有内容可操作，整块收起
        activity.findViewById<android.view.View?>(R.id.layout_map_drawer)?.visibility = v
    }

    // ── 底部抽屉（2026-12-09）──

    /**
     * 准星开关（2026-12-20）。
     *
     * 默认关闭；用户在设置里打开后，地图中心会出现一个十字。
     * 这里只负责把它同步给 MapView —— 开关本身存在
     * [MapSettings.crosshairEnabled]。
     */
    fun applyCrosshair() {
        mapView?.showCrosshair = MapSettings.crosshairEnabled(activity)
    }

    /** 网格开关：顶栏图标 + 抽屉 chip 两处同时反映状态。 */
    private fun applyGrid() {
        mapView?.showChunkGrid = gridOn
        /*
         * 顶栏改成图标后，开关状态只能靠颜色 + 底色表达。
         * 光改颜色在浅色主题下不够（以前吃过这个亏），所以开启时
         * 再加一层淡蓝底 —— 两个通道同时变化，扫一眼就能判断。
         */
        // ImageButton 没有文字色，改用 tint（2026-12-19 换图标后）
        tvGrid?.setColorFilter(
            activity.getColor(if (gridOn) R.color.c_link_lang else R.color.c_map_text_dim)
        )
        // 开/关换图形：关闭是带斜线的网格，开启是实心网格
        tvGrid?.setImageResource(
            if (gridOn) R.drawable.ic_grid_on else R.drawable.ic_grid_off
        )
        /*
         * 顶栏网格图标打开时也垫一层 chip 底色 —— 但要用**主题算出来的**
         * 那份（2026-12-19），否则换成粉主题时这里还是固定的蓝。
         */
        val gridBg = if (gridOn) chipOnBg else null
        if (gridBg != null) {
            tvGrid?.background = gridBg.constantState?.newDrawable()?.mutate()
        } else {
            tvGrid?.setBackgroundResource(0)
        }
        tvGrid?.contentDescription = activity.getString(
            if (gridOn) R.string.map_grid_on else R.string.map_grid_off
        )
        applyChips()
    }

    /** 四个 chip 的外观。 */
    private fun applyChips() {
        applyChip(chipGrid, gridOn)
        /*
         * 选区 chip（2026-12-17）。
         * 高亮 = 当前在多选模式，或已有选中的区块。
         * 不把「有选区」和「在多选模式」分开表达 —— 用户只关心
         * 「现在有没有选着东西」。
         */
        applyChip(
            chipSelection,
            mapView?.selectionMode == true || (mapView?.selectedChunkCount() ?: 0) > 0,
        )
        applyChip(chipPlayer, playerOn)
        /*
         * 实体 chip：高亮 = 开关开着。有筛选时把数量写进文字，
         * 和群系 chip 保持一致（收起抽屉也能知道筛了几个）。
         */
        applyChip(chipEntities, entitiesOn)
        chipEntities?.text = if (entityFilter.isEmpty()) {
            activity.getString(R.string.map_drawer_chip_entities)
        } else {
            activity.getString(R.string.entity_filter_count, entityFilter.size)
        }
        applyChip(chipBiomes, biomesOn)
        /*
         * chip 上带数量（2026-12-12）。
         *
         * 一个开关表达不了「只看森林和沙漠」，所以 chip 变成
         * 「打开选择器」的入口。数量放在文字里，收起抽屉也能知道选了几个。
         */
        chipBiomes?.text = if (biomeFilter.isEmpty()) {
            activity.getString(R.string.map_drawer_chip_biomes)
        } else {
            activity.getString(R.string.biome_filter_count, biomeFilter.size)
        }
        applyChip(chipSlime, slimeOn)
        applyChip(chipStructures, structuresOn)
        val effStruct = effectiveStructureFilter()
        chipStructures?.text = if (effStruct.isEmpty() || !structureFilterTouched) {
            activity.getString(R.string.map_drawer_chip_structures)
        } else {
            activity.getString(R.string.structure_filter_count, effStruct.size)
        }
        applyChip(
            chipBoundary,
            MapSettings.loadedBoundaryEnabled(activity) ||
                MapSettings.visitedBoundaryEnabled(activity),
        )
    }

    /*
     * chip 的两个背景（2026-12-19 起可跟随主题）。
     *
     * 原来直接 `setBackgroundResource(R.drawable.bg_map_chip_on/off)`，
     * 那两个 drawable 里的颜色是写死的（固定蓝 / 固定浅灰），
     * 换主题时 chip 不变色。现在由 [MapPalette] 按当前强调色算好塞进来；
     * 没算过时退回原来的 drawable，保证任何调用顺序下都能显示。
     */
    private var chipOnBg: android.graphics.drawable.Drawable? = null
    private var chipOffBg: android.graphics.drawable.Drawable? = null

    internal fun setChipColors(
        onBg: android.graphics.drawable.Drawable,
        offBg: android.graphics.drawable.Drawable,
    ) {
        chipOnBg = onBg
        chipOffBg = offBg
        applyChips()
    }

    private fun applyChip(v: TextView?, on: Boolean) {
        v?.setTextColor(
            activity.getColor(if (on) R.color.c_link_lang else R.color.c_map_text_dim)
        )
        val bg = if (on) chipOnBg else chipOffBg
        if (bg != null) {
            /*
             * ⚠️ 每个 chip 必须拿一份**新的** drawable。
             * 同一个 Drawable 实例挂到多个控件上时，只有最后一个能显示
             * （它记着唯一的 callback）。constantState.newDrawable() 每次
             * 返回独立副本，正好解决 —— 也别直接 mutate 原对象，
             * 那会污染后面所有 chip。
             */
            v?.background = bg.constantState?.newDrawable()?.mutate()
        } else {
            v?.setBackgroundResource(
                if (on) R.drawable.bg_map_chip_on else R.drawable.bg_map_chip_off
            )
        }
    }

    /*
     * 下面几个是给 [MapPalette] 用的：把主题算出来的 drawable 贴到控件上。
     *
     * 都做成 internal + null 容错 —— 控件找不到（布局改过）时不该崩，
     * 只是那一处不跟随主题而已。
     */

    /**
     * 刷地图页的底色与三级文字（2026-12-19）。
     *
     * 布局里已经引用 `@color/c_map_*`，所以**默认值本来就是对**的；
     * 这里只在用户逐项微调过时把它盖上去。
     *
     * 为什么不用 ColorApplier：它按「控件 id 映射」工作，而地图抽屉里
     * 的文本有几十个没有 id（说明文字、分组标题…），一个个补 id
     * 既啰嗦又容易漏。这里按**颜色角色**递归扫一遍更直接：
     * 「现在是 secondary 色的文字」改成新的 secondary —— 语义完全对应。
     */
    internal fun applyMapSurface(
        surface: Int, text: Int, dim: Int, faint: Int, input: Int,
    ) {
        val act = activity

        // 底色：顶栏、抽屉、抽屉外壳
        listOf(
            R.id.layout_map_drawer,
            R.id.page_map,
        ).forEach { id ->
            act.findViewById<android.view.View?>(id)?.setBackgroundColor(surface)
        }

        val defaultText = act.getColor(R.color.c_map_text)
        val defaultDim = act.getColor(R.color.c_map_text_dim)
        val defaultFaint = act.getColor(R.color.c_map_text_faint)

        val roots = listOfNotNull(
            act.findViewById<android.view.View?>(R.id.page_map),
            act.findViewById<android.view.View?>(R.id.layout_map_drawer),
        )
        /*
         * 按「当前颜色 → 新颜色」映射一遍。
         *
         * 判断依据是**布局里引用的那个资源值**（default*），
         * 它们来自 @color/c_map_*；用户改过之后 currentTextColor
         * 可能已经是上一轮刷进去的值，所以还要再比对一次上一轮
         * 的结果（lastMapText），两层都覆盖到才不会越刷越花。
         */
        fun walk(v: android.view.View) {
            if (v is TextView) {
                val c = v.currentTextColor
                val prev = lastMapText
                when (c) {
                    defaultText, prev?.text -> v.setTextColor(text)
                    defaultDim, prev?.dim -> v.setTextColor(dim)
                    defaultFaint, prev?.faint -> v.setTextColor(faint)
                    else -> {}
                }
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        roots.forEach { walk(it) }
        lastMapText = MapTextColors(text, dim, faint)
    }

    private class MapTextColors(val text: Int, val dim: Int, val faint: Int)

    private var lastMapText: MapTextColors? = null

    internal fun setPillBackground(d: android.graphics.drawable.Drawable) {
        tvDim?.background = d
    }

    internal fun setSaveBadgeBackground(d: android.graphics.drawable.Drawable, textColor: Int) {
        btnSave?.background = d
        /*
         * 文字色也要跟着算（2026-12-19）。
         *
         * 布局里写死 #FFFFFF —— 强调色是浅色主题（赛博霓虹的
         * #00E5FF、琥珀的 #FFB300）时白字几乎看不见。
         * 由 ColorScheme.onColor 按背景亮度决定黑/白。
         */
        btnSave?.setTextColor(textColor)
    }

    internal fun setInputBackgrounds(d: android.graphics.drawable.Drawable) {
        listOf(etX, etY, etZ).forEach { et ->
            et?.background = d.constantState?.newDrawable()?.mutate()
        }
    }

    internal fun setFabBackground(d: android.graphics.drawable.Drawable) {
        // 两个浮动按钮共用同一个形状，各拿一份副本
        listOf(btnLocate, btnFit, btnJump).forEach { b ->
            b?.background = d.constantState?.newDrawable()?.mutate()
        }
    }

    private fun setupDrawer() {
        rowHandle?.setOnClickListener { setDrawerExpanded(!drawerExpanded) }
        setDrawerExpanded(false)

        bindAxis(etX, 0)
        bindAxis(etY, 1)
        bindAxis(etZ, 2)

        activity.findViewById<TextView?>(R.id.btn_axis_x_minus)
            ?.setOnClickListener { stepAxis(0, -axisStep()) }
        activity.findViewById<TextView?>(R.id.btn_axis_x_plus)
            ?.setOnClickListener { stepAxis(0, axisStep()) }
        activity.findViewById<TextView?>(R.id.btn_axis_y_minus)
            ?.setOnClickListener { stepAxis(1, -axisStep()) }
        activity.findViewById<TextView?>(R.id.btn_axis_y_plus)
            ?.setOnClickListener { stepAxis(1, axisStep()) }
        activity.findViewById<TextView?>(R.id.btn_axis_z_minus)
            ?.setOnClickListener { stepAxis(2, -axisStep()) }
        activity.findViewById<TextView?>(R.id.btn_axis_z_plus)
            ?.setOnClickListener { stepAxis(2, axisStep()) }

        /*
         * 步长下拉（2026-12-20）。
         *
         * 用户反馈：「现在玩家进行移动的选择，那个分区是点不动的，
         * 没有办法进行切换」—— 因为上一版把这段 setOnClickListener
         * 漏掉了（只改了 6 个 ± 按钮，下拉本身没挂监听）。
         */
        tvAxisStepUnit?.setOnClickListener {
            val opts = arrayOf(
                activity.getString(R.string.teleport_unit_single),
                activity.getString(R.string.teleport_unit_chunk),
            )
            FontAlertDialog.DlgBuilder(activity)
                .setTitle(R.string.teleport_unit_title)
                .setSingleChoiceItems(opts, axisUnit) { d, w ->
                    axisUnit = w
                    applyAxisUnit()
                    d.dismiss()
                }
                .show()
        }
        applyAxisUnit()

        chipGrid?.setOnClickListener {
            /*
             * 网格 + 标签合成一个 chip（2026-12-17）。
             *
             * 用户原话：「网格跟坐标标签是可以合在一块的，点击就默认
             * 显示网格与坐标标签，长按就是关闭坐标标签」。
             *
             * 两者本来就是同一件事的两个粒度：有网格才需要坐标标签，
             * 标签离开网格也读不出在哪。所以合并成一个开关：
             *   点击 → 网格和标签一起开/关
             *   长按 → 只关标签（保留网格）
             */
            gridOn = !gridOn
            activity.prefs?.edit()?.putBoolean("map_show_grid", gridOn)?.apply()
            labelsOn = gridOn
            activity.prefs?.edit()?.putBoolean("map_show_labels", labelsOn)?.apply()
            mapView?.showGridLabels = labelsOn
            applyGrid()
            applyChips()
            applyCrosshair()
        }
        chipGrid?.setOnLongClickListener {
            /*
             * 长按：切换坐标标签（网格保留）—— 2026-12-18 改成 toggle。
             *
             * 之前只关不开：关掉之后第二次长按没反应，只能单击把
             * 网格整个重开，用户反馈「再次长按就不会展示」。
             *
             * 返回 true 消费事件 —— 不然长按结束后还会补发一次点击，
             * 刚切换好的状态立刻又被翻回去。
             */
            labelsOn = !labelsOn
            activity.prefs?.edit()?.putBoolean("map_show_labels", labelsOn)?.apply()
            mapView?.showGridLabels = labelsOn
            applyChips()
            true
        }
        chipBiomes?.setOnClickListener {
            /*
             * 打开选择器，同时把群系层打开。
             *
             * 用户点这个 chip 的目的几乎一定是「我要看群系」，
             * 还要再点一次开关才生效是多余的一步。
             */
            if (!biomesOn) {
                biomesOn = true
                activity.prefs?.edit()?.putBoolean("map_show_biomes", true)?.apply()
                mapView?.showBiomes = true
            }
            openBiomePicker()
        }
        /*
         * 选区 chip 两段式（2026-12-17，按用户要求）。
         *
         * 用户原话：「实际上可以点击第一次展示这个功能是抽屉的样式，
         * 再点击第二次，那么就展示真正的主功能为弹窗式」。
         *
         * ```
         * 第一次点击 → 进入多选模式，并展开抽屉显示「选区」那一行
         * 第二次点击 → 弹出选区操作面板（反选 / 适配 / 复制列表 / 设置群系…）
         * 长按        → 直接弹操作面板（跳过一次点击）
         * ```
         *
         * ## 为什么第一次不直接弹弹窗
         * 进多选是为了**去地图上框选**，此刻还没有选区，弹一个
         * 空面板只会打断节奏。先展开抽屉让用户看到「已选 0 个」和
         * 「选区操作」入口，选完再点才弹，才是有意义的。
         */
        /*
         * 选区 chip（2026-12-17 按用户要求重做）。
         *
         * 用户原话：「如果未进行任何选区，那么选区那个按钮就应该是
         * 单击关闭跟打开是正常的逻辑，而不是说我再次开启后，然后再去
         * 关闭，它还得需要点击区块，然后我才能关闭。所以我逻辑是这么想的：
         * 单击正常关闭，正常打开。长按那么就打开对应的菜单，如果在
         * 未打开的状态下是不能使用」。
         *
         * ```
         * 单击          → 开 / 关多选模式（正常 toggle）
         * 长按          → 打开选区菜单（未进多选时不给，提示先点开）
         * ```
         *
         * 之前的「第一次点击进多选 + 展开抽屉，第二次点击才弹弹窗」
         * 改错了方向：选完想关掉得先去找区块。现在回到标准开关语义。
         */
        chipSelection?.setOnClickListener {
            toggleSelectionMode()
        }
        chipSelection?.setOnLongClickListener {
            val mv = mapView
            if (mv == null || !mv.selectionMode) {
                /*
                 * 未进入多选时不能用长按菜单 —— 用户说「未打开的状态下
                 * 是不能使用」。给一句提示而不是静默无效。
                 */
                setStatus(activity.getString(R.string.map_selection_need_mode))
                return@setOnLongClickListener true
            }
            showSelectionPanel()
            true
        }

        /*
         * 抽屉里只剩一个「选区操作」按钮（2026-12-18 改回）。
         * 点它再展开操作菜单 —— 不再把五个按钮全铺在抽屉里。
         */
        activity.findViewById<TextView?>(R.id.btn_drawer_selection_actions)
            ?.setOnClickListener { showSelectionPanel() }
        chipSlime?.setOnClickListener {
            slimeOn = !slimeOn
            activity.prefs?.edit()?.putBoolean("map_show_slime", slimeOn)?.apply()
            mapView?.showSlime = slimeOn && currentDim == 0
            applyChips()
        }
        /*
         * 实体 chip（2026-12-18 按用户要求加重）。
         *
         * 用户原话：「实体也可以进行长按去筛选出要展示的或者不展示的，
         * 就像群系那样，但是他实际上点击的行为像选区那样，但是不会有
         * 另一个多出来的选择，只有点击开和关，以及长按它是有一个菜单
         * 显示出来」。
         *
         * ```
         * 单击 → 开 / 关（和以前一样，纯 toggle）
         * 长按 → 筛选菜单（选哪些实体画、哪些不画）
         * ```
         *
         * 与选区 chip 的差别：实体这里**不要求**先打开才能长按 ——
         * 筛选本身和「看不看实体」是两件事。群系那边也是直接弹选择器。
         */
        chipEntities?.setOnClickListener {
            entitiesOn = !entitiesOn
            activity.prefs?.edit()?.putBoolean("map_show_entities", entitiesOn)?.apply()
            mapView?.showEntities = entitiesOn
            applyChips()
        }
        chipEntities?.setOnLongClickListener {
            openEntityPicker()
            true
        }
        chipPlayer?.setOnClickListener {
            playerOn = !playerOn
            activity.prefs?.edit()?.putBoolean("map_show_player", playerOn)?.apply()
            mapView?.showPlayerMarker = playerOn
            applyChips()
        }
        /*
         * 结构 chip（2026-12-23）。
         * 单击 → 开 / 关；长按 → 筛选菜单。
         * 和实体 chip 一样的交互，用户已经熟悉。
         */
        /*
         * 结构 chip（2026-12-25 第二次改）。
         *
         * 用户原话：「关于结构应该像实体那样，单击状态是可以开和关，
         * 长按就可以进行寻找对应的结构」。
         *
         * 所以：
         *   单击 → 开 / 关结构层（和实体 chip 一样，纯 toggle）
         *   长按 → 结构菜单：筛选结构… / 找最近的 X… / 版本
         */
        chipStructures?.setOnClickListener {
            structuresOn = !structuresOn
            /* 只在本次会话内生效，不写 prefs（2026-12-24） */
            mapView?.showStructures = structuresOn
            applyChips()
        }
        chipStructures?.setOnLongClickListener {
            openStructurePicker()
            true
        }
        chipBoundary?.setOnClickListener {
            /*
             * 一个 chip 管两个设置（已加载 / 已访问）。
             *
             * 底图上的两条描边本来是两个独立开关，但对抽屉来说
             * 「边界」就是一个概念 —— 拆成两个 chip 只会让人犹豫。
             * 需要分别控制时去设置页。
             */
            val on = !(MapSettings.loadedBoundaryEnabled(activity) ||
                MapSettings.visitedBoundaryEnabled(activity))
            MapSettings.setLoadedBoundaryEnabled(activity, on)
            MapSettings.setVisitedBoundaryEnabled(activity, on)
            mapView?.setBoundaryVisible(loaded = on, visited = on)
            applyChips()
        }
    }

    private fun setDrawerExpanded(expanded: Boolean) {
        drawerExpanded = expanded
        drawerBody?.visibility =
            if (expanded) android.view.View.VISIBLE else android.view.View.GONE
        tvDrawerCaret?.setImageResource(
            if (expanded) R.drawable.ic_arrow_drop_down else R.drawable.ic_arrow_drop_up
        )
        if (expanded) refreshAxisLabels()
    }

    /** 回车 / 失焦都提交，避免用户以为「改了但没生效」。 */
    private fun bindAxis(et: android.widget.EditText?, axis: Int) {
        if (et == null) return
        et.setOnEditorActionListener { v, _, _ ->
            commitAxis(axis, (v as? android.widget.EditText)?.text?.toString() ?: "")
            v.clearFocus()
            true
        }
        et.setOnFocusChangeListener { v, hasFocus ->
            if (!hasFocus) {
                commitAxis(axis, (v as? android.widget.EditText)?.text?.toString() ?: "")
            }
        }
        /*
         * 边打边刷新上面那行读数（2026-12-20）。
         *
         * 用户原话：「用户手动进行移动玩家这样子也方便看」。
         * 只在提交（失焦 / 回车）时更新的话，输到一半那行还是旧值，
         * 看不出自己正在改成什么。
         */
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                updatePlayerLine()
            }
        })
    }

    /**
     * 刷新「玩家 → (x, y, z)」那一行。
     *
     * 优先读三个输入框里**正在编辑**的数字，拿不到才用 pending / 存档值。
     * 这样打字时数字就是眼前这个，而不是上次提交的结果。
     */
    private fun updatePlayerLine() {
        val x = etX?.text?.toString()?.trim()?.toIntOrNull() ?: baseX()
        val y = etY?.text?.toString()?.trim()?.toIntOrNull() ?: baseY()
        val z = etZ?.text?.toString()?.trim()?.toIntOrNull() ?: baseZ()
        tvPlayerLine?.text = activity.getString(R.string.map_player_line, x, y, z)
    }

    // ── 未保存改动（2026-12-09）──

    /* ── 撤销 / 重做（2026-12-20）────────────────────────────
     *
     * 用户原话：「在地图上修改的任何一步，比如说传送玩家或者是说修改
     * 某一个实体，有一个撤销和重做」。
     *
     * ## 为什么记「反向操作」而不是全量快照
     * 一个存档的 db 有几十上百 MB，每步都存快照不现实。
     * 而这里的写操作都是**可逆的定位类操作**：
     *   · 传送玩家  → 记下传送前的 Pos，撤销就是传回去
     *   · 设置重生点 → 记下原来的 SpawnX/Y/Z，撤销就是写回去
     * 所以每步只记一个小对象。
     */
    private data class UndoStep(
        val kind: Int,
        val x: Int, val y: Int, val z: Int,
        val dim: Int,
        /**
         * 删除区块的撤销数据（2026-12-31）：每个区块的 (cx, cz, 键值快照)。
         * 其它 kind 为空。
         */
        val chunkSnapshots: List<Triple<Int, Int, List<Pair<ByteArray, ByteArray>>>> = emptyList(),
    )

    private val undoStack = ArrayDeque<UndoStep>()
    private val redoStack = ArrayDeque<UndoStep>()

    /** [UndoStep.kind] 的取值（2026-12-20）。 */
    private val UNDO_PLAYER = 0
    private val UNDO_SPAWN = 1
    private val UNDO_CHUNK_DELETE = 2

    /**
     * 当前维度真实存在的区块（已排序）。
     *
     * null = 还在后台扫描；那时描边退回到渲染采样集合，
     * 扫完会 invalidate 一次，线随即变成准确的那一版。
     */
    @Volatile
    private var chunkKeys: LongArray? = null

    /** 当前显示 / 编辑依据的位置：有未保存改动就用改动，否则用存档里的。 */
    private fun playerBase(): MapPlayerPos.Pos? = pendingPos ?: session?.playerPos

    private fun baseX(): Int = playerBase()?.x?.toInt() ?: (mapView?.centerBlockX ?: 0)
    private fun baseY(): Int = playerBase()?.y?.toInt() ?: currentY
    private fun baseZ(): Int = playerBase()?.z?.toInt() ?: (mapView?.centerBlockZ ?: 0)

    private fun commitAxis(axis: Int, raw: String) {
        val v = raw.trim().toIntOrNull()
        if (v == null) {
            // 输入了非数字：还原成当前值，而不是留着一段错的内容
            refreshAxisLabels()
            return
        }
        applyPending(
            when (axis) {
                0 -> MapPlayerPos.Pos(
                    v.toDouble(), baseZ().toDouble(), baseY().toDouble(), currentDim,
                )
                1 -> MapPlayerPos.Pos(
                    baseX().toDouble(), baseZ().toDouble(),
                    v.coerceIn(Y_MIN, Y_MAX).toDouble(), currentDim,
                )
                else -> MapPlayerPos.Pos(
                    baseX().toDouble(), v.toDouble(), baseY().toDouble(), currentDim,
                )
            }
        )
    }

    /**
     * 步进：±16。
     *
     * X / Z 是一整个区块；Y 用 16 是因为高度层通常按 sub-chunk 对齐
     * （-64 / 0 / 16 / 32 …）。要精确值就点数字直接输入。
     */
    /** ± 按钮当前步长：单层 1 格，分区 16 格。 */
    private fun axisStep(): Int = if (axisUnit == 0) 1 else 16

    /** 把步长单位同步到下拉的文字上。 */
    private fun applyAxisUnit() {
        updatePlayerLine()
        tvAxisStepUnit?.text = activity.getString(
            if (axisUnit == 0) R.string.teleport_unit_single
            else R.string.teleport_unit_chunk
        )
    }

    private fun stepAxis(axis: Int, delta: Int) {
        applyPending(
            when (axis) {
                0 -> MapPlayerPos.Pos(
                    (baseX() + delta).toDouble(), baseZ().toDouble(),
                    baseY().toDouble(), currentDim,
                )
                1 -> MapPlayerPos.Pos(
                    baseX().toDouble(), baseZ().toDouble(),
                    (baseY() + delta).coerceIn(Y_MIN, Y_MAX).toDouble(), currentDim,
                )
                else -> MapPlayerPos.Pos(
                    baseX().toDouble(), (baseZ() + delta).toDouble(),
                    baseY().toDouble(), currentDim,
                )
            }
        )
    }

    /** 记录一次改动：更新标记、输入框、保存按钮。 */
    /** 记下某类改动首次出现的顺序（2026-12-31，见 pendingOrder）。 */
    private fun markPendingFirst(tag: String) {
        if (!pendingOrder.contains(tag)) pendingOrder.add(tag)
    }

    private fun applyPending(pos: MapPlayerPos.Pos) {
        if (pendingPos == null) markPendingFirst("pos")
        pendingPos = pos.copy(
            x = pos.x.coerceIn(-WORLD_LIMIT.toDouble(), WORLD_LIMIT.toDouble()),
            z = pos.z.coerceIn(-WORLD_LIMIT.toDouble(), WORLD_LIMIT.toDouble()),
        )
        refreshAxisLabels()
        syncPlayerMarker()
        updateDirtyUi()
    }

    /** 显示 / 隐藏「保存」按钮与「待保存」行。 */
    private fun updateDirtyUi() {
        // 现在有两类改动：玩家位置、重生点
        val count = (if (pendingPos != null) 1 else 0) +
            (if (pendingSpawn != null) 1 else 0)
        val dirty = count > 0
        btnSave?.visibility =
            if (dirty) android.view.View.VISIBLE else android.view.View.GONE

        // 玩家/重生点行：有 pendingSpawn 显示待保存目标；否则显示存档 Spawn
        val spawnPos = pendingSpawn ?: session?.spawnPoint()
        if (spawnPos != null) {
            tvSpawnLine?.visibility = android.view.View.VISIBLE
            tvSpawnLine?.text = activity.getString(
                R.string.map_pending_spawn,
                spawnPos.first, spawnPos.second, spawnPos.third,
            )
        } else {
            tvSpawnLine?.visibility = android.view.View.GONE
        }

        /*
         * 待保存提示行（2026-12-31）：
         * 玩家/重生点下面一行，按修改先后顺序显示
         *   「玩家位置待保存」「出生点设置待保存」
         * 用户：「如果用户是先修改出生点，然后再修改玩家，那么就这样显示
         *   『玩家位置待保存   出生点设置待保存』就按照谁先来的顺序」。
         */
        if (dirty) {
            val parts = ArrayList<String>(2)
            for (tag in pendingOrder) {
                if (tag == "pos" && pendingPos != null) {
                    parts += activity.getString(R.string.map_pending_player_only)
                } else if (tag == "spawn" && pendingSpawn != null) {
                    parts += activity.getString(R.string.map_pending_spawn_only)
                }
            }
            // 兜底：万一顺序表缺项，按 pos 再 spawn 补上
            if (pendingPos != null && !parts.contains(activity.getString(R.string.map_pending_player_only))) {
                parts.add(0, activity.getString(R.string.map_pending_player_only))
            }
            if (pendingSpawn != null && !parts.contains(activity.getString(R.string.map_pending_spawn_only))) {
                parts += activity.getString(R.string.map_pending_spawn_only)
            }
            tvPendingInline?.visibility = android.view.View.VISIBLE
            tvPendingInline?.text = parts.joinToString("   ")
        } else {
            tvPendingInline?.visibility = android.view.View.GONE
            tvPendingInline?.text = ""
        }
    }

    /** 放弃未保存改动，回到存档里的位置。 */
    private fun clearPending() {
        if (pendingPos == null && pendingSpawn == null) return
        pendingPos = null
        pendingSpawn = null
        pendingOrder.clear()
        refreshAxisLabels()
        syncPlayerMarker()
        updateDirtyUi()
    }

    /**
     * 把玩家坐标同步到抽屉的把手和三轴。
     *
     * 现在是「玩家坐标」而不是「视图坐标」：输入框用来传送到某处，
     * 看地图靠拖动。视口的坐标在左上角那个浮层里，两处不混。
     *
     * 输入框正在编辑时不覆盖 —— 否则用户打到一半数字会被刷掉。
     */
    private fun refreshAxisLabels() {
        val x = baseX()
        val y = baseY()
        val z = baseZ()

        /*
         * 抽屉那一行改成读**视口中心**，和左上角读数条完全一致（2026-12-20）。
         *
         * 用户原话：「把上面那个读数条和下面的坐标行改成同一个数据源」。
         * 以前这里读的是玩家坐标（baseX/baseZ），读数条读的是视口，
         * 不动的时候就已经是两个数，拖动之后差得更远。
         *
         * 下面三轴输入框仍然读玩家坐标 —— 那是「传送去某处」的输入，
         * 和「现在看着哪」是两件事，不该混。
         */
        val vx = viewCenterX ?: x
        val vz = viewCenterZ ?: z
        tvDrawerChunk?.text = activity.getString(
            R.string.map_drawer_chunk_fmt, floorDiv(vx, 16), floorDiv(vz, 16),
        )
        tvDrawerBlock?.text = activity.getString(
            R.string.map_drawer_block_fmt, vx, vz,
        )
        /*
         * 缩放也放在这一行（2026-12-20）。
         *
         * 原来它在地图左上角那条深灰读数里，现在读数条删掉了 ——
         * 用户嫌两处数字重复。缩放只有这里一处显示。
         */
        tvDrawerZoom?.text = activity.getString(
            R.string.map_drawer_zoom_fmt, formatBpp(currentBpp),
        )

        tvAxisChunkX?.text = "(${floorDiv(x, 16)})"
        tvAxisChunkY?.text = "(${floorDiv(y, 16)})"
        tvAxisChunkZ?.text = "(${floorDiv(z, 16)})"

        setIfIdle(etX, x.toString())
        setIfIdle(etY, y.toString())
        setIfIdle(etZ, z.toString())
        updatePlayerLine()
    }

    private fun setIfIdle(et: android.widget.EditText?, text: String) {
        if (et == null || et.hasFocus()) return
        if (et.text.toString() != text) et.setText(text)
    }

    /**
     * 后台扫描当前维度的区块集合（2026-12-09）。
     *
     * 全库遍历，必须离开主线程。扫完只 invalidate 一次，
     * 描边会从「采样版」换成「真实版」。
     */
    private fun loadChunkKeys(s: MapSession, dim: Int) {
        chunkKeys = null
        activity.lifecycleScope.launch {
            val keys = withContext(Dispatchers.IO) {
                try {
                    s.chunkKeys(dim)
                } catch (_: Throwable) {
                    LongArray(0)
                }
            }
            // 期间可能换了世界或维度，那就别把旧结果按上去
            if (s === session && dim == currentDim) {
                chunkKeys = keys
                mapView?.invalidate()
                AppLogger.info("MapPage", "区块索引就绪：${keys.size} 个")
            }
        }
    }

    /**
     * 后台扫描实体并挂到地图上（2026-12-09）。
     *
     * 和区块索引一样是全库遍历，必须离开主线程。
     * 实体是存档快照，进页面扫一次就够。
     */
    private fun loadEntities(s: MapSession, dim: Int) {
        /*
         * ⚠️ 这里只能清实体，**绝不能碰群系遮罩**（2026-12-12）。
         *
         * 这个坑复发过两次：上一次是 setBiomeSource(null)，改名成
         * setBiomeMask 之后又原样带过来了。loadEntities 紧跟在
         * openWorld 之后执行，会把刚挂好的遮罩清成 null ——
         * 表现就是「怎么调都完全没有遮罩，日志里连一行都没有」
         * （drawBiomeMask 第一行就 return 了）。
         */
        mapView?.setEntities(emptyList())
        activity.lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                try {
                    s.entities(dim)
                } catch (e: Throwable) {
                    yhjmew.nibnya.util.AppLogger.warn("MapPage", "实体扫描失败：${e.message}")
                    emptyList()
                }
            }
            if (s === session && dim == currentDim) {
                mapView?.setEntities(list)
                yhjmew.nibnya.util.AppLogger.info("MapPage", "实体就绪：${list.size} 个")
            } else {
                yhjmew.nibnya.util.AppLogger.info(
                    "MapPage", "实体扫描完成但已切走（${list.size} 个，丢弃）"
                )
            }
        }
    }

    /** 设置页改了描边开关后立刻同步到地图（含抽屉 chip 的外观）。 */
    private fun syncBoundaryFromSettings() {
        applyBoundary()
        applyChips()
    }

    // ── 群系筛选（2026-12-12）──

    private fun openBiomePicker() {
        BiomePickerDialog.show(
            activity,
            biomeFilter,
            exclude = biomeFilterExclude,
            alpha = biomeMaskAlpha,
            onAlphaPreview = { a ->
                biomeMaskAlpha = a
                mapView?.setBiomeMaskAlpha(a)
            },
            onPreview = { ids, ex ->
                // 实时预览：勾一下就立刻看到效果（模式切换也算）
                mapView?.setBiomeFilter(ids, ex)
            },
            onDone = { ids, ex ->
                /*
                 * 只在本次会话内生效，不写 prefs（2026-12-12）。
                 *
                 * 用户反馈：上次选的群系留到下次，进地图就是一片灰，
                 * 还得挨个取消勾选才能重新选 —— 而它本来只是
                 * 「临时看一眼」的操作。Chunkbase 的高亮同理，刷新就没了。
                 */
                biomeFilter = ids
                biomeFilterExclude = ex
                mapView?.setBiomeFilter(ids, ex)
                mapView?.showBiomes = true
                biomesOn = true
                applyChips()
            },
        )
    }

    // ── 实体筛选（2026-12-18）──

    /**
     * 打开实体筛选（长按实体 chip）。
     *
     * 列的是**当前存档里真实出现过的**实体，不是固定全集 ——
     * 存档里没有僵尸却列一个「僵尸」，勾了也什么都看不到。
     */
    private fun openEntityPicker() {
        val mv = mapView ?: return
        val counts = mv.entityTypeCounts()
        if (counts.isEmpty()) {
            setStatus(activity.getString(R.string.entity_filter_empty))
            return
        }
        EntityPickerDialog.show(
            activity,
            all = counts,
            selected = entityFilter,
            exclude = entityFilterExclude,
            onPreview = { ids, ex ->
                // 实时预览：勾一下（或切模式）立刻看到效果
                mv.setEntityFilter(ids, ex)
            },
            onDone = { ids, ex ->
                entityFilter = ids
                entityFilterExclude = ex
                mv.setEntityFilter(ids, ex)
                // 筛了东西却把实体层关着，等于什么都没发生 —— 顺手打开
                if (ids.isNotEmpty() && !entitiesOn) {
                    entitiesOn = true
                    activity.prefs?.edit()?.putBoolean("map_show_entities", true)?.apply()
                    mv.showEntities = true
                }
                applyChips()
            },
        )
    }

    // ── 结构筛选（2026-12-23）──

    /**
     * 当前该用哪个版本档位查找结构。
     *
     * 手动指定优先；否则跟随存档版本（[structureVerAuto]）。
     */
    private fun effectiveStructureVer(): StructureFinder.Version =
        structureVerManual ?: structureVerAuto

    /** 从存档读到的版本（openWorld 里填）。 */
    private var structureVerAuto: StructureFinder.Version = StructureFinder.Version.V26_70

    /**
     * 打开「选择结构查找版本」菜单。
     */
    /** 筛选对话框里那个「版本：xxx」的文字（选完版本后要刷新它）。 */
    private var structureVerLabelView: android.widget.TextView? = null

    private fun openStructureVersionMenu() {
        val versions = StructureFinder.Version.entries
        val labels = ArrayList<String>()
        labels.add(activity.getString(R.string.structure_version_auto, structureVerAuto.label))
        versions.forEach { labels.add(it.label) }

        val cur = structureVerManual
        val checked = if (cur == null) 0 else versions.indexOf(cur) + 1

        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.structure_version_title))
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                structureVerManual = if (which == 0) null else versions[which - 1]
                activity.prefs?.edit()?.putString(
                    "structure_version", structureVerManual?.name,
                )?.apply()
                mapView?.structureVer = effectiveStructureVer()
                mapView?.invalidate()
                d.dismiss()
                applyChips()
                structureVerLabelView?.text = activity.getString(
                    R.string.structure_menu_version, effectiveStructureVer().label,
                )
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }


    /** 结构 → 图标资源 id（筛选对话框用；MapView 里有同名私有实现）。 */
    private fun structureIconRes(k: StructureFinder.Kind): Int = when (k) {
        StructureFinder.Kind.VILLAGE -> R.drawable.ic_struct_village
        StructureFinder.Kind.WITCH_HUT -> R.drawable.ic_struct_witch_hut
        StructureFinder.Kind.DESERT_TEMPLE -> R.drawable.ic_struct_desert_temple
        StructureFinder.Kind.JUNGLE_TEMPLE -> R.drawable.ic_struct_jungle_temple
        StructureFinder.Kind.IGLOO -> R.drawable.ic_struct_igloo
        StructureFinder.Kind.TRIAL_CHAMBER -> R.drawable.ic_struct_trial_chamber
        StructureFinder.Kind.RUINED_PORTAL -> R.drawable.ic_struct_ruined_portal
        StructureFinder.Kind.SHIPWRECK -> R.drawable.ic_struct_shipwreck
        StructureFinder.Kind.OCEAN_RUIN -> R.drawable.ic_struct_ocean_ruin
        StructureFinder.Kind.OCEAN_MONUMENT -> R.drawable.ic_struct_ocean_monument
        StructureFinder.Kind.WOODLAND_MANSION -> R.drawable.ic_struct_mansion
        StructureFinder.Kind.PILLAGER_OUTPOST -> R.drawable.ic_struct_outpost
        StructureFinder.Kind.ANCIENT_CITY -> R.drawable.ic_struct_ancient_city
        StructureFinder.Kind.TRAIL_RUIN -> R.drawable.ic_struct_trail_ruin
        StructureFinder.Kind.MINESHAFT -> R.drawable.ic_struct_mineshaft
        StructureFinder.Kind.NETHER_FORTRESS -> R.drawable.ic_struct_nether_fortress
        StructureFinder.Kind.BASTION -> R.drawable.ic_struct_bastion_units
        StructureFinder.Kind.END_CITY -> R.drawable.ic_struct_end_city
        StructureFinder.Kind.STRONGHOLD -> R.drawable.ic_struct_stronghold
        StructureFinder.Kind.BURIED_TREASURE -> R.drawable.ic_struct_buried_treasure
        StructureFinder.Kind.DESERT_WELL -> R.drawable.ic_struct_desert_well
        StructureFinder.Kind.AMETHYST_GEODE -> R.drawable.ic_struct_amethyst
        StructureFinder.Kind.RUINED_PORTAL_NETHER -> R.drawable.ic_struct_ruined_portal
        StructureFinder.Kind.ABANDONED_CAMP -> R.drawable.ic_struct_abandoned_camp
        StructureFinder.Kind.RAVINE -> R.drawable.ic_struct_ravine
        StructureFinder.Kind.DUNGEON -> R.drawable.ic_struct_dungeon
        StructureFinder.Kind.FOSSIL -> R.drawable.ic_struct_fossil
        StructureFinder.Kind.FOSSIL_NETHER -> R.drawable.ic_struct_fossil_ghast
        StructureFinder.Kind.ORE_VEIN -> R.drawable.ic_struct_raw_iron
        StructureFinder.Kind.CAVE -> R.drawable.ic_struct_cave
        StructureFinder.Kind.LAVA_POOL -> R.drawable.ic_struct_cave_lava
        StructureFinder.Kind.END_GATEWAY -> R.drawable.ic_struct_end_gateway
        StructureFinder.Kind.GOLDEN_APPLE -> R.drawable.ic_struct_golden_apple
        StructureFinder.Kind.SPAWN -> R.drawable.ic_struct_spawn
    }


    /**
     * 长按结构 chip → 操作菜单。
     *
     * 用户原话：「可以允许开关，以及支持进行按大范围寻找这个范围没有，
     * 那就接着找，这个范围有你不满意也可以接着找」。
     *
     * 所以长按有两个用处：
     *   · 筛选显示哪些结构
     *   · 找「最近的结构」，不满意再点一次继续找
     */
        /**
     * 打开结构筛选（长按结构 chip）。
     *
     * 和实体筛选同一套交互：勾选 = 实时预览，确定 = 保留。
     * 区别是结构种类是**固定全集**（不会因为「当前视野没有」就少一项），
     * 所以这里不读 structureCounts，直接用当前维度的 Kind 列表。
     */
    private fun openStructurePicker() {
        val mv = mapView ?: return
        val kinds = StructureFinder.Kind.ofDim(currentDim)
        if (kinds.isEmpty()) {
            setStatus(activity.getString(R.string.structure_filter_empty))
            return
        }

        val all = LinkedHashMap<String, Int>()
        kinds.forEach { all[it.id] = 0 }

        val zh = activity.resources.configuration.locales[0].language == "zh"
        val labels = HashMap<String, String>()
        kinds.forEach { labels[it.id] = if (zh) it.zhName else it.enName }

        EntityPickerDialog.show(
            activity,
            all = all,
            selected = effectiveStructureFilter(),
            exclude = structureFilterExclude,
            labels = labels,
            /*
             * 结构图标（2026-12-23 补）。
             *
             * 用户截图：筛选对话框里每个条目左边是个灰方块。
             * 因为 EntityPickerDialog 默认走 MinecraftIcons.entity(id)，
             * 而结构 id（"village" 等）在实体表里查不到 → 兜底灰块。
             *
             * 这里把结构图标表传进去。
             */
            iconOf = { id -> StructureFinder.Kind.byId(id)?.let { structureIconRes(it) } },
            titleRes = R.string.structure_filter_title,
            emptyRes = R.string.structure_filter_empty,
            searchHint = activity.getString(R.string.structure_filter_search),
            showManual = false,
            /* 版本选择（2026-12-25）：原来在「结构」菜单里，现在挪进来 */
            extraLabel = {
                activity.getString(R.string.structure_menu_version, effectiveStructureVer().label)
            },
            onExtra = { openStructureVersionMenu() },
            onExtraView = { tv -> structureVerLabelView = tv },
            onPreview = { ids, ex -> mv.setStructureFilter(ids, ex) },
            onDone = { ids, ex ->
                structureFilter = ids
                structureFilterExclude = ex
                structureFilterTouched = true
                mv.setStructureFilter(ids, ex)
                // 筛了东西却把结构层关着 = 什么都没发生，顺手打开
                if (ids.isNotEmpty() && !structuresOn) {
                    structuresOn = true
                    mv.showStructures = true
                }
                applyChips()
            },
        )
    }

    // ── 浮动按钮（2026-12-09）──

    /**
     * 跟着存档状态显隐「撤销 / 重做」（2026-12-21）。
     *
     * 用户原话：「在没选择存档之前，撤销跟回滚，不应该展示出来」。
     * 地图页顶栏那两个按钮在「未选择世界」的空状态下同样没有意义。
     */
    private fun bindUndoVisibility() {
        activity.lifecycleScope.launch {
            vm.currentWorldFolder.collect { folder ->
                val vis = if (folder.isNullOrBlank()) {
                    android.view.View.GONE
                } else {
                    android.view.View.VISIBLE
                }
                btnMapUndo?.visibility = vis
                btnMapRedo?.visibility = vis
            }
        }
    }

    private fun setupFabs() {
        /*
         * 定位按钮（2026-12-19 按用户要求改）。
         *
         * 用户原话：「当点击 location_searching，那么就会变成 my_location」。
         *
         * 语义是：还没找到玩家时显示「正在搜寻」的准星（location_searching），
         * 已经定位到玩家后变成实心圆点的「已跟随」（my_location）。
         * 切世界 / 切维度 / 玩家数据失效时回到搜寻态 —— 那时又不知道他在哪了。
         */
        btnLocate?.setOnClickListener {
            // 用 playerBase()：有未保存改动时要跳到改动后的位置，
            // 而不是存档里的旧位置
            val pos = playerBase()
            if (pos != null && pos.dimension == currentDim) {
                mapView?.centerOn(pos.x.toInt(), pos.z.toInt())
                setLocateFound(true)
            } else {
                setLocateFound(false)
                setStatus(activity.getString(R.string.map_locate_unavailable))
            }
        }
        btnFit?.setOnClickListener { fitToData() }
        btnJump?.setOnClickListener { showJumpDialog() }
        /*
         * 保存前问一次（2026-12-20）。
         * 用户原话：「在编辑实体上的保存和地图上的保存，
         * 多一个双重确认是否要保存」。
         */
        btnSave?.setOnClickListener {
            if (pendingPos == null && pendingSpawn == null) return@setOnClickListener
            FontAlertDialog.DlgBuilder(activity)
                .setTitle(activity.getString(R.string.title_confirm_save))
                .setMessage(activity.getString(R.string.msg_confirm_save_map))
                .setPositiveButton(activity.getString(R.string.btn_save_now)) { _, _ ->
                    savePending()
                }
                .setNegativeButton(activity.getString(R.string.btn_cancel), null)
                .show()
        }
        btnMapUndo?.setOnClickListener { undoLast() }
        btnMapRedo?.setOnClickListener { redoLast() }
    }

    /** 定位按钮是否已指向玩家（决定显示 location_searching 还是 my_location）。 */
    private var locateFound = false

    /**
     * 切换定位按钮的图形。
     *
     * @param found true = 已定位到玩家（my_location），false = 未定位（location_searching）
     */
    private fun setLocateFound(found: Boolean) {
        if (locateFound == found) return
        locateFound = found
        btnLocate?.setImageResource(
            if (found) R.drawable.ic_my_location else R.drawable.ic_location_searching
        )
    }

    /**
     * 适配已探索范围。
     *
     * 包围盒要全库扫一遍（几十万键），**必须在 IO 上跑** ——
     * 主线程做这个会直接把页面卡住，比「点了没反应」还糟。
     */
    /**
     * 适配视口（2026-12-17 改）。
     *
     * ## 有选区时 → 适配选区
     * 用户框了一片区域，按 ⛶ 显然是想「看看这片」。
     * 之前只会适配整张已加载范围，选区再小也白选。
     *
     * ## 没有选区时 → 适配**已加载区域**
     *
     * 用户原话：「关于这个四个角的逻辑，我的建议是按照玩家加载过的
     * 区域，而不是一个全局那么一点点的区域，就像第三张图片的
     * BedrockMap，按照当前已加载过的地图去展示」。
     *
     * 原来这里也是 `boundsOf()`（数据库里全部区块），但那是**整个存档
     * 可能覆盖几十万格的包围盒** —— 存档里随便一个远离主区域的
     * 孤岛区块就能把视野拉得极远，中间一大片全是黑的。
     *
     * 现在改成用**已加载且有地形的区块**（tiles.isChunkPopulated）
     * 求包围盒 —— 就是描边里那条粉线围出来的范围，视觉上完全一致。
     * 这个判定天然是「玩家真正玩到过的地方」，不会被远处的孤立区块
     * 拉坏比例。
     */
    /**
     * 摄像机跳转（2026-12-31）。
     *
     * 用户原话：「摄像机跳转也就是可以支持 x 跟 z 轴以及按区块去跳转，
     * 按钮可以放在定位/适配那两个的下方……按方块坐标只输一个也可以，
     * 另一个不输的话沿用玩家原来的 Z/X；按区块坐标自动换算成方块并
     * 居中；传送玩家的时候传送到这个区块的中心；确认后只移动地图视野
     * 中心不改玩家位置；也可以加一个同时设为传送目标的开关」。
     *
     * 面板：
     *   · 两行输入：方块 X / Z，或切到「按区块坐标」输入区块 X / Z
     *   · 留空的轴用玩家当前位置的对应轴
     *   · 区块坐标 → 方块坐标 = cx*16+8（区块中心）
     *   · 复选「同时设为传送目标」= 同时调用 setPendingTarget（需要
     *     有存档；只跳视野不需要存档，但没有 session 也不该乱设目标）
     */
    private fun showJumpDialog() {
        val act = activity
        val zh = act.resources.configuration.locales[0].language == "zh"
        val density = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val prefs = act.getSharedPreferences("nibnya_map", android.content.Context.MODE_PRIVATE)
        // 上次用的模式："block" / "chunk"
        var chunkMode = prefs.getBoolean("jump_chunk_mode", false)

        val root = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }

        // 模式切换：竖着放两个 RadioButton（2026-12-31）。
        /*
         * 之前是横向 RadioGroup，英文 "By chunk coordinates" 在窄宽度里
         * 换行后第二行被裁掉（用户截图：「剩下的另一半文本看不见」）。
         * 改成纵向、每个占满宽度、支持多行 —— 长文案不会再被截。
         */
        val rbBlock = android.widget.RadioButton(act).apply {
            text = act.getString(R.string.map_jump_block_mode)
            id = android.view.View.generateViewId()
            textSize = 14f
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val rbChunk = android.widget.RadioButton(act).apply {
            text = act.getString(R.string.map_jump_chunk_mode)
            id = android.view.View.generateViewId()
            textSize = 14f
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val rgMode = android.widget.RadioGroup(act).apply {
            orientation = android.widget.RadioGroup.VERTICAL
            addView(rbBlock)
            addView(rbChunk)
        }
        rgMode.check(if (chunkMode) rbChunk.id else rbBlock.id)
        root.addView(rgMode)

        val inputLabel = android.widget.TextView(act).apply {
            textSize = 12f
            alpha = 0.75f
            setPadding(0, dp(6), 0, dp(4))
        }
        root.addView(inputLabel)

        // X/Z 两个输入框
        val rowInputs = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val et1 = android.widget.EditText(act).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            textSize = 14f
            setSingleLine(true)
        }
        val et2 = android.widget.EditText(act).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            textSize = 14f
            setSingleLine(true)
        }
        val lp = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        rowInputs.addView(et1, lp)
        rowInputs.addView(et2, lp)
        root.addView(rowInputs)

        fun applyModeLabels() {
            if (chunkMode) {
                inputLabel.text = act.getString(R.string.map_jump_hint)
                et1.hint = act.getString(R.string.map_jump_chunk_x)
                et2.hint = act.getString(R.string.map_jump_chunk_z)
            } else {
                inputLabel.text = act.getString(R.string.map_jump_hint)
                et1.hint = act.getString(R.string.map_jump_block_x)
                et2.hint = act.getString(R.string.map_jump_block_z)
            }
        }
        applyModeLabels()

        // 同时设为传送目标
        val cbTarget = android.widget.CheckBox(act).apply {
            text = act.getString(R.string.map_jump_also_target)
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(cbTarget)

        rgMode.setOnCheckedChangeListener { _, id ->
            chunkMode = id == rbChunk.id
            applyModeLabels()
        }

        yhjmew.nibnya.util.FontAlertDialog.DlgBuilder(act)
            .setTitle(R.string.map_jump_title)
            .setView(root)
            .setPositiveButton(R.string.btn_confirm) { _, _ ->
                prefs.edit().putBoolean("jump_chunk_mode", chunkMode).apply()
                val s1 = et1.text.toString().trim()
                val s2 = et2.text.toString().trim()
                val v1 = if (s1.isEmpty()) null else s1.toIntOrNull()
                val v2 = if (s2.isEmpty()) null else s2.toIntOrNull()
                if ((s1.isNotEmpty() && v1 == null) || (s2.isNotEmpty() && v2 == null)) {
                    android.widget.Toast.makeText(
                        act, R.string.map_jump_invalid, android.widget.Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                // 留空的轴沿用玩家当前位置（没有玩家数据用 0）
                val p = playerBase()
                val px = p?.x?.toInt() ?: 0
                val pz = p?.z?.toInt() ?: 0
                val x: Int
                val z: Int
                if (chunkMode) {
                    val cx = v1 ?: (px shr 4)
                    val cz = v2 ?: (pz shr 4)
                    x = cx * 16 + 8
                    z = cz * 16 + 8
                } else {
                    x = v1 ?: px
                    z = v2 ?: pz
                }
                mapView?.centerOn(x, z)
                refreshAxisLabels()
                if (cbTarget.isChecked) {
                    setPendingTarget(x, z)
                }
                setStatus(
                    act.getString(
                        if (cbTarget.isChecked) R.string.map_jump_tp_ok else R.string.map_jump_done,
                        x, z,
                    )
                )
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun fitToData() {
        val s = session ?: return

        activity.lifecycleScope.launch {
            val b = withContext(Dispatchers.IO) {
                try {
                    s.loadedBounds(currentDim)
                } catch (_: Throwable) {
                    null
                }
            }
            if (b == null) {
                setStatus(activity.getString(R.string.map_fit_no_data))
                return@launch
            }
            mapView?.fitBlockRange(
                b[0] * 16, b[2] * 16 + 15,
                b[1] * 16, b[3] * 16 + 15,
            )
            refreshAxisLabels()
        }
    }

    /**
     * 长按地图 → 设为传送目标。
     *
     * **不写盘**：只是记下目标，用户按保存才真正落盘。
     * 这样连点几个地方试位置也不会产生一堆备份。
     */
    private fun setPendingTarget(blockX: Int, blockZ: Int) {
        val guessY = baseY()
        applyPending(
            MapPlayerPos.Pos(
                blockX.toDouble(), blockZ.toDouble(),
                guessY.toDouble(), currentDim,
            )
        )
        setStatus(
            activity.getString(R.string.map_tp_target_set, blockX, guessY, blockZ)
        )

        /*
         * 再用地形修正 Y（2026-12-09）。
         *
         * 先按旧 Y 立刻落一个目标（界面不卡），后台算完再覆盖：
         * 目标若是山坡，Y 会降到地表；若是悬崖下方，会升到能站的那一层。
         *
         * 用户手动改过 Y 就不动它 —— 那是明确意图，不该被地形覆盖。
         */
        val s = session ?: return
        activity.lifecycleScope.launch {
            val fixedY = withContext(Dispatchers.IO) {
                try {
                    s.safeY(blockX, blockZ, currentDim, guessY)
                } catch (_: Throwable) {
                    null
                }
            } ?: return@launch

            // 期间用户可能又点了别处，或者手动改了 Y
            val cur = pendingPos ?: return@launch
            if (cur.x.toInt() != blockX || cur.z.toInt() != blockZ) return@launch
            if (cur.y.toInt() != guessY) return@launch

            applyPending(cur.copy(y = fixedY.toDouble()))
            setStatus(
                activity.getString(R.string.map_tp_target_set, blockX, fixedY, blockZ)
            )
        }
    }

    /** 长按地图 → 设为重生点。同样只记录，不写盘。 */
    private fun setPendingSpawn(blockX: Int, blockZ: Int) {
        /*
         * 重生点也要按地形修正 Y（2026-12-13）。
         *
         * 传送那边早就有这一步，重生点没有 —— 结果是「玩家站在
         * 山脚下，长按山顶设重生点，Y 还是山脚的 64」，重进世界后
         * 人卡在石头里或者悬空。
         *
         * 先落一个即时值让界面不卡，后台算完再覆盖。
         */
        val y = baseY()
        if (pendingSpawn == null) markPendingFirst("spawn")
        pendingSpawn = Triple(blockX, y, blockZ)
        updateDirtyUi()
        setStatus(
            activity.getString(R.string.map_spawn_set, blockX, y, blockZ)
        )

        val s = session ?: return
        activity.lifecycleScope.launch {
            val fixedY = withContext(Dispatchers.IO) {
                try {
                    s.safeY(blockX, blockZ, currentDim, y)
                } catch (_: Throwable) {
                    null
                }
            } ?: return@launch

            // 期间用户可能又点了别处
            val cur = pendingSpawn ?: return@launch
            if (cur.first != blockX || cur.third != blockZ) return@launch
            if (cur.second != y) return@launch

            pendingSpawn = Triple(blockX, fixedY, blockZ)
            updateDirtyUi()
            setStatus(
                activity.getString(R.string.map_spawn_set, blockX, fixedY, blockZ)
            )
        }
    }

    /**
     * 把攒下的改动写成一次写盘。
     *
     * 走 [WorldViewModel.teleportPlayer]：复制副本 → 改 Pos → 强制备份 →
     * 三条写回路径。备份没成功就中止，存档不会被改。
     */
    private fun savePending() {
        val s = session ?: return
        val spawn = pendingSpawn
        val pos = pendingPos
        if (spawn == null && pos == null) return

        /*
         * 先记下「改动前」的状态，保存成功后压入撤销栈（2026-12-20）。
         * 记录必须用**会话里已保存的旧位置**，不能用 playerBase()：
         * playerBase() 会优先返回 pendingPos（这次要保存的新位置），
         * 之前就是这么写的 → 撤销栈记成了新坐标，点撤销等于原地不动。
         * 用户原话：「当点击传送，玩家也记入在撤销当中，随时可以撤回
         * 上次的传送点以及再次撤回上次的传送点」。
         */
        val beforePos = s.playerPos?.let {
            Triple(it.x.toInt(), it.y.toInt(), it.z.toInt())
        }
        val beforeSpawn = try {
            s.spawnPoint()
        } catch (_: Throwable) {
            null
        }

        btnSave?.isEnabled = false
        setStatus(activity.getString(R.string.map_save_running))

        fun done(ok: Boolean) {
            btnSave?.isEnabled = true
            if (ok) {
                /*
                 * 压入撤销栈（2026-12-20）。
                 * 撤销/重做是互斥历史：有新操作就清空 redo。
                 */
                if (pos != null && beforePos != null) {
                    undoStack.addLast(
                        UndoStep(UNDO_PLAYER, beforePos.first, beforePos.second, beforePos.third, currentDim)
                    )
                    redoStack.clear()
                }
                if (spawn != null && beforeSpawn != null) {
                    undoStack.addLast(
                        UndoStep(UNDO_SPAWN, beforeSpawn.first, beforeSpawn.second, beforeSpawn.third, 0)
                    )
                    redoStack.clear()
                }
                if (spawn != null) {
                    pendingSpawn = null
                    pendingOrder.remove("spawn")
                }
                if (pos != null) {
                    pendingPos = null
                    pendingOrder.remove("pos")
                    s.setPlayerPos(pos.x, pos.z, pos.y, currentDim)
                }
                refreshAxisLabels()
                syncPlayerMarker()
                updateDirtyUi()
                setStatus(activity.getString(R.string.map_save_done))
            } else {
                setStatus(activity.getString(R.string.map_save_failed))
            }
        }

        // 先把玩家位置写了，再写重生点 —— 两件事各自带备份，
        // 任何一步失败都停在原地，已成功的部分保留
        fun saveSpawnThenFinish() {
            val sp = spawn ?: run { done(true); return }
            /*
             * 用 levelDatPath()：复用了编辑器 Works/level.dat 时
             * currentLevelDatPath() 是 null（那不是我们复制的），
             * 用它会让「保存重生点」无声失败（2026-12-18）。
             */
            val datPath = s.levelDatPath()
            vm.writeSpawnPoint(
                activity, s.worldFolder, java.io.File(datPath),
                sp.first, sp.second, sp.third,
            ) { done(it) }
        }

        val p = pos
        if (p == null) {
            saveSpawnThenFinish()
        } else {
            vm.teleportPlayer(
                activity, s.worldFolder, p.x.toInt(), p.y.toInt(), p.z.toInt(),
                sourceDbPath = s.workDir.absolutePath,
            ) { ok ->
                if (ok) saveSpawnThenFinish() else done(false)
            }
        }
    }

    // ── 撤销 / 重做（2026-12-20）──

    /** 撤销最近一次地图写操作。 */
    private fun undoLast() {
        val step = undoStack.removeLastOrNull() ?: run {
            setStatus(activity.getString(R.string.map_undo_empty))
            return
        }
        applyUndoStep(step) { ok ->
            if (ok) {
                redoStack.addLast(step)
                setStatus(activity.getString(R.string.map_undo_done))
            } else {
                // 写失败要放回去，否则这一步就永久丢了
                undoStack.addLast(step)
                setStatus(activity.getString(R.string.map_undo_failed))
            }
        }
    }

    /** 重做上一次被撤销的操作。 */
    private fun redoLast() {
        val step = redoStack.removeLastOrNull() ?: run {
            setStatus(activity.getString(R.string.map_redo_empty))
            return
        }
        applyUndoStep(step) { ok ->
            if (ok) {
                undoStack.addLast(step)
                setStatus(activity.getString(R.string.map_redo_done))
            } else {
                redoStack.addLast(step)
                setStatus(activity.getString(R.string.map_undo_failed))
            }
        }
    }

    /**
     * 把一步操作写回去。
     *
     * ⚠️ 撤销的是**已落盘**的操作，所以这里直接写，不再进 pending ——
     * 让用户再点一次保存才能撤销，等于撤销了还要二次确认，很别扭。
     */
    private fun applyUndoStep(step: UndoStep, onDone: (Boolean) -> Unit) {
        val s = session ?: run { onDone(false); return }
        when (step.kind) {
            UNDO_PLAYER -> {
                // 撤销传送 = 把玩家传回原位
                vm.teleportPlayer(
                    activity, s.worldFolder, step.x, step.y, step.z,
                    sourceDbPath = s.workDir.absolutePath,
                ) { ok ->
                    if (ok) {
                        s.setPlayerPos(step.x.toDouble(), step.z.toDouble(), step.y.toDouble(), currentDim)
                        refreshAxisLabels()
                        syncPlayerMarker()
                        updateDirtyUi()
                    }
                    onDone(ok)
                }
            }
            UNDO_SPAWN -> {
                val datPath = s.levelDatPath()
                vm.writeSpawnPoint(
                    activity, s.worldFolder, java.io.File(datPath),
                    step.x, step.y, step.z,
                ) { ok ->
                    if (ok) {
                        updateDirtyUi()
                    }
                    onDone(ok)
                }
            }
            UNDO_CHUNK_DELETE -> {
                /*
                 * 恢复被删掉的区块键（2026-12-31）。写回真存档后重载
                 * 地图会话，让画面重新出现这些区块。
                 */
                vm.restoreChunkSnapshots(
                    activity, s.worldFolder, step.chunkSnapshots,
                    step.dim, s.workDir.absolutePath,
                ) { ok, _ ->
                    if (ok) reloadMap()
                    onDone(ok)
                }
            }
            else -> onDone(false)
        }
    }

    // ── 维度菜单 ──

    private fun updateDimLabel() {
        val name = dimName(currentDim)
        /*
         * 带箭头表示「可以点开换一个」，不然它看起来只是一行文字。
         *
         * 原来拼一个 ▾ 字符进文本。中文字体里它偏大、还会把行高顶起来，
         * 胶囊的垂直居中因此偏移；换成 drawableEnd 图标后，宽高由
         * ImageView 控制，文字基线不再受影响（2026-12-19）。
         */
        tvDim?.text = name
        /*
         * 箭头 drawable 必须显式给 bounds（2026-12-20）。
         *
         * 用 setCompoundDrawablesRelativeWithIntrinsicBounds 时，图标按
         * **intrinsic 尺寸**（24dp 源图）排进去，而胶囊里的文字只有
         * 12.5sp。24dp 的图标把这一行撑高了，文字就贴在上沿 ——
         * 用户看到的「主世界那个文字有点偏上」正是这个。
         *
         * 改成固定 14dp 并显式 setBounds，行高不再被图标影响；
         * 配合布局里的 gravity="center_vertical"，文字就居中了。
         */
        val dArrow = (4 * activity.resources.displayMetrics.density)
        val arrowPx = (14 * activity.resources.displayMetrics.density).toInt()
        val arrow = androidx.core.content.ContextCompat
            .getDrawable(activity, R.drawable.ic_arrow_drop_down)?.mutate()?.apply {
                setBounds(0, 0, arrowPx, arrowPx)
                setTint(activity.getColor(R.color.c_link_lang))
            }
        tvDim?.setCompoundDrawablesRelative(null, null, arrow, null)
        tvDim?.compoundDrawablePadding = dArrow.toInt()
        tvDrawerDim?.text = name
    }

    /**
     * 维度菜单（2026-12-18 改成读存档里**实际存在**的维度）。
     *
     * 用户原话：「自定义维度：现在写死主世界 / 下界 / 末地，需读存档里
     * 实际存在的维度」。
     *
     * 以前永远是那三项。但存档可能只玩过主世界，或者装了模组 / 插件
     * 有 dim 3、4…… 菜单应该列出「真有的」，而不是摆着三个点进去
     * 全是空的。
     */
    /**
     * 维度菜单（2026-12-18 第三版，参考 NaroX）。
     *
     * ## 从「扫存档」改成「读配置表」
     * 上一版是全库扫一遍 db，看有哪些维度号 —— 那样**不能凭空创建**
     * 维度：游戏还没生成过区块的维度永远不出现。
     *
     * 用户原话：「自定义维度你可以看看 narox……实际上是能让编辑器
     * 创建出来的」。NaroX 的做法是一张可编辑的维度配置表
     * （[DimensionConfig]）：
     *
     * ```
     * 0 主世界    -64..320
     * 1 下界       0..128
     * 2 末地       0..256
     * 3 暮色森林   0..256   ← 用户可以自己加
     * ```
     *
     * 菜单里再加一项「维度配置」，进去可以增删改、上下移。
     *
     * 另外仍保留一次「扫存档」：配置表里没有、但 db 里真有的维度号
     * 也列出来（标成「维度 N」），免得模组维度完全看不见。
     */
    private fun showDimMenu() {
        val cfg = yhjmew.nibnya.map.DimensionConfig.list(activity)
        val s = session
        if (s == null) {
            showDimMenuWith(cfg.map { it.id }.toIntArray())
            return
        }
        activity.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    yhjmew.nibnya.map.ChunkIndex(s.database().rawDb()).dimensions()
                } catch (_: Throwable) {
                    IntArray(0)
                }
            }
            /*
             * 配置表的顺序 = 菜单顺序；去重后把存档里多出来的追加到末尾。
             */
            val ordered = cfg.map { it.id }.toMutableList()
            found.forEach { d -> if (d !in ordered) ordered.add(d) }
            if (ordered.isNotEmpty()) showDimMenuWith(ordered.toIntArray(), allowConfig = true)
        }
    }

    /**
     * 维度名：0/1/2 用内置名，其余显示「维度 N」。
     *
     * 自定义维度没有名字可读（Bedrock 的维度定义不在 db 里，在行为包中），
     * 所以直接报维度号 —— 比编一个名字诚实。
     */
    private fun dimName(dim: Int): String {
        /*
         * 配置表里如果用户起了名字，就用它（NaroX 也允许改维度名）。
         */
        val custom = yhjmew.nibnya.map.DimensionConfig.find(activity, dim)
            ?.name?.takeIf { it.isNotBlank() }
        if (custom != null) return custom
        return activity.getString(
            when (dim) {
                MapSettings.DIM_OVERWORLD -> R.string.map_dim_overworld
                MapSettings.DIM_NETHER -> R.string.map_dim_nether
                MapSettings.DIM_END -> R.string.map_dim_end
                else -> R.string.map_dim_custom
            },
            dim,
        )
    }

    private fun showDimMenuWith(dims: IntArray, allowConfig: Boolean = false) {
        val labels = dims.map { dimName(it) }.toMutableList()
        if (allowConfig) {
            labels.add(activity.getString(R.string.map_dim_config_menu))
        }
        val sel = dims.indexOf(currentDim).coerceAtLeast(0)
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.map_dim_title))
            .setSingleChoiceItems(labels.toTypedArray(), sel) { dialog, which ->
                dialog.dismiss()
                if (which >= dims.size) {
                    /* 「维度配置…」那一项 */
                    showDimensionConfig()
                    return@setSingleChoiceItems
                }
                val target = dims[which]
                if (target == currentDim) return@setSingleChoiceItems
                currentDim = target
                /*
                 * 改动是针对某个维度的位置。切维度后还留着它，
                 * 保存时会把玩家传到另一个维度 —— 直接丢掉更安全。
                 */
                clearPending()
                MapSettings.setDimension(activity, target)
                updateDimLabel()
                switchDimension(target)
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 「维度配置」界面（2026-12-18，参考 NaroX）。
     *
     * 一行一条维度，显示：
     * ```
     * 名称 / 类型 id / 默认高度 / 最大高度 / 最低高度
     * ```
     * 点一条进入编辑；长按给 上移 / 下移 / 删除。
     * 右上（标题栏下的「添加」）可以加一条。
     *
     * 约束（同 NaroX）：
     *   · 至少保留一条
     *   · 必须保留类型 0（主世界）
     *   · 类型 id 不能重复
     */
    private fun showDimensionConfig() {
        val act = activity
        fun rebuild() {
            val cfg = yhjmew.nibnya.map.DimensionConfig.list(act)
            val labels = cfg.map { e ->
                val nm = if (e.name.isNotBlank()) e.name else dimName(e.id)
                "$nm  (id=${e.id})  [${e.minHeight}..${e.maxHeight}]"
            }.toMutableList()
            labels.add(act.getString(R.string.map_dim_config_add))

            FontAlertDialog.DlgBuilder(act)
                .setTitle(act.getString(R.string.map_dim_config_title))
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which >= cfg.size) {
                        showDimensionEdit(null) { rebuild() }
                    } else {
                        val e = cfg[which]
                        showDimensionEntryActions(e) { rebuild() }
                    }
                }
                .setNeutralButton(act.getString(R.string.map_dim_config_reset)) { _, _ ->
                    yhjmew.nibnya.map.DimensionConfig.reset(act)
                    yhjmew.nibnya.map.DimensionConfig.install(act)
                    updateDimLabel()
                    rebuild()
                }
                .setNegativeButton(act.getString(R.string.btn_cancel), null)
                .show()
        }
        rebuild()
    }

    /** 点某一条维度：编辑 / 删除 / 上移 / 下移。 */
    private fun showDimensionEntryActions(
        e: yhjmew.nibnya.map.DimensionConfig.Entry,
        onChanged: () -> Unit,
    ) {
        val act = activity
        val actions = ArrayList<Pair<String, () -> Unit>>(8)
        actions += act.getString(R.string.map_dim_config_edit) to {
            showDimensionEdit(e) { onChanged() }
        }
        actions += act.getString(R.string.map_dim_config_move_up) to {
            if (yhjmew.nibnya.map.DimensionConfig.move(act, e.id, -1)) {
                yhjmew.nibnya.map.DimensionConfig.install(act)
                onChanged()
            }
        }
        actions += act.getString(R.string.map_dim_config_move_down) to {
            if (yhjmew.nibnya.map.DimensionConfig.move(act, e.id, +1)) {
                yhjmew.nibnya.map.DimensionConfig.install(act)
                onChanged()
            }
        }
        if (e.id != 0) {
            actions += act.getString(R.string.btn_delete) to {
                if (yhjmew.nibnya.map.DimensionConfig.remove(act, e.id)) {
                    yhjmew.nibnya.map.DimensionConfig.install(act)
                    onChanged()
                } else {
                    setStatus(act.getString(R.string.map_dim_config_cannot_delete))
                }
            }
        }
        /*
         * 下拉气泡而不是居中弹窗（2026-12-20）。
         *
         * 用户原话：「关于在维度编辑也就是配置的时候，我认为这个菜单
         * 应该是下拉式那种菜单，而不是作为弹窗展示」。
         *
         * 和 ⋮ 菜单同一种形态：贴着触发按钮弹出，没有标题、没有取消按钮，
         * 点外面就关。
         */
        showDropdownMenu(tvDim, actions.map { it.first }) { which ->
            actions.getOrNull(which)?.second?.invoke()
        }
    }

    /**
     * 新增 / 编辑一条维度配置。
     *
     * 用一列输入框而不是复杂表单：字段只有 5 个，做成一个纵向
     * LinearLayout + 5 个 EditText 最省事也最容易看清。
     */
    private fun showDimensionEdit(
        existing: yhjmew.nibnya.map.DimensionConfig.Entry?,
        onChanged: () -> Unit,
    ) {
        val act = activity
        val density = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val prefs = act.prefs
        val night = yhjmew.nibnya.util.ColorScheme.isNight(act)
        fun slotColor(key: String, fallback: Int): Int {
            val slot = yhjmew.nibnya.util.ColorSlots.build(act).firstOrNull { it.key == key }
                ?: return fallback
            return yhjmew.nibnya.util.ColorScheme.value(prefs!!, slot, night)
        }
        val textColor = slotColor("c_map_text", 0xFF222222.toInt())
        val dimColor = slotColor("c_map_text_dim", 0xFF666666.toInt())

        val holder = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = dp(18)
            setPadding(pad, dp(8), pad, dp(4))
        }

        /**
         * 一个有标签 + 说明 + 输入框的字段（2026-12-19）。
         *
         * 用户原话：「关于添加维度，这个没有任何说明，只有数字在修改的时候
         * 什么都不清楚 可以看看 naro」。
         *
         * 之前是五个裸 EditText，只有 hint —— 一旦输入了内容，提示就消失，
         * 用户看着「3 / 64 / 256 / 0」完全不知道哪个是什么。
         * 现在每个字段上面是标签（常驻）、下面是说明（常驻）、中间是输入框。
         */
        fun field(
            label: String,
            desc: String,
            value: String,
            inputType: Int = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED,
        ): android.widget.EditText {
            val box = android.widget.LinearLayout(act).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            box.addView(android.widget.TextView(act).apply {
                text = label
                textSize = 14f
                setTextColor(textColor)
                AppFont.apply(this)
            })
            box.addView(android.widget.TextView(act).apply {
                text = desc
                textSize = 11f
                setTextColor(dimColor)
                setPadding(0, dp(2), 0, dp(4))
                AppFont.apply(this)
            })
            val et = android.widget.EditText(act).apply {
                setText(value)
                setSingleLine()
                this.inputType = inputType
                textSize = 14f
                setPadding(dp(8), dp(6), dp(8), dp(6))
                AppFont.apply(this)
            }
            box.addView(et)
            holder.addView(box)
            return et
        }

        /*
         * 顶部一句总说明：告诉用户这张表是干什么的、改完会怎样。
         * NaroX 的维度编辑页也有类似导语 —— 没有它，用户不知道
         * 「默认高度」和「最大高度」为什么要分开填。
         */
        val intro = android.widget.TextView(act).apply {
            text = act.getString(R.string.map_dim_config_intro)
            textSize = 12f
            setTextColor(dimColor)
            setPadding(0, 0, 0, dp(6))
            AppFont.apply(this)
        }
        holder.addView(intro)

        val nameBox = field(
            act.getString(R.string.map_dim_config_field_name),
            act.getString(R.string.map_dim_config_field_name_desc),
            existing?.name ?: "",
            android.text.InputType.TYPE_CLASS_TEXT,
        )
        val idBox = field(
            act.getString(R.string.map_dim_config_field_id),
            act.getString(R.string.map_dim_config_field_id_desc),
            (existing?.id ?: 3).toString(),
        )
        val defBox = field(
            act.getString(R.string.map_dim_config_field_default),
            act.getString(R.string.map_dim_config_field_default_desc),
            (existing?.defaultHeight ?: 64).toString(),
        )
        val maxBox = field(
            act.getString(R.string.map_dim_config_field_max),
            act.getString(R.string.map_dim_config_field_max_desc),
            (existing?.maxHeight ?: 320).toString(),
        )
        val minBox = field(
            act.getString(R.string.map_dim_config_field_min),
            act.getString(R.string.map_dim_config_field_min_desc),
            (existing?.minHeight ?: -64).toString(),
        )

        val scroll = android.widget.ScrollView(act).apply {
            addView(holder)
        }

        FontAlertDialog.DlgBuilder(act)
            .setTitle(
                act.getString(
                    if (existing == null) R.string.map_dim_config_add
                    else R.string.map_dim_config_edit
                )
            )
            .setView(scroll)
            .setPositiveButton(act.getString(R.string.btn_confirm)) { _, _ ->
                val id = idBox.text.toString().trim().toIntOrNull()
                if (id == null || id < 0) {
                    setStatus(act.getString(R.string.map_dim_config_bad_id))
                    return@setPositiveButton
                }
                val e = yhjmew.nibnya.map.DimensionConfig.Entry(
                    id = id,
                    name = nameBox.text.toString().trim(),
                    defaultHeight = defBox.text.toString().trim().toIntOrNull() ?: 64,
                    maxHeight = maxBox.text.toString().trim().toIntOrNull() ?: 320,
                    minHeight = minBox.text.toString().trim().toIntOrNull() ?: -64,
                )
                if (e.maxHeight <= e.minHeight) {
                    setStatus(act.getString(R.string.map_dim_config_bad_range))
                    return@setPositiveButton
                }
                if (existing == null) {
                    if (!yhjmew.nibnya.map.DimensionConfig.add(act, e)) {
                        setStatus(act.getString(R.string.map_dim_config_dup_id, id))
                        return@setPositiveButton
                    }
                } else {
                    yhjmew.nibnya.map.DimensionConfig.update(act, e.copy(id = existing.id))
                }
                yhjmew.nibnya.map.DimensionConfig.install(act)
                updateDimLabel()
                onChanged()
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 复制文本到剪贴板并给一次轻提示。 */
    private fun copyText(text: String) {
        try {
            val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("nibnya", text))
        } catch (_: Throwable) {
        }
    }

    /**
     * 生成 /tp 指令用的 Y 坐标。
     *
     * 地图是俯视图，没有高度信息。玩家当前位置的 Y 是最合理的猜测 ——
     * 站在地上传送过去，不会掉进虚空也不会卡在方块里。
     * 没有玩家数据时用 64（海平面附近）。
     */
    private fun playerYForCommand(): Int {
        // 有未保存改动时用改动后的高度：用户刚把 Y 改成 150，
        // 复制的指令却还是旧值，会让人以为改没生效
        val y = playerBase()?.y
        return if (y == null || y.isNaN()) 64 else y.toInt().coerceIn(-64, 320)
    }

    /**
     * 长按地图弹出的菜单（U5-1，2026-12-08）。
     *
     * ## 为什么标题先写「这里是什么」
     * 参照 btr：长按后第一眼看到的是坐标 + 区块 + 群系，
     * 而不是一串操作按钮。用户长按的动机通常是「这是哪儿」，
     * 先回答这个问题，再给动作。
     *
     * ## 为什么只有两项操作
     * 这一轮只做「传送」和「复制坐标」—— 两个都是单点写入或无写入，
     * 风险最低。选区、改方块、改群系那些需要批量写回能力，
     * 等 bb 写回链路验证过再加。
     */
    /**
     * 方块名去掉命名空间（2026-12-13）。
     *
     * `minecraft:grass_block` → `grass_block`。
     * 标题栏空间有限，命名空间对用户没有信息量。
     */
    private fun shortBlockName(full: String): String =
        full.substringAfterLast(':').ifEmpty { full }

    /**
     * 长按那一刻查到的点位信息（2026-12-17）。
     *
     * 菜单里的「复制方块 ID / 复制群系 ID」都用它，而不是自己再读一遍库 ——
     * 再读一次可能因为区块被改写而拿到不同的方块，用户复制到的
     * 和屏幕上看到的就对不上了。
     */
    @Volatile
    private var lastBlockInfo: MapSession.BlockInfo? = null

    /**
     * 单击结构图标弹出的菜单（2026-12-25）。
     *
     * 参照 Chunkbase 的 popup：标题 = 结构名 + 坐标；操作 = 复制坐标 /
     * 复制带 /tp 的传送指令（方便游戏里直接粘贴测试）。
     */
    /**
     * 点击结构（组）（2026-12-28）。
     *
     * 同一位置/同一抽稀格里有多个结构（例如普通化石 + 钻石化石）时，
     * 先弹一个列表让用户选（就像实体那样），只有一个时直接进详情。
     */
    private fun onStructureGroupTap(group: List<StructureFinder.Found>) {
        if (group.isEmpty()) return
        if (group.size == 1) {
            showStructureTapMenu(group[0])
            return
        }
        val act = activity
        val zh = act.resources.configuration.locales[0].language == "zh"
        val actions = ArrayList<GridMenuDialog.Item>(group.size)
        for (f in group) {
            val name = structureDisplayName(f, zh)
            val coords = if (f.y != null) "${f.x}, ${f.y}, ${f.z}" else "${f.x}, ${f.z}"
            actions += GridMenuDialog.Item("$name  ($coords)") { showStructureTapMenu(f) }
        }
        GridMenuDialog.show(act, if (zh) "选择结构" else "Choose structure", actions)
    }

    /** 弹窗/列表用的结构名字：优先用 MapView 按变体拼好的 label。 */
    private fun structureDisplayName(f: StructureFinder.Found, zh: Boolean): String {
        f.label?.let { return it }
        return if (zh) f.kind.zhName else f.kind.enName
    }

    private fun showStructureTapMenu(f: StructureFinder.Found) {
        val act = activity
        val zh = act.resources.configuration.locales[0].language == "zh"
        val name = structureDisplayName(f, zh)
        /*
         * 有 Y 就显示三个值（跟 Chunkbase 的弹窗一样：X / Y / Z），
         * 没有的只有 (x, z)。
         */
        val title = if (f.y != null) {
            "$name (${f.x}, ${f.y}, ${f.z})"
        } else {
            "$name (${f.x}, ${f.z})"
        }
        /*
         * 传送指令的 Y（2026-12-29）：
         *   · 结构自己有准确 Y（地牢/矿脉/洞穴…）→ 用它的 Y
         *   · 没有 Y → 设置里设了「默认传送 Y」就用那个值；
         *              没设就用 `~`（按玩家当前高度，如 /tp @s 2712 ~ 5432）
         *
         * 以前这里兜底用玩家当前 Y，结果弹出来的指令里 Y 永远是
         * 95/96（玩家站着的高度），看起来像「结构 Y 固定 95」的 bug。
         */
        val defaultY = MapSettings.tpDefaultY(act)
        val tpY: String = when {
            f.y != null -> f.y.toString()
            defaultY != MapSettings.NO_TP_Y -> defaultY.toString()
            else -> "~"
        }

        // ---- 可靠性提示（放在标题下方、按钮上方）----
        val hints = ArrayList<String>()
        hints += structureHints(f, zh)
        if (f.y == null && defaultY != MapSettings.NO_TP_Y) {
            hints += if (zh) "未显示 Y 的结构：传送指令使用默认 Y = $defaultY（可在设置里修改）"
                     else "No Y shown: teleport command uses default Y = $defaultY (change in settings)"
        }

        val actions = ArrayList<GridMenuDialog.Item>(3)
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_copy_coords)) {
            val text = if (f.y != null) "${f.x} ${f.y} ${f.z}" else "${f.x} ${f.z}"
            copyText(text)
            setStatus(act.getString(R.string.map_menu_coords_copied, text))
        }
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_tp_command)) {
            val cmd = "/tp @s ${f.x} $tpY ${f.z}"
            copyText(cmd)
            setStatus(act.getString(R.string.map_menu_cmd_copied, cmd))
        }
        GridMenuDialog.show(act, title, actions, hint = hints.joinToString("\n").ifBlank { null })
    }

    /**
     * 结构可靠性提示（2026-12-29，照 Chunkbase seedmap 的标签）。
     *
     * 一个结构可能有多条：比如化石既有「很可能（19/20）」又有
     * 「±8 方块」和「化石就在这块岩石的某个地方……」。返回空 = 不提示。
     */
    private fun structureHints(f: StructureFinder.Found, zh: Boolean): List<String> {
        fun l(zhS: String, enS: String) = if (zh) zhS else enS
        val k = f.kind
        val out = ArrayList<String>(3)
        when (k) {
            StructureFinder.Kind.AMETHYST_GEODE -> out += l(
                "很可能 · 大约九成存在于游戏中。",
                "Likely · About 9 in 10 of these exist in-game.",
            )
            StructureFinder.Kind.DESERT_WELL -> out += l(
                "很可能 · 有时在游戏内无法使用。",
                "Likely · Sometimes missing in-game.",
            )
            StructureFinder.Kind.DUNGEON -> out += l(
                "有可能 · 游戏中经常会出现缺失的情况，而且有些真正的地牢并没有显示出来。",
                "Possible · Often missing in-game, and some real dungeons are not shown.",
            )
            StructureFinder.Kind.FOSSIL -> {
                out += l(
                    "很可能 · 大约 19/20 存在于游戏中。",
                    "Likely · About 19 in 20 of these exist in-game.",
                )
                out += l("±8 方块", "±8 blocks")
                out += l(
                    "化石就在这块岩石的某个地方，具体位置尚不清楚。",
                    "The fossil is somewhere in this chunk. The exact position is not known.",
                )
            }
            StructureFinder.Kind.LAVA_POOL -> when (f.variant) {
                "surface" -> out += l(
                    "很可能 · 大约九成存在于游戏内，其余大多被附近的植物、积雪或沼泽水遮挡。",
                    "Likely · About 9 in 10 of these exist in-game, the rest mostly blocked by nearby plants, snow or swamp water.",
                )
                "underground" -> out += l(
                    "很可能 · 有时在游戏内无法使用。",
                    "Likely · Sometimes missing in-game.",
                )
            }
            StructureFinder.Kind.RUINED_PORTAL -> {
                if (f.variant == "giant") {
                    out += l(
                        "Y 不可靠 · X 和 Z 是精确的。高度通常准确，但有时也会相差很大。",
                        "Y unreliable · X and Z are exact. The height is usually right but sometimes far off.",
                    )
                }
                out += l(
                    "±24 方块 · 传送门位于该点每个方向 24 个方块范围内。",
                    "±24 blocks · The portal is within 24 blocks of this point in each direction.",
                )
                out += l(
                    "可能在地下 · 该入口可能完全位于地下。",
                    "May be underground · The portal may be fully underground.",
                )
            }
            StructureFinder.Kind.RUINED_PORTAL_NETHER -> out += l(
                "±24 方块 · 传送门位于该点每个方向 24 个方块范围内。",
                "±24 blocks · The portal is within 24 blocks of this point in each direction.",
            )
            StructureFinder.Kind.FOSSIL_NETHER -> {
                out += l(
                    "很可能 · 大约九成存在于游戏中，而一些真实的化石并未展示。",
                    "Likely · About 9 in 10 of these exist in-game, and some real fossils are not shown.",
                )
                out += l(
                    "高度通常准确无误或仅相差一格，但约有二十分之一的情况存在较大偏差。",
                    "The height is usually right or one block off, but far off for about 1 in 20.",
                )
            }
            else -> {}
        }
        return out
    }

    /**
     * 删除区块（2026-12-31）：长按单区块 / 多选选区共用。
     *
     * 用户要求：二次弹窗确认防误删，且删除操作可撤销。
     * 流程：
     *   1. 确认框（单块显示坐标；多块显示数量）
     *   2. 从会话工作库快照这些区块的所有键（撤销用）
     *   3. vm.deleteChunks 写回真存档（一次复制），成功后把快照压入撤销栈
     *   4. reloadMap() 让地图重读会话（游戏下次进入会重新生成）
     */
    private fun confirmDeleteChunks(chunks: List<Pair<Int, Int>>) {
        val act = activity
        val s = session ?: return
        val uniq = chunks.distinct()
        if (uniq.isEmpty()) return
        val isSingle = uniq.size == 1
        // 无论单块还是多块都明确说出要删几个（2026-12-31 用户反馈）
        val msg = if (isSingle) {
            act.getString(R.string.map_delete_chunk_confirm_msg, uniq[0].first, uniq[0].second) +
                "\n" + act.getString(R.string.map_delete_chunk_count_line, 1)
        } else {
            act.getString(R.string.map_delete_chunks_confirm_msg, uniq.size)
        }
        FontAlertDialog.DlgBuilder(act)
            .setTitle(act.getString(R.string.map_delete_chunk_confirm_title))
            .setMessage(msg)
            .setPositiveButton(act.getString(R.string.btn_delete)) { _, _ ->
                activity.lifecycleScope.launch {
                    setStatus(act.getString(R.string.map_tp_in_progress))
                    val snapshots = withContext(Dispatchers.IO) {
                        try {
                            uniq.map { (cx, cz) ->
                                Triple(cx, cz, s.snapshotChunkForDelete(cx, cz, currentDim))
                            }
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    }
                    if (snapshots.all { it.third.isEmpty() }) {
                        setStatus(act.getString(R.string.map_delete_chunk_nothing))
                        return@launch
                    }
                    vm.deleteChunks(
                        act, s.worldFolder, uniq, currentDim,
                        s.workDir.absolutePath,
                    ) { ok, _ ->
                        if (ok) {
                            undoStack.addLast(
                                UndoStep(
                                    UNDO_CHUNK_DELETE, 0, 0, 0, currentDim,
                                    chunkSnapshots = snapshots.filter { it.third.isNotEmpty() },
                                )
                            )
                            redoStack.clear()
                            setStatus(act.getString(R.string.map_delete_chunk_done))
                            reloadMap()
                        } else {
                            setStatus(act.getString(R.string.map_delete_chunk_failed))
                        }
                    }
                }
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    private fun showBlockMenu(blockX: Int, blockZ: Int) {
        lastBlockInfo = null
        val act = activity
        val cx = blockX shr 4
        val cz = blockZ shr 4

        // 标题（中英文按系统语言）
        val zhT = act.resources.configuration.locales[0].language == "zh"
        val title = buildString {
            append("($blockX, $blockZ)")
            if (zhT) append("  区块($cx, $cz)") else append("  Chunk($cx, $cz)")
        }

        /*
         * 菜单按上下文显隐（2026-12-17）。
         *
         * 「设为重生点」写的是**世界级**的 SpawnX/SpawnY/SpawnZ ——
         * Bedrock 的 level.dat 里没有「每个维度的重生点」。所以玩家在
         * 下界/末地长按选点时，写进去的坐标会被当成主世界坐标，
         * 重生后直接掉进主世界的某个地方。这是错的，不是「不太合适」。
         *
         * 与其让用户点完才发现，不如在下界/末地干脆不列这一项。
         */
        val actions = ArrayList<GridMenuDialog.Item>(8)
        val hasSession = session != null

        if (hasSession) {
            actions += GridMenuDialog.Item(act.getString(R.string.map_menu_teleport_here)) {
                setPendingTarget(blockX, blockZ)
            }
        }

        /*
         * 「设为重生点」只在主世界可用（2026-12-19 改）。
         *
         * 之前是**直接不列**这一项。用户反馈「关于设置重生点 这个得改一下」——
         * 不列会让他在下界找半天，以为功能没了。现在列出来但置灰，
         * 并在文字后面注明原因。
         *
         * 为什么不能在下界设：Bedrock 的 level.dat 只有一组世界级
         * SpawnX/Y/Z，没有「每个维度的重生点」。在下界点一下，写进去的
         * 坐标会被当成主世界坐标 —— 重生后直接掉进主世界的某个地方。
         * 这是错的，不是「不太合适」。
         */
        if (hasSession) {
            val overworldOnly = currentDim == MapSettings.DIM_OVERWORLD
            actions += GridMenuDialog.Item(
                label = if (overworldOnly) {
                    act.getString(R.string.map_menu_set_spawn)
                } else {
                    act.getString(R.string.map_menu_set_spawn_disabled)
                },
                enabled = overworldOnly,
            ) {
                setPendingSpawn(blockX, blockZ)
            }
        }

        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_copy_coords)) {
            val text = "$blockX $blockZ"
            copyText(text)
            setStatus(act.getString(R.string.map_menu_coords_copied, text))
        }

        if (hasSession) {
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_copy_block_id)) copyBlock@{
            /*
             * 复制方块 ID（2026-12-17）。
             *
             * 用长按那一刻查到的信息，不重新读库 —— 再读一次可能
             * 因为区块已被改写而拿到别的方块，用户复制到的和看到的
             * 就对不上了。查不到时明确告诉他，而不是复制一个空串。
             */
            val info = lastBlockInfo
            if (info == null || info.blockId.isBlank()) {
                setStatus(act.getString(R.string.map_copy_block_unavailable))
                return@copyBlock
            }
            /*
             * 有状态时给出完整形式：`minecraft:oak_log[axis=y]`。
             * 只给名字会丢掉「这是什么朝向的方块」这条信息，
             * 而用户复制它通常就是要填进命令里。
             */
            val text = if (info.blockStates.isEmpty()) {
                info.blockId
            } else {
                info.blockId + info.blockStates.joinToString(",", "[", "]")
            }
            copyText(text)
            setStatus(act.getString(R.string.map_copy_block_copied, text))
        }
        }

        if (hasSession) {
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_copy_biome_id)) copyBiome@{
            val info = lastBlockInfo
            if (info == null || info.biomeId < 0) {
                setStatus(act.getString(R.string.map_copy_biome_unavailable))
                return@copyBiome
            }
            val text = info.biomeId.toString()
            copyText(text)
            setStatus(act.getString(R.string.map_copy_biome_copied, text))
        }
        }

        /*
         * 区块编辑器（2026-12-18，待办第 6 项）。
         *
         * 用户原话：「区块编辑器：单区块级别的方块 / 实体 / 群系查看与修改」。
         *
         * 放在长按菜单里，和「区块修复」挨着 —— 都是针对这一个区块
         * 的操作。点击后先看这个区块里有什么，再决定改什么。
         */
        if (hasSession) {
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_chunk_editor)) {
            showChunkEditor(cx, cz)
        }
        }

        /*
         * 区块修复（2026-12-18，待办第 8 项）。
         *
         * 放在长按菜单：它是「针对这一个区块」的操作，和旁边的
         * 「传送到这里」「复制方块 ID」同属一类。
         */
        /*
         * 编辑实体（2026-12-19）。
         *
         * 用户原话：「能不能在菜单里多一个编辑实体 然后编辑就不去和
         * 主页的那个编辑一起用 直接使用全屏编辑的逻辑」。
         *
         * 一个区块里通常有多只实体，先列出来让用户选；
         * 只有一只时跳过选择直接进。
         */
        if (hasSession) {
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_edit_entity)) {
            editEntityInChunk(cx, cz)
        }
        }

        if (hasSession) {
        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_chunk_repair)) {
            showChunkRepair(cx, cz)
        }
        }

        /*
         * 删除区块（2026-12-31 二次修复）：
         * 多选状态下用户长按选中范围内的区块再点删除，应该删除**整个选区**
         * （用户截图：已选 31 个区块，但确认框只显示 (3,9) 一个）。
         * 当前区块在选区里时 → 删选区并显示数量；否则删当前这一块。
         */
        if (hasSession) {
        val selectedChunksNow = mapView?.selectedChunksSnapshot() ?: emptyList()
        val inSelection = selectedChunksNow.any { it.first == cx && it.second == cz }
        if (selectedChunksNow.isNotEmpty() && inSelection) {
            actions += GridMenuDialog.Item(
                act.getString(R.string.map_selection_delete_biome_chunks, selectedChunksNow.size)
            ) {
                confirmDeleteChunks(selectedChunksNow)
            }
        } else {
            actions += GridMenuDialog.Item(act.getString(R.string.map_menu_delete_chunk)) {
                confirmDeleteChunks(listOf(Pair(cx, cz)))
            }
        }

        }

        actions += GridMenuDialog.Item(act.getString(R.string.map_menu_tp_command)) {
            /*
             * 直接给一条能粘进游戏聊天的指令。
             *
             * 这是「没有写回权限也能用」的传送方式：用户自己粘到聊天框
             * 执行，游戏自己负责改存档 —— 我们不碰数据，也就没有风险。
             */
            val y = playerYForCommand()
            val cmd = "/tp @s $blockX $y $blockZ"
            copyText(cmd)
            setStatus(act.getString(R.string.map_menu_cmd_copied, cmd))
        }

        /*
         * 两列网格菜单（2026-12-19）。
         *
         * 原来用 setItems 排成单列，8 项已经占满一屏还要滚，
         * 而每项只有四个字，横向空间全空着。改成一列放两个：
         *
         *   设为传送目标 | 设为重生点
         *   复制坐标     | 复制方块 ID
         *   ...
         *
         * 同样的项数只占一半高度。
         */
        var blockTitleView: android.widget.TextView? = null
        val dlg = GridMenuDialog.show(act, title, actions,
            onTitleView = { tv -> blockTitleView = tv })

        /*
         * 补详情到标题（2026-12-12 / 2026-12-13）。
         *
         * 参照 btr 的做法：长按后标题直接就是「该点是什么」——
         * ```
         * (-1024, 512)  区块(-64, 32)  高度: 72  方块: grass_block  群系: 平原
         * ```
         * 用户先看到信息，再决定要做什么，比「先选工具再点地图」
         * 少一步心理负担。
         *
         * 读库要走 IO，所以先弹窗、查到再追加，不卡住显示。
         */
        if (session != null) {
            val s = session!!
            activity.lifecycleScope.launch {
                /*
                 * 改用 blockInfoAt（2026-12-17）：一次拿到高度、
                 * 方块 id（含 states）、群系 id 与名字。
                 *
                 * 以前要分别调 columnInfoAt 和 biomeNameAt 两次，
                 * 读两遍同一个区块，而且拿不到群系数字 id。
                 */
                val info = withContext(Dispatchers.IO) {
                    try {
                        s.blockInfoAt(blockX, blockZ, currentDim)
                    } catch (_: Throwable) {
                        null
                    }
                }
                val biomeSummary = withContext(Dispatchers.IO) {
                    try {
                        s.chunkBiomeSummary(cx, cz, currentDim)
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                if (info == null) return@launch

                lastBlockInfo = info

                /*
                 * 标题（用户箭头指的那块）补上群系信息（2026-12-31）：
                 *   · 当前点群系：来自 BlockInfo（存档优先，读不到退种子）
                 *   · 单区块内多群系：16×16 顶部群系列统计，按占比从高到低
                 *     例：区块内群系: 平原 60% / 森林 40%
                 * 单群系时只显示当前点那一个，不重复列出。
                 */
                val zhB = activity.resources.configuration.locales[0].language == "zh"
                fun biomeLabel(id: Int): String =
                    yhjmew.nibnya.map.BiomeColors.nameOf(id)
                        ?: yhjmew.nibnya.nbt.NbtTranslator.getString(
                            yhjmew.nibnya.R.string.biome_unknown_fmt, id,
                        )
                val extra = buildString {
                    if (info.blockId.isNotBlank()) {
                        if (zhB) append("  高度: ") else append("  Y: ")
                        append(info.y)
                        if (zhB) append("  方块: ") else append("  Block: ")
                        append(shortBlockName(info.blockId))
                    }
                    if (info.biomeName != null) {
                        if (zhB) append("  群系: ") else append("  Biome: ")
                        append(info.biomeName)
                    }
                    if (biomeSummary.size > 1) {
                        if (zhB) append("  区块内: ") else append("  In chunk: ")
                        append(biomeSummary.joinToString(" / ") { (id, pct) ->
                            "${biomeLabel(id)} $pct%"
                        })
                    }
                }
                if (extra.isNotEmpty()) {
                    // GridMenuDialog 的标题是自定义 TextView，dlg.setTitle 改不到它
                    blockTitleView?.text = title + extra
                }
            }
        } else {
            /*
             * 种子预览模式（2027-01-02）：没有存档，用种子源的群系
             * 给长按标题补上群系名（没有方块高度/ID）。
             */
            val src = previewSource
            val zhB = act.resources.configuration.locales[0].language == "zh"
            val id = try {
                src?.biomeAt(blockX, blockZ) ?: -1
            } catch (_: Throwable) {
                -1
            }
            if (id >= 0) {
                val name = yhjmew.nibnya.map.BiomeColors.nameOf(id) ?: id.toString()
                blockTitleView?.text =
                    title + (if (zhB) "  群系: " else "  Biome: ") + name
            }
        }
    }

    /**
     * 区块菜单 → 编辑实体（2026-12-19）。
     *
     * 流程：
     *   1. IO 线程扫出这个区块里的实体（复用 EntityIndex 的摘要表）
     *   2. 一只 → 直接进；多只 → 弹选择框
     *   3. 把该实体的 NBT 交给编辑器，以「独立实体」模式打开
     *   4. 编辑器里点保存 → 写回工作副本的 LevelDB
     */
    private fun editEntityInChunk(cx: Int, cz: Int) {
        val s = session ?: run {
            setStatus(activity.getString(R.string.map_entity_edit_none))
            return
        }
        activity.lifecycleScope.launch {
            val records = withContext(Dispatchers.IO) {
                try {
                    EntityIndex(s.database().rawDb()).entitiesInChunk(cx, cz, currentDim)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            /*
             * 空区块不再提前返回（2026-12-21 改）。
             *
             * 用户原话：「某个区块没有任何实体可以创建，而不是说显示
             * 『这里没有实体』，就导致没办法去在此处创建实体」。
             *
             * 上一版在这里弹一个只有「确定」的框就 return，
             * 于是空区块永远无法走「添加实体」那条路。
             * 现在把空列表也交给 EntityNbtPickerDialog ——
             * 它会显示一句说明 + 「添加实体」按钮。
             */
            /*
             * 准星指着的那只（2026-12-20）。
             *
             * 只有开了准星才有意义：用户把十字对着一只生物，长按那个区块，
             * 列表里把这只排最前并标出来，不用自己算十字对着哪一格。
             *
             * 判据：水平距离 ≤ 2 格。实体站在准星那一格附近就算命中 ——
             * 1 格太严（准星对着脚和对着头会差一格）。
             */
            var targetUid: Long? = null
            val mv = mapView
            if (mv != null && mv.showCrosshair) {
                val (cbx, cbz) = mv.crosshairBlock()
                var best = 5.0   // 2 格内，取最近
                records.forEach { r ->
                    val dx = r.entity.x - cbx
                    val dz = r.entity.z - cbz
                    val d = kotlin.math.hypot(dx, dz)
                    if (d <= best) {
                        best = d
                        targetUid = r.uid
                    }
                }
            }

            /*
             * 一律走列表（2026-12-20 按用户要求）。
             *
             * 用户原话：「即使如果这个区块只有一个实体，那么也加载为列表」。
             *
             * 原来只有一只时直接跳进编辑器 —— 问题是用户看不到「这个区块
             * 到底有什么」，而且想删掉它时没有落脚点。统一进列表更一致。
             */
            EntityNbtPickerDialog.show(
                activity,
                records,
                targetUid,
                onDelete = { rec -> confirmDeleteEntity(rec) },
                onAdd = { addEntityHere(cx, cz) },
            ) { uid ->
                openEntityEditor(uid)
            }
        }
    }

    /**
     * 把一条实体记录交给地图页自己的全屏编辑器（2026-12-20）。
     *
     * 用户原话：「我的本意是当你选中了某一个生物而不是直接跳转到主页的修改，
     * 直接在当前的第一张图片选择了一个生物就弹出一个全屏编辑……
     * 这样如果你在主页再改别的也不会去影响到你在地图上编辑的生物」。
     *
     * 所以**不切页面、不碰 editorVM**：数据在这里读完，直接交给
     * [EntityEditorOverlay]，那是独立的一份编辑状态。
     */
    /**
     * 确认后删除一只实体（2026-12-20）。
     *
     * 删除是不可逆的（工作副本里的那一条会被真正删掉），
     * 所以先问一次。撤销栈里没有它 —— 那套只记位置类操作。
     */
    private fun confirmDeleteEntity(rec: EntityIndex.Record) {
        val s = session ?: return
        val name = EntityPickerDialog.entityName(rec.entity.typeId)
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.map_entity_delete))
            .setMessage(
                activity.getString(R.string.map_entity_delete_confirm) + "\n\n" + name
            )
            .setPositiveButton(activity.getString(R.string.btn_delete)) { _, _ ->
                activity.lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        try {
                            s.deleteEntity(rec.uid)
                        } catch (_: Throwable) {
                            false
                        }
                    }
                    if (ok) {
                        // 实体层要重扫，否则图标还留在原地
                        mapView?.setEntities(s.entities(currentDim))
                        setStatus(activity.getString(R.string.map_entity_deleted))
                    } else {
                        setStatus(activity.getString(R.string.map_entity_delete_failed))
                    }
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 「添加实体」：在这个区块建一条**空**记录（2026-12-20）。
     *
     * 用户原话：「创建一个空的数据就像全局数据里面的那些旧版本没有的，
     * 但是可以创建空的数据出来，但是所有东西只能让玩家自己去填写。
     * 就相当于一个空位，然后由玩家自己长按根节点去添加」。
     *
     * 所以这里只写一个空 Compound，不填 identifier / Pos —— 填半个
     * 假实体的后果是游戏把它当成未知实体直接删掉。
     */
    private fun addEntityHere(cx: Int, cz: Int) {
        val s = session ?: return
        activity.lifecycleScope.launch {
            val uid = withContext(Dispatchers.IO) {
                try {
                    s.addEmptyEntity(cx, cz, currentDim)
                } catch (_: Throwable) {
                    null
                }
            }
            if (uid == null) {
                setStatus(activity.getString(R.string.map_entity_add_failed))
                return@launch
            }

            // 实体层重扫，让新记录出现在下一次长按列表里
            val list = withContext(Dispatchers.IO) {
                try { s.entities(currentDim) } catch (_: Throwable) { emptyList() }
            }
            mapView?.setEntities(list)

            setStatus(activity.getString(R.string.map_entity_added))

            /*
             * 建完直接打开编辑器 —— 空记录在列表里显示成「?」，
             * 让用户先去找它再点一次是多余的。这里直接进根节点，
             * 他长按根节点就能开始加字段。
             */
            openEntityEditor(uid)
        }
    }

    private fun openEntityEditor(uid: Long) {
        val s = session ?: return
        activity.lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                try {
                    s.entityRaw(uid)
                } catch (_: Throwable) {
                    null
                }
            }
            if (raw == null) {
                setStatus(activity.getString(R.string.map_entity_edit_none))
                return@launch
            }
            val root = withContext(Dispatchers.IO) {
                try {
                    yhjmew.nibnya.nbt.BedrockParser.parseBytes(raw)
                } catch (_: Throwable) {
                    null
                }
            }
            if (root == null) {
                setStatus(activity.getString(R.string.map_entity_edit_none))
                return@launch
            }

            // 名字取 identifier，取不到就用 uid 兜底
            val name = try {
                val el = root.get("identifier")
                val id = when {
                    el == null -> null
                    el.isJsonPrimitive -> el.asString
                    el.isJsonObject -> el.asJsonObject.get("v")?.takeIf { it.isJsonPrimitive }?.asString
                    else -> null
                }
                /*
                 * 空实体没有 identifier，别把 uid 当标题（2026-12-21）。
                 *
                 * 用户原话：「第三张图片的uid是怎么回事？当我点击不同的
                 * 区块去尝试创建的时候，那串数字都会随时改变」。
                 *
                 * uid 是随机生成的记录编号，每次创建都不同，对用户
                 * 没有任何意义 —— 那串数字只会让人以为「我是不是建错了」。
                 * 空实体统一叫「（未命名实体）」，和列表里保持一致。
                 */
                if (id.isNullOrBlank()) {
                    activity.getString(R.string.map_entity_unnamed)
                } else {
                    EntityPickerDialog.entityName(id)
                }
            } catch (_: Throwable) {
                "uid $uid"
            }

            /*
             * 写回：序列化 → 写 LevelDB。
             * 只写工作副本；真存档仍要用户回地图点保存。
             */
            entityEditor.open(name, root) { data ->
                val bytes = try {
                    yhjmew.nibnya.nbt.BedrockParser.writeToBytes(data)
                } catch (_: Throwable) {
                    null
                }
                if (bytes == null) false else s.putEntityRaw(uid, bytes)
            }
        }
    }

    /**
     * 把会话里的玩家位置同步给 MapView（U5-1，2026-12-08）。
     *
     * ## 为什么要判维度
     * 存档里只记「玩家现在在哪个维度」（DimensionId 是单值），
     * 而地图可以看三个维度。用户切到下界时，玩家其实可能还在主世界 ——
     * 这时候画标记是错的，会让人以为自己在下界。
     *
     * 所以：玩家所在的维度 == 正在看的维度，才显示。
     */
    private fun syncPlayerMarker() {
        val pos = playerBase()
        val usable = pos != null && pos.dimension == currentDim

        // 定位按钮跟着头像走：没有位置（或不在当前维度）时置灰，
        // 而不是点了没反应 —— 后者会让用户以为按钮坏了
        btnLocate?.isEnabled = usable
        btnLocate?.alpha = if (usable) 1f else 0.35f

        if (!usable) {
            mapView?.setPlayerPosition(null, null)
            return
        }
        mapView?.setPlayerPosition(pos.x, pos.z)
    }

    /**
     * 只切维度，不重开数据库。
     *
     * 这是「来回切维度会 OOM / ANR」的正面修复：以前直接 openWorld()，
     * 每次都要重走 Shizuku 拷贝 + 全库扫描，还会把其他维度的瓦片全丢掉。
     */
    private fun switchDimension(dim: Int) {
        val s = session
        if (s == null) {
            // 种子预览模式：没有存档也要能切维度看群系/结构
            if (previewSeed != null) {
                startSeedPreview(previewSeed!!, dim, keepDimension = true)
            } else {
                openWorld()
            }
            return
        }
        val tiles = s.tilesOrNull() ?: run { openWorld(); return }

        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            try {
                setStatus(activity.getString(R.string.map_status_preparing))
                /*
                 * IO 块同时把「遮罩」和「锚点」准备好（2026-12-17 修）。
                 * biomeMask() 首次会打开 LevelDB —— 留在主线程会卡死。
                 */
                val pre = withContext(Dispatchers.IO) {
                    s.setDimension(dim)
                    s.trimBiomeMasks(dim)
                    val mask = runCatching { s.biomeMask(dim) }.getOrNull()
                    val anchor = s.anchorChunk(dim, MapSettings.anchorMode(activity))
                        ?: s.seedSourceOrNull()?.spawnPoint()?.let {
                            Pair(floorDiv(it.first, 16), floorDiv(it.second, 16))
                        }
                    Pair(anchor, mask)
                }
                val anchor = pre.first
                val dimMask = pre.second
                if (anchor == null) {
                    setStatus(activity.getString(R.string.map_status_no_data))
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    // 维度变了，旧视图的 wanted/缓存签名都要重算
                    mapView?.setTileSource(null)
                    mapView?.setBaseSource(null)
                    mapView?.setTileSource(tiles)
                    mapView?.setBaseSource(s.seedSourceOrNull())
                    mapView?.centerOn(anchor.first * 16 + 8, anchor.second * 16 + 8)
                    mapView?.setGesturesEnabled(true)

                    /*
                     * 打开成功后做一次容量清理（2026-12-13）。
                     *
                     * 工作副本现在跨会话保留，多个世界加起来可能很大。
                     * 这里在**后台**按「最久没用」的顺序删到 2 GB 以内，
                     * 当前这份永远保留，所以不影响正在看的地图。
                     */
                    withContext(Dispatchers.IO) {
                        try {
                            s.pruneWorks(
                                vm.worksDir(activity),
                                s.workDir.name,
                            )
                        } catch (e: Throwable) {
                            AppLogger.warn("MapPage", "清理工作副本失败：${e.message}")
                        }
                    }
                                        /*
                     * 遮罩已经在上面 IO 块里建好了，直接挂 ——
                     * 不再在这里调 biomeMask()（会开库）。
                     */
                    mapView?.setBiomeMask(dimMask)
                    mapView?.setBiomeFilter(biomeFilter, biomeFilterExclude)
                    mapView?.setEntityFilter(entityFilter, entityFilterExclude)
                    mapView?.setBiomeMaskAlpha(biomeMaskAlpha)
                    mapView?.clearVisited()
                    mapView?.clearSlimeCache()
                    mapView?.showSlime = slimeOn && currentDim == 0
                mapView?.showBiomes = biomesOn
                    mapView?.structureDim = currentDim
                    mapView?.worldSeed = s.seedSourceOrNull()?.worldSeed
                    mapView?.structureDim = currentDim
                    mapView?.structureVer = effectiveStructureVer()
                    mapView?.showStructures = structuresOn
                    mapView?.setStructureFilter(effectiveStructureFilter(), structureFilterExclude)
                    mapView?.clearStructureCacheNow()
                    // 维度切换后 chip 上的「结构 N 种」要换成目标维度的筛选状态
                    applyChips()
                    syncPlayerMarker()
                    loadChunkKeys(s, currentDim)
                    loadEntities(s, currentDim)
                }
                schedulePreload()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.error("MapPage", "切换维度失败", e)
                setStatus(activity.getString(R.string.map_status_failed, e.message ?: "unknown"))
            }
        }
    }

    /**
     * 顶栏溢出菜单（2026-12-09）。
     *
     * 只放「不属于地图操作本身」的低频项：
     *   · 预加载半径 —— 原来是顶栏上第四个等宽文字按钮
     *   · 清理旧副本 —— 一年点两次
     *
     * 不放「回到玩家」「适配范围」：那两个已经有浮动按钮，
     * 重复出现只会让菜单变长。
     */
    /**
     * 顶栏 ⋮ 菜单（2026-12-17 按上下文收敛）。
     *
     * ## 之前的问题
     * 两项是**无条件**列出的：
     *   · 预加载半径 —— 没有会话时 `schedulePreload()` 第一行就 return，
     *     改了也不会有任何效果
     *   · 清理旧副本 —— 现在 `sweepStaleCopies()` 只剩清临时 level.dat，
     *     绝大多数时候返回 0，用户点了只看到「没有需要清理的副本」
     *
     * 菜单里不该有「点了什么都不会变」的项。按当前状态筛：
     *   · 没有打开世界 → 两项都不显示（此时整个 ⋮ 也在空态里被隐藏了）
     *   · 有世界 → 显示半径；清理项只在真有临时文件时才给
     */
    private fun showMoreMenu() {
        val hasSession = session != null

        // (图标资源 id, 文字, 动作) —— 图标 0 表示不带（2026-12-20）
        val items = ArrayList<Triple<Int, String, () -> Unit>>(6)

        if (hasSession) {
            val r = preloadRadius
            val radiusText = if (r == null) {
                activity.getString(R.string.map_radius_auto)
            } else {
                activity.getString(R.string.map_radius_fmt, r)
            }
            items += Triple(
                R.drawable.widget_small_replay,
                activity.getString(R.string.map_more_radius_fmt, radiusText),
            ) { showRadiusMenu() }
        }

        /*
         * 重新加载地图（2026-12-18）。
         *
         * 用户原话：「给一个重新刷新的按钮，这样子也可以去重新拉取
         * 用户所选的、原来被玩家玩过的一模一样的地图」。
         *
         * 和「重新点一次世界」等价：丢会话 → 重抄 db → 重算哈希 → 重挂瓦片。
         * 放在 ⋮ 里是因为它低频 —— 玩家在游戏里玩完后才需要点一次。
         */
        /*
         * 跳转坐标（2026-12-20，参考 NaroX）。
         *
         * 用户原话：「似乎我们目前这个玩家跳转还是比较欠缺的，
         * 看看 naro 能不能找到什么些可读的东西」。
         *
         * 放在 ⋮ 里而不是顶栏：它的频率远低于「定位到玩家」，
         * 但比「修复 DB」高得多，所以排在重新加载之前。
         */
        if (hasSession) {
            items += Triple(
                R.drawable.map_marker_distance,
                activity.getString(R.string.map_more_jump),
            ) { showTeleportDialog() }
        }

        if (hasSession) {
            items += Triple(
                R.drawable.map_replay,
                activity.getString(R.string.map_more_reload),
            ) { reloadMap() }
        }

        /*
         * 修复 DB（2026-12-18，参考 NaroX）。
         *
         * 低频兜底功能：存档「打不开 / 区块数据错误」时才用。
         * 放在 ⋮ 里，和「重新加载地图」一样属于工具类。
         */
        if (hasSession) {
            items += Triple(
                R.drawable.database_db,
                activity.getString(R.string.map_more_repair_db),
            ) { confirmRepairDb() }
        }

        /*
         * ⋮ 里**不再**列任何选区项（2026-12-17）。
         *
         * 用户原话：「选区还是会被那三个点影响到」——
         * 选区已经全部收进抽屉的 chip 与内嵌操作区，再在 ⋮ 里
         * 挂一个入口只会让用户以为「选区菜单还在那三个点里」。
         */

        if (hasSession && hasStaleTempFiles()) {
            items += Triple(0, activity.getString(R.string.map_more_sweep)) {
                val n = sweepStaleCopies()
                setStatus(
                    if (n > 0) activity.getString(R.string.map_more_swept, n)
                    else activity.getString(R.string.map_more_swept_none)
                )
            }
        }

        if (items.isEmpty()) {
            setStatus(activity.getString(R.string.map_more_nothing_here))
            return
        }

        /*
         * 下拉气泡（2026-12-18 按用户要求）。
         *
         * 用户原话：「第一张图片把样式改成下拉选择弹出菜单」。
         *
         * 原来是 FontAlertDialog（整块居中弹窗，带标题区和「取消」按钮）——
         * 对「三个点」这种工具菜单来说太重了：它只是两个选项，
         * 却占掉半个屏幕。现在改成锚在按钮下方的小气泡，和设置页里
         * 那些下拉选择框是同一种形态。
         *
         * ⚠️ 不用 DropDownSpinner：那是给「选中当前值」设计的，
         *    菜单项是动作而不是选项，没有"当前选中"的概念。
         *    ListPopupWindow 就是干这个的。
         */
        showDropdownMenu(
            btnMore,
            items.map { it.second },
            items.map { it.first }.toIntArray(),
        ) { which ->
            items.getOrNull(which)?.third?.invoke()
        }
    }

    /**
     * 跳转坐标（2026-12-20）。
     *
     * 初始值取**视口中心**，而不是玩家位置 —— 用户多半是在看某个
     * 远处区域，想过去；要玩家位置点对话框里的「玩家坐标」就行。
     */
    private fun showTeleportDialog() {
        val mv = mapView ?: return
        val (bx, bz) = mv.crosshairBlock()
        val p = playerBase()
        val y = p?.y?.toInt() ?: 64
        val pos = p?.let { Triple(it.x.toInt(), it.y.toInt(), it.z.toInt()) }
            ?.takeIf { p.dimension == currentDim }

        TeleportDialog.show(activity, bx, y, bz, pos) { x, y2, z ->
            mv.centerOn(x, z)
            setStatus(activity.getString(R.string.teleport_done, x, y2, z))
        }
    }

    /**
     * 把一个动作列表以「下拉气泡」的方式弹在 anchor 下方（2026-12-18）。
     *
     * 和设置页的下拉框同一种形态：白色圆角小面板，贴着触发按钮，
     * 点外面就关。没有标题、没有取消按钮。
     *
     * @param anchor  锚点控件（通常是触发它的按钮）
     * @param labels  每行的文字
     * @param onPick  选中回调（下标）
     */
    /**
     * 下拉气泡。
     *
     * @param icons 与 [labels] 等长；0 表示这一行不带图标（2026-12-20 加）
     */
    private fun showDropdownMenu(
        anchor: android.view.View?,
        labels: List<String>,
        icons: IntArray = IntArray(0),
        onPick: (Int) -> Unit,
    ) {
        val a = anchor ?: return
        val ctx = activity

        /*
         * 用 TextView 列表手工建 adapter 而不是 ArrayAdapter + 系统布局：
         *  · 系统布局的字色/内边距在浅色/深色主题下不一致
         *  · 这里要套 AppFont（项目字体），系统布局抓不到
         */
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = labels.size
            override fun getItem(position: Int): Any = labels[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup?): android.view.View {
                val d = ctx.resources.displayMetrics.density
                val tv = (convertView as? TextView) ?: TextView(ctx).apply {
                    setPadding(
                        (14 * d).toInt(), (11 * d).toInt(),
                        (16 * d).toInt(), (11 * d).toInt(),
                    )
                    textSize = 14f
                    setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.app_text_primary))
                    AppFont.apply(this)
                }
                tv.text = labels[position]
                /*
                 * 图标（2026-12-20）。
                 * 用 compound drawable 而不是横向 LinearLayout ——
                 * 复用列表项能省一次 convertView 回收的麻烦，
                 * 而且 drawablePadding 自动跟着文字的 baseline 走。
                 */
                val icon = if (position < icons.size) icons[position] else 0
                if (icon != 0) {
                    tv.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                    tv.compoundDrawablePadding = (10 * d).toInt()
                    tv.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(ctx, R.color.app_text_primary)
                    )
                } else {
                    tv.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                }
                return tv
            }
        }

        /*
         * 宽度：按最宽那行文字实测（左右各 16dp 内边距）。
         *
         * 不能直接 WRAP_CONTENT —— ListPopupWindow 的 WRAP_CONTENT
         * 靠测量的第一项定宽，第二项更长时会被截断。
         * 自己算一遍最稳。
         */
        val density = ctx.resources.displayMetrics.density
        val paint = android.text.TextPaint().apply {
            textSize = 14f * ctx.resources.displayMetrics.scaledDensity
        }
        val widest = labels.maxOfOrNull { paint.measureText(it) } ?: 0f
        // 有图标时每行右侧还要留出 24dp 图标 + 10dp 间距
        val iconExtra = if (icons.any { it != 0 }) (34 * density).toInt() else 0
        val wantW = (widest.toInt() + (30 * density).toInt() + iconExtra)
            .coerceAtLeast((a.width + 16).coerceAtLeast(120))

        val pop = android.widget.ListPopupWindow(ctx).apply {
            setAdapter(adapter)
            anchorView = a
            /*
             * isModal = true 才会「点外面就关」——
             * false 时 PopupWindow 不接收外面触点的关闭事件。
             */
            isModal = true
            inputMethodMode = android.widget.ListPopupWindow.INPUT_METHOD_NOT_NEEDED
            setBackgroundDrawable(
                androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.bg_map_dropdown)
            )
            width = wantW
            height = android.widget.ListPopupWindow.WRAP_CONTENT
            /*
             * 锚点在右上角，气泡从按钮右边缘向左展开 ——
             * 否则气泡会往屏幕右边溢出。
             */
            horizontalOffset = (a.width - wantW).coerceAtMost(0)
            verticalOffset = (4 * density).toInt()
            setAnimationStyle(0)
        }

        pop.setOnItemClickListener { _, _, position, _ ->
            pop.dismiss()
            onPick(position)
        }
        pop.show()
    }

    /**
     * 区块编辑器（2026-12-18，待办第 6 项）。
     *
     * 用户原话：「区块编辑器：单区块级别的方块 / 实体 / 群系查看与修改」。
     *
     * ## 看什么
     * 一个区块 16×16×384 ≈ 9.8 万个方块 —— 列明细没人看得下去。所以
     * 给的是**统计**：
     *
     * ```
     * 方块：grass_block × 1200、dirt × 800、stone × 300…
     * 实体：Zombie、Cow …
     * 群系：平原、森林…
     * ```
     *
     * ## 改什么
     * 「修改」这一版先做**群系**（有现成的写回链路：Bedrock id →
     * writeChunkBiome → 备份 → 覆盖回存档）。方块级别的修改要重编码
     * 整个子区块的调色板 + 位打包索引，那是另一块工作 —— 先把能改的
     * 做实，不要为了「看起来全」而写一个不可靠的方块写入。
     *
     * ⚠️ 读概要会碰数据库，必须在 IO。
     */
    private fun showChunkEditor(cx: Int, cz: Int) {
        val s = session ?: return
        val act = activity
        activity.lifecycleScope.launch {
            val sum = withContext(Dispatchers.IO) {
                try {
                    s.chunkSummary(cx, cz, currentDim)
                } catch (_: Throwable) {
                    null
                }
            }
            if (sum == null) {
                setStatus(act.getString(R.string.map_chunk_editor_empty))
                return@launch
            }

            /* 文本概要：每类最多列 8 行，太多就把面板撑爆了 */
            val text = buildString {
                append(act.getString(R.string.map_chunk_editor_blocks))
                append("\n")
                if (sum.blocks.isEmpty()) {
                    append("  ").append(act.getString(R.string.map_chunk_editor_none))
                    append("\n")
                } else {
                    sum.blocks.take(8).forEach { (name, n) ->
                        append("  ").append(name).append(" × ").append(n).append("\n")
                    }
                    if (sum.blocks.size > 8) {
                        append("  ").append(act.getString(R.string.map_chunk_editor_more, sum.blocks.size - 8))
                        append("\n")
                    }
                }
                append("\n")
                append(act.getString(R.string.map_chunk_editor_entities, sum.entities.size))
                if (sum.entities.isNotEmpty()) {
                    val grouped = sum.entities.groupingBy { it.typeId }.eachCount()
                        .entries.sortedByDescending { it.value }
                    append("\n")
                    grouped.take(6).forEach { (type, n) ->
                        append("  ").append(type).append(" × ").append(n).append("\n")
                    }
                }
                append("\n")
                append(act.getString(R.string.map_chunk_editor_biomes))
                append("\n")
                if (sum.biomes.isEmpty()) {
                    append("  ").append(act.getString(R.string.map_chunk_editor_none))
                } else {
                    sum.biomes.take(6).forEach { (id, n) ->
                        val java = yhjmew.nibnya.map.BiomeIds.toJava(id)
                        val nm = yhjmew.nibnya.map.BiomeColors.nameOf(java) ?: ("#" + id)
                        append("  ").append(nm).append(" (").append(id).append(") × ").append(n)
                        append("\n")
                    }
                }
            }

            val actions = ArrayList<Pair<String, () -> Unit>>(2)
            actions += act.getString(R.string.map_chunk_editor_set_biome) to {
                /*
                 * 改群系：复用「选区批量改群系」的同一条链路
                 * （Bedrock 原始 id → writeChunkBiome → 备份 → 写回）。
                 * 这里只传一个区块坐标。
                 */
                yhjmew.nibnya.map.BedrockBiomePickerDialog.show(act) { entry ->
                    vm.setChunksBiome(
                        act,
                        folder ?: return@show,
                        listOf(cx to cz),
                        entry.id,
                        currentDim,
                        s.workDir.absolutePath,
                    ) { ok, _, _ ->
                        setStatus(
                            act.getString(
                                if (ok) R.string.map_chunk_editor_biome_done
                                else R.string.map_chunk_editor_biome_failed
                            )
                        )
                        if (ok) reloadMap()
                    }
                }
            }

            FontAlertDialog.DlgBuilder(act)
                .setTitle(act.getString(R.string.map_chunk_editor_title, cx, cz))
                .setMessage(text)
                .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                    actions.getOrNull(which)?.second?.invoke()
                }
                .setNegativeButton(act.getString(R.string.btn_cancel), null)
                .show()
        }
    }

    /**
     * 「修改区块版本」对话框（2026-12-18，参考 NaroX）。
     *
     * 先读出这个区块现有的子区块版本分布，再让用户选转成哪个：
     * ```
     * 当前：v9 × 24
     * [ 转成 v8 (旧版) ]
     * [ 转成 v9 (1.18+) ]
     * ```
     * 只有一种版本时也允许转 —— 用户可能就是「想转成另一种」。
     */
    private fun showChunkVersion(cx: Int, cz: Int) {
        val s = session ?: return
        val act = activity
        activity.lifecycleScope.launch {
            val versions = withContext(Dispatchers.IO) {
                try {
                    s.subChunkVersions(cx, cz, currentDim)
                } catch (_: Throwable) {
                    null
                }
            }
            if (versions == null) {
                setStatus(act.getString(R.string.map_chunk_repair_failed))
                return@launch
            }
            if (versions.isEmpty()) {
                setStatus(act.getString(R.string.map_chunk_version_nothing))
                return@launch
            }
            val desc = versions.entries.joinToString("  ") { "v${it.key} × ${it.value}" }
            val actions = listOf(
                act.getString(R.string.map_chunk_version_to_v9) to true,
                act.getString(R.string.map_chunk_version_to_v8) to false,
            )
            FontAlertDialog.DlgBuilder(act)
                .setTitle(act.getString(R.string.map_chunk_version_title, cx, cz))
                .setMessage(act.getString(R.string.map_chunk_version_current, desc))
                .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                    val toV9 = actions.getOrNull(which)?.second ?: return@setItems
                    vm.convertChunkVersion(
                        act, folder ?: return@setItems, cx, cz, currentDim,
                        s.workDir.absolutePath, toV9,
                    ) { ok, n ->
                        if (ok) {
                            setStatus(act.getString(R.string.map_chunk_version_done, n))
                            reloadMap()
                        } else {
                            setStatus(act.getString(R.string.map_chunk_version_failed))
                        }
                    }
                }
                .setNegativeButton(act.getString(R.string.btn_cancel), null)
                .show()
        }
    }

    /**
     * 「修复 DB」确认（2026-12-18，参考 NaroX）。
     *
     * 这是**兜底**操作：平时不该用到。所以先给一段说明，
     * 确认后才动 —— 它会丢弃读不出来的键。
     */
    private fun confirmRepairDb() {
        val s = session ?: run {
            setStatus(activity.getString(R.string.map_more_nothing_here))
            return
        }
        val act = activity
        FontAlertDialog.DlgBuilder(act)
            .setTitle(act.getString(R.string.map_more_repair_db))
            .setMessage(act.getString(R.string.map_repair_db_hint))
            .setPositiveButton(act.getString(R.string.btn_confirm)) { _, _ ->
                vm.repairDb(
                    act, folder ?: return@setPositiveButton, s.workDir.absolutePath,
                ) { ok, n ->
                    if (ok) {
                        setStatus(act.getString(R.string.map_repair_db_done, n))
                        reloadMap()
                    } else {
                        setStatus(act.getString(R.string.map_repair_db_failed))
                    }
                }
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 「区块修复」对话框（2026-12-18，待办第 8 项）。
     *
     * 用户原话：「区块修复：检测损坏或缺失的区块，提供重建 / 删除」。
     *
     * ## 先体检，再给选项
     * 不是一上来就弹「要重建还是删除」，而是先跑 [MapSession.inspectChunk]
     * 告诉用户这一块是什么状态：
     *
     * ```
     * 正常 —— 子区块 N 个，全部解析得出来
     * 缺失 —— 这个坐标没有任何数据（从没生成 / 被删）
     * 损坏 —— 有键但解析不出来（坏字节 / 截断）
     * ```
     *
     * ## 健康区块不给「重建」
     * 对一个好好的区块点「重建」等于把它夷平。所以正常状态只显示
     * 体检结果，动作列表为空 —— 这是保护，不是功能缺失。
     */
    private fun showChunkRepair(cx: Int, cz: Int) {
        val s = session ?: return
        val act = activity
        activity.lifecycleScope.launch {
            val health = withContext(Dispatchers.IO) {
                try {
                    s.inspectChunk(cx, cz, currentDim)
                } catch (_: Throwable) {
                    null
                }
            }
            if (health == null) {
                setStatus(act.getString(R.string.map_chunk_repair_failed))
                return@launch
            }

            val stateText = when {
                health.isBroken -> act.getString(
                    R.string.map_chunk_state_broken,
                    health.brokenSubChunks,
                    health.subChunkKeys,
                )
                health.isMissing -> act.getString(R.string.map_chunk_state_missing)
                else -> act.getString(
                    R.string.map_chunk_state_ok,
                    health.validSubChunks,
                    health.biomeState,
                )
            }

            if (health.isBroken || health.isMissing) {
                val actions = listOf(
                    act.getString(R.string.map_chunk_action_version) to {
                        showChunkVersion(cx, cz)
                    },
                    act.getString(R.string.map_chunk_action_rebuild) to {
                        vm.applyChunkEdit(
                            act, folder ?: return@to, cx, cz, currentDim,
                            s.workDir.absolutePath, rebuild = true,
                        ) { ok, _ ->
                            if (ok) {
                                setStatus(act.getString(R.string.map_chunk_repair_done))
                                reloadMap()
                            } else {
                                setStatus(act.getString(R.string.map_chunk_repair_failed))
                            }
                        }
                    },
                    act.getString(R.string.map_chunk_action_delete) to {
                        vm.applyChunkEdit(
                            act, folder ?: return@to, cx, cz, currentDim,
                            s.workDir.absolutePath, rebuild = false,
                        ) { ok, _ ->
                            if (ok) {
                                setStatus(act.getString(R.string.map_chunk_repair_done))
                                reloadMap()
                            } else {
                                setStatus(act.getString(R.string.map_chunk_repair_failed))
                            }
                        }
                    },
                )
                FontAlertDialog.DlgBuilder(act)
                    .setTitle(act.getString(R.string.map_chunk_repair_title, cx, cz))
                    .setMessage(stateText + "\n\n" + act.getString(R.string.map_chunk_repair_hint))
                    .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                        actions.getOrNull(which)?.second?.invoke()
                    }
                    .setNegativeButton(act.getString(R.string.btn_cancel), null)
                    .show()
            } else {
                /*
                 * 健康区块（2026-12-18 补）。
                 *
                 * 上一版这里只给一个「知道了」—— 但「修改区块版本」是
                 * **独立操作**（NaroX 也是单独一项）：用户可能就是想把
                 * 旧 v8 存档转成 v9（或反过来），和区块健不健康无关。
                 * 所以给一个「修改区块版本」的入口。
                 */
                val actions = listOf(
                    act.getString(R.string.map_chunk_action_version) to {
                        showChunkVersion(cx, cz)
                    },
                )
                FontAlertDialog.DlgBuilder(act)
                    .setTitle(act.getString(R.string.map_chunk_repair_title, cx, cz))
                    .setMessage(stateText + "\n\n" + act.getString(R.string.map_chunk_repair_healthy_hint))
                    .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                        actions.getOrNull(which)?.second?.invoke()
                    }
                    .setNegativeButton(act.getString(R.string.btn_cancel), null)
                    .show()
            }
        }
    }

    /**
     * 重新加载当前世界的地图（2026-12-18）。
     *
     * 把当前会话整个丢掉，从磁盘重读一份 —— 等价于「关掉世界再打开」。
     *
     * ## 展哪些步骤
     * ```
     * dropSessionAndWait()  → 停预取 / 取消加载 / 关库 / 摘掉数据源
     * openWorld()           → 重抄 db / 重算内容哈希 / 建瓦片 / 定位
     * ```
     *
     * ## 为什么要等
     * `session` 不置空的话 `openWorld()` 第一行 `session ?: ...` 会
     * 直接复用旧会话 —— 改了也白改（这是上一轮修过一次的同类坑）。
     */
    private fun reloadMap() {
        val f = folder ?: return
        activity.lifecycleScope.launch {
            setStatus(activity.getString(R.string.map_status_reloading))
            dropSessionAndWait()
            if (folder == f) openWorld()
        }
    }

    /**
     * 有没有可清的临时文件（2026-12-17）。
     *
     * ⚠️ 要在 IO 上跑：`Works` 下目录多时列一遍不便宜。
     * 但这是点 ⋮ 的瞬间，一次几十毫秒可以接受 —— 比起弹一个
     * 「没有需要清理的副本」，先判断更符合「菜单只列能做的事」。
     */
    private fun hasStaleTempFiles(): Boolean = try {
        val keepDat = session?.currentLevelDatPath()
        vm.worksDir(activity).listFiles()?.any { f ->
            f.isFile && f.name.startsWith("map_level_") &&
                (keepDat == null || f.absolutePath != keepDat)
        } ?: false
    } catch (_: Throwable) {
        false
    }

    /**
     * 切换多选模式（2026-12-17）。
     *
     * ## 为什么必须告知用户
     * 多选模式下**单指拖动不再平移地图**，改成了框选。
     * 这是个会改变核心操作手感的模式 —— 不说明的话，用户会以为
     * 「地图卡住了 / 拖动坏了」。所以每次进入都给一句说明。
     */
    private fun toggleSelectionMode() {
        val mv = mapView ?: return
        val next = !mv.selectionMode
        mv.selectionMode = next
        if (next) {
            setStatus(activity.getString(R.string.map_selection_entered))
        } else {
            mv.clearSelection()
            setStatus(activity.getString(R.string.map_selection_exited))
        }
        updateSelectionUi()
    }

    /**
     * 抽屉里的选区操作（2026-12-17 从弹窗里抽出来）。
     *
     * 用户原话：「我的想法是抽屉应该是图片第一种的那样，这种的，
     * 而不是说还是接着弹窗的样式，当我点击这个功能后才是弹窗」。
     *
     * 原来这五个操作都塞在 AlertDialog 列表里 —— 抽屉里点一下
     * 「选区操作」，再弹一个框，再在框里点。现在是三个 button
     * 直接铺在抽屉里：点就是点，不再有中间那一层。
     *
     * 「设置群系」是唯一还会弹窗的 —— 它要选具体哪个群系，
     * 那个选择器本身就是一个界面。
     */
    private fun doSelectionInvert() {
        val mv = mapView ?: return
        val act = activity
        if (mv.selectedChunkCount() == 0) {
            setStatus(act.getString(R.string.map_selection_none))
            return
        }
        if (mv.invertSelectionInViewport()) {
            updateSelectionUi()
        } else {
            setStatus(act.getString(R.string.map_selection_too_large))
        }
    }

    private fun doSelectionFit() {
        val mv = mapView ?: return
        val b = mv.selectionBounds()
        if (b == null) {
            setStatus(activity.getString(R.string.map_selection_none))
            return
        }
        mv.fitBlockRange(
            b[0] * 16, b[2] * 16 + 15,
            b[1] * 16, b[3] * 16 + 15,
        )
        refreshAxisLabels()
    }

    private fun doSelectionCopy() {
        val mv = mapView ?: return
        val act = activity
        val list = mv.selectedChunksSnapshot()
        if (list.isEmpty()) {
            setStatus(act.getString(R.string.map_selection_none))
            return
        }
        /*
         * 导出成 `cx cz` 一行一个。
         * 用纯文本而不是 JSON：用户的下一步多半是粘进聊天框 / 笔记 /
         * 自己写的小脚本，纯文本最好处理。
         */
        val text = list.joinToString("\n") { "${it.first} ${it.second}" }
        copyText(text)
        setStatus(act.getString(R.string.map_selection_copied, list.size))
    }

    private fun doSelectionClear() {
        mapView?.clearSelection()
        updateSelectionUi()
    }

    private fun doSelectionBiome() {
        val mv = mapView ?: return
        val act = activity
        if (mv.selectedChunkCount() == 0) {
            setStatus(act.getString(R.string.map_selection_none))
            return
        }
        /*
         * 用 Bedrock 原始 id 写回 —— 不做 Java/Bedrock 转换。
         * 归档里存的就是 Bedrock id，拿 Java id 写会写成别的群系。
         */
        BedrockBiomePickerDialog.show(act) { entry ->
            confirmSetBiome(mv, entry)
        }
    }

    /** openWorld 后台准备好的东西（2026-12-17）。 */
    private class Prepared(
        val anchor: Pair<Int, Int>,
        val tiles: SaveTiles,
        val seed: TileSource?,
        val mask: yhjmew.nibnya.map.BiomeMask?,
    )

    /**
     * 选区操作面板（2026-12-17，第二轮）。
     *
     * ## 为什么需要
     * 上一轮只做到了「能选」—— 选完以后什么都没法做，用户只能
     * 退出重来。面板把「选完之后能干什么」补齐：
     *
     * ```
     * 清空选区      选错了重来
     * 反选         当前视口里没选的选上（做补集）
     * 适配到选区   把视口缩到刚好包住选区
     * 复制区块列表 导出成文本，方便粘到别处
     * ```
     *
     * ## 为什么不做成底部常驻条
     * 选完通常就看一眼、操作一次 —— 常驻会长期占掉屏幕下方
     * 那条本来就紧张的位置。放进 ⋮ 菜单，需要时才出现。
     */
    /**
     * 选区操作菜单（长按 chip 时弹出，2026-12-18）。
     *
     * ## 现在只有一个入口
     * ```
     * 单击 chip → 开关多选模式
     * 长按 chip → 这里（菜单）
     * ```
     * 抽屉里另外铺了一组直接可点的操作按钮 —— 两处最终都调
     * [doSelectionInvert] 等同一个实现，不会出现行为不一致。
     *
     * 用户原话：「单击正常关闭，正常打开。长按那么就打开对应的菜单，
     * 如果在未打开的状态下是不能使用」—— 未进多选时长按不给菜单，
     * 在 chip 的 longClick 里已经拦住了。
     *
     * ⚠️ 没选中任何区块时不要弹空菜单 —— 给一段"怎么选"的说明，
     * 让用户知道该去地图上点或拖。
     */
    private fun showSelectionPanel() {
        val mv = mapView ?: return
        val n = mv.selectedChunkCount()
        val act = activity

        if (n == 0) {
            FontAlertDialog.DlgBuilder(act)
                .setTitle(act.getString(R.string.map_selection_panel_title))
                .setMessage(act.getString(R.string.map_selection_empty_hint))
                .setPositiveButton(act.getString(R.string.map_selection_start), null)
                .setNegativeButton(act.getString(R.string.btn_cancel), null)
                .show()
            return
        }

        val actions = ArrayList<Pair<String, () -> Unit>>(6)

        actions += act.getString(R.string.map_selection_invert) to { doSelectionInvert() }
        actions += act.getString(R.string.map_selection_fit) to { doSelectionFit() }
        actions += act.getString(R.string.map_selection_copy_list) to { doSelectionCopy() }
        actions += act.getString(R.string.map_more_set_biome) to { doSelectionBiome() }
        actions += act.getString(R.string.map_selection_delete_biome_chunks, n) to {
            confirmDeleteChunks(mv.selectedChunksSnapshot())
        }
        actions += act.getString(R.string.map_selection_clear) to { doSelectionClear() }

        /*
         * 退出多选（2026-12-18）。
         *
         * 现在单击 chip 就是开关，这条其实和点 chip 等价 —— 但留着
         * 方便：用户在菜单里做完一次操作后往往想「退出」，
         * 不必再去找 chip。
         */
        actions += act.getString(R.string.map_selection_exit_mode) to {
            if (mv.selectionMode) {
                mapView?.selectionMode = false
                mv.clearSelection()
                setStatus(act.getString(R.string.map_selection_exited))
                updateSelectionUi()
            }
        }

        FontAlertDialog.DlgBuilder(act)
            .setTitle(act.getString(R.string.map_selection_panel_title_count, n))
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 确认后把选区内的区块群系改成 [entry]（2026-12-17）。
     *
     * ## 为什么还要一次确认
     * 这是**改存档**的操作，会覆盖选中区块所有高度的群系。
     * 群系选择器点一下就关，如果直接写，误点没有回头路
     * （虽然有备份，但用户要自己去找）。
     */
    private fun confirmSetBiome(mv: MapView, entry: BedrockBiomes.Entry) {
        val act = activity
        val n = mv.selectedChunkCount()
        val s = session ?: return

        FontAlertDialog.DlgBuilder(act)
            .setTitle(act.getString(R.string.map_more_set_biome))
            .setMessage(
                act.getString(R.string.biome_pick_bedrock_hint) + "\n\n" +
                    "${entry.name} (${entry.id}) × ${act.getString(
                        R.string.map_selection_panel_title_count, n
                    )}"
            )
            .setPositiveButton(act.getString(R.string.biome_pick_bedrock_confirm, n)) { _, _ ->
                val chunks = mv.selectedChunksSnapshot()
                setStatus(act.getString(R.string.map_biome_write_running))
                vm.setChunksBiome(
                    context = act,
                    folder = s.worldFolder,
                    chunks = chunks,
                    biomeId = entry.id,
                    dim = currentDim,
                    sourceDbPath = s.workDir.absolutePath,
                    overwriteLoaded = MapSettings.overwriteLoadedChunks(act),
                ) { ok, changed, skipped ->
                    if (ok) {
                        setStatus(
                            if (skipped > 0) act.getString(
                                R.string.toast_set_biome_ok_skipped, changed, skipped
                            )
                            else act.getString(R.string.toast_set_biome_ok, changed)
                        )
                        /*
                         * 应用完清空选区（2026-12-17）。
                         *
                         * 用户原话：「我希望应用完之后不会在记住上一步
                         * 用户所选择的区域，如果用户要记住的话，那么得
                         * 弄一个开关给他」。
                         *
                         * 开关在「设置 → 地图」里（rememberSelection），
                         * 默认关 —— 即默认操作完就清空。
                         *
                         * 注意：这里只清选区、不动多选模式。用户可能还要
                         * 继续框同一片区域做别的操作，模式留着更顺手。
                         */
                        if (!MapSettings.rememberSelection(act)) {
                            mv.clearSelection()
                            updateSelectionUi()
                        }
                        /*
                         * 清掉群系遮罩缓存并重绘 —— 不能调 openWorld()。
                         * （见 refreshBiomeAfterWrite 的说明）
                         */
                        refreshBiomeAfterWrite()
                    } else {
                        setStatus(act.getString(R.string.toast_set_biome_failed))
                    }
                }
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 群系写回后刷新（2026-12-17）。
     *
     * 写的是原存档，但地图会话读的是自己的工作副本。所以两件事：
     *   ① 让会话的 BiomeMask 丢掉缓存的旧群系
     *   ② 重绘当前视口
     *
     * 如果工作副本没同步到新数据，重绘出来的还是旧群系 ——
     * 这里用清缓存 + 触发一次重建来处理；真正读到新值要等
     * 工作副本与存档同步之后。
     */
    private fun refreshBiomeAfterWrite() {
        activity.lifecycleScope.launch {
            /*
             * 工作副本是只读的拷贝，写回原存档不会自动反映到它上面。
             * 重新打开一次会话会让它重新复制 —— 但只重开群系这一块的话，
             * 下面的 openWorld() 会因为 session 非空而短路，所以这里
             * 直接丢掉会话再重开。
             *
             * 先用 dropSession() 清空，再 openWorld()。
             * （dropSession 里会清 pending 与遮罩状态，重开会重新挂上）
             */
            dropSessionAndWait()
            openWorld()
        }
    }

    /**
     * 选区变化时刷新界面（2026-12-17）。
     *
     * 选了几个区块只体现在绘制上不够 —— 用户需要知道「我选了多少」，
     * 以及「现在怎么退出」。所以状态栏常驻一条提示。
     */
    private fun updateSelectionUi() {
        val mv = mapView ?: return
        val n = mv.selectedChunkCount()

        /*
         * chip 高亮跟着选区状态走（2026-12-17）。
         * 只在 applyChips() 里画一次不够 —— 进/出多选、选了几个，
         * chip 颜色都要立刻变。
         */
        applyChips()

        /*
         * 抽屉里的选区行（2026-12-18 改回一行）。
         *
         * 多选模式或已有选区时出现 —— 有选区就该能看到数量与入口，
         * 原话：「已选 1 个区块」+「选区操作」。
         */
        val showRow = mv.selectionMode || n > 0
        rowSelection?.visibility =
            if (showRow) android.view.View.VISIBLE else android.view.View.GONE
        if (showRow) {
            tvDrawerSelection?.text = if (n > 0) {
                activity.getString(R.string.map_selection_count, n)
            } else {
                activity.getString(R.string.map_selection_none)
            }
        }

        if (!mv.selectionMode) {
            // 不在多选模式但仍有选区（rememberSelection 开着）也要有个提示
            if (n > 0) setStatus(activity.getString(R.string.map_selection_count, n))
            return
        }
        if (n > 0) {
            setStatus(activity.getString(R.string.map_selection_count, n))
        } else {
            setStatus(activity.getString(R.string.map_selection_entered))
        }
    }

    private fun showRadiusMenu() {
        // 第一项是自动，其余是固定半径（区块）
        val presets = intArrayOf(8, 16, 32, 64, 128)
        val labels = ArrayList<String>(presets.size + 2)
        labels.add(activity.getString(R.string.map_radius_auto))

        val values = ArrayList<Int?>(presets.size + 1)
        values.add(null)
        presets.forEach {
            labels.add(activity.getString(R.string.map_radius_fmt, it))
            values.add(it)
        }
        labels.add(activity.getString(R.string.map_radius_custom))
        values.add(null)   // 占位，单独处理

        val cur = preloadRadius
        val checked = if (cur == null) 0
        else presets.indexOf(cur).let { if (it < 0) 0 else it + 1 }

        val items = labels.toTypedArray()
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.map_radius_title))
            .setSingleChoiceItems(items, checked) { dialog, which ->
                dialog.dismiss()
                if (which == items.size - 1) {
                    askCustomRadius()
                } else {
                    preloadRadius = values[which]
                    updateRadiusLabel()
                    schedulePreload()
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 自定义半径：弹输入框。 */
    private fun askCustomRadius() {
        val edit = android.widget.EditText(activity).apply {
            hint = activity.getString(R.string.map_radius_custom_hint)
            setText((preloadRadius ?: PRELOAD_DEFAULT).toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setPadding(48, 32, 48, 32)
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.map_radius_custom_title))
            .setView(edit)
            .setPositiveButton(activity.getString(R.string.btn_confirm)) { _, _ ->
                val v = edit.text.toString().toIntOrNull()
                if (v == null || v <= 0) {
                    toast(activity.getString(R.string.map_radius_custom_invalid))
                    return@setPositiveButton
                }
                preloadRadius = v.coerceAtMost(PRELOAD_MAX)
                updateRadiusLabel()
                schedulePreload()
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    private fun updateRadiusLabel() {
        val r = preloadRadius
        tvRadius?.text = if (r == null) {
            activity.getString(R.string.map_radius_auto)
        } else {
            activity.getString(R.string.map_radius_fmt, r)
        }
    }

    private fun updateWorldLabel() {
        val f = folder
        if (f == null) {
            val seed = previewSeed
            if (seed != null) {
                tvWorld?.text = activity.getString(R.string.map_seed_preview_label, seed)
            } else {
                tvWorld?.text = activity.getString(R.string.map_no_world)
            }
        } else {
            val name = vm.worldList.value.firstOrNull { it.folderName == f }?.displayName ?: f
            tvWorld?.text = name
        }
    }

    // ── 种子预览（2027-01-02）──

    /**
     * 不打开存档，直接用种子生成群系/结构预览。
     *
     * 用户提议：「像 seedmap 那样不用选择存档，只需要输入种子就可以
     * 预览群系还有结构」。
     *
     * @param seed 世界种子（Long）
     * @param dim  维度（MapSettings.DIM_*：0 主世界 / 1 下界 / 2 末地）
     * @param keepDimension true = 这是切维度调用，不再把 currentDim 改回 0
     */
    /** 顶栏标题菜单（选择存档 / 输入种子预览）。 */
    private fun showWorldTitleMenu() {
        val act = activity
        /*
         * 已经选过存档时，第一项显示存档名而不是「点击选择存档」
         * （用户：在种子预览点左上角标题，应该显示我选择的存档名称）。
         * 点它：在预览里直接切回该存档；否则走选档流程。
         */
        val f = folder
        val saveName = if (f != null) {
            vm.worldList.value.firstOrNull { it.folderName == f }?.displayName ?: f
        } else null
        val first = saveName ?: act.getString(R.string.map_empty_pick_world)
        val items = arrayOf(
            first,
            act.getString(R.string.map_seed_menu),
            act.getString(R.string.map_seed_history_menu),
        )
        FontAlertDialog.DlgBuilder(act)
            .setTitle(act.getString(R.string.map_world_title_menu))
            .setItems(items) { _, which ->
                if (which == 0) {
                    if (previewSeed != null) {
                        exitSeedPreview()
                        if (f != null && session == null) {
                            openWorld()
                        } else if (f == null) {
                            pickWorld()
                        }
                    } else {
                        pickWorld()
                    }
                } else if (which == 1) {
                    showSeedInputDialog()
                } else {
                    showSeedHistoryDialog()
                }
            }
            .setNegativeButton(act.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 随机任意世界种子（2027-01-02）：种子是任意 64 位有符号整数。 */
    private fun randomSeed(): Long =
        java.security.SecureRandom().nextLong()

    /**
     * 种子历史弹窗（2027-01-03）。
     *
     * 每行：完整种子（等宽字体，长按可复制）、来源（随机/手动）、时间，
     * 右侧「复制」；点整行直接用该种子进入预览。顶部 neutral「清空」
     * 二次确认。列表按最近使用排序，上限由设置里的种子历史保留条数决定。
     */
    private fun showSeedHistoryDialog() {
        val act = activity
        val density = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val list = MapSettings.seedHistory(act)
        val root = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(4))
        }
        if (list.isEmpty()) {
            root.addView(TextView(act).apply {
                text = act.getString(R.string.map_seed_history_empty)
                textSize = 13f
                alpha = 0.7f
                setPadding(0, dp(8), 0, dp(8))
            })
        } else {
            val scroll = android.widget.ScrollView(act).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(320),
                )
            }
            val inner = android.widget.LinearLayout(act).apply {
                orientation = android.widget.LinearLayout.VERTICAL
            }
            val df = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            for (e in list) {
                val row = android.widget.LinearLayout(act).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                    isClickable = true
                    setOnClickListener {
                        startSeedPreview(e.seed, MapSettings.DIM_OVERWORLD, manual = e.manual)
                        seedHistoryDialog?.dismiss()
                    }
                }
                val col = android.widget.LinearLayout(act).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                    )
                }
                col.addView(TextView(act).apply {
                    text = e.seed.toString()
                    textSize = 14f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextIsSelectable(true)
                    setOnLongClickListener {
                        copyText(e.seed.toString())
                        setStatus(act.getString(R.string.map_seed_history_copied, e.seed))
                        true
                    }
                })
                col.addView(TextView(act).apply {
                    text = act.getString(
                        if (e.manual) R.string.map_seed_history_manual
                        else R.string.map_seed_history_random
                    ) + " · " + df.format(java.util.Date(e.time))
                    textSize = 11f
                    alpha = 0.65f
                })
                row.addView(col)
                row.addView(TextView(act).apply {
                    text = act.getString(R.string.map_seed_history_copy)
                    textSize = 12f
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    isClickable = true
                    setOnClickListener {
                        copyText(e.seed.toString())
                        setStatus(act.getString(R.string.map_seed_history_copied, e.seed))
                    }
                })
                inner.addView(row)
            }
            scroll.addView(inner)
            root.addView(scroll)
        }
        seedHistoryDialog = FontAlertDialog.DlgBuilder(act)
            .setTitle(R.string.map_seed_history_title)
            .setView(root)
            .setNeutralButton(R.string.map_seed_history_clear, null)
            .setNegativeButton(R.string.btn_cancel, null)
            .create()
        seedHistoryDialog?.setOnShowListener { dlg ->
            (dlg as android.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_NEUTRAL)
                ?.setOnClickListener {
                    FontAlertDialog.DlgBuilder(act)
                        .setTitle(R.string.map_seed_history_title)
                        .setMessage(R.string.map_seed_history_clear_confirm)
                        .setPositiveButton(R.string.map_seed_history_clear) { _, _ ->
                            MapSettings.clearSeedHistory(act)
                            dlg.dismiss()
                            setStatus(act.getString(R.string.map_seed_history_clear_done))
                        }
                        .setNegativeButton(R.string.btn_cancel, null)
                        .show()
                }
        }
        seedHistoryDialog?.show()
    }

    private var seedHistoryDialog: android.app.AlertDialog? = null

    /** 输入/更换种子（从标题菜单进入，不必回到空态）。 */
    private fun showSeedInputDialog() {
        val act = activity
        val density = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val et = android.widget.EditText(act).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setSingleLine(true)
            hint = act.getString(R.string.map_seed_hint)
            setText(previewSeed?.toString() ?: "")
            textSize = 14f
        }
        val wrap = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(et)
        }
        val dlg = FontAlertDialog.DlgBuilder(act)
            .setTitle(R.string.map_seed_dialog_title)
            .setView(wrap)
            .setPositiveButton(R.string.map_seed_preview_btn) { _, _ ->
                val seed = et.text.toString().trim().toLongOrNull()
                if (seed == null) {
                    android.widget.Toast.makeText(
                        act, R.string.map_seed_invalid, android.widget.Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                startSeedPreview(seed, MapSettings.DIM_OVERWORLD)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .setNeutralButton(R.string.map_seed_random_btn, null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                val seed = randomSeed()
                et.setText(seed.toString())
                startSeedPreview(seed, MapSettings.DIM_OVERWORLD, manual = false)
                dlg.dismiss()
            }
        }
        dlg.show()
    }

    /**
     * 图层 chip 按两列重排（2027-01-02）。
     *
     * 之前用 GridLayout 2 列，但 GridLayout 里 GONE 的子项仍然占格子 ——
     * 种子预览隐藏了 4 个 chip 后留下空洞（用户：「图层不对吧？」）。
     * 这里改成只把 VISIBLE 的 chip 两两成行；隐藏的 chip 放回容器末尾
     * 保持 GONE（不占高度，findViewById 也还能找到）。
     */
    private fun reflowLayerChips() {
        val box = activity.findViewById<android.widget.LinearLayout?>(
            R.id.layout_drawer_layers
        ) ?: return
        val chips = ArrayList<TextView>(layerChipOrder.size)
        for (id in layerChipOrder) {
            val v = activity.findViewById<TextView?>(id)
            if (v != null) chips.add(v)
        }
        /*
         * 列数：种子预览用两列田字格；正常存档恢复成之前的
         * 一行四个（用户：「怎么影响到了选择存档后图层的按钮排序
         * 不是之前那样」—— 两列只用于预览里只剩 4 个 chip 的时候）。
         */
        val cols = if (previewSeed != null) 2 else 4
        val sig = cols.toString() + ":" + chips.joinToString(",") {
            if (it.visibility == android.view.View.VISIBLE) "1" else "0"
        }
        if (sig == layerChipsSig) return
        layerChipsSig = sig
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val visible = chips.filter { it.visibility == android.view.View.VISIBLE }
        val hidden = chips.filter { it.visibility != android.view.View.VISIBLE }
        box.removeAllViews()
        var i = 0
        while (i < visible.size) {
            val row = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            }
            val pair = ArrayList<TextView>(cols)
            for (k in 0 until cols) {
                val c = visible.getOrNull(i + k) ?: break
                pair.add(c)
            }
            pair.forEachIndexed { idx, chip ->
                (chip.parent as? android.view.ViewGroup)?.removeView(chip)
                chip.layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, dp(28), 1f,
                ).apply {
                    if (idx < pair.size - 1) marginEnd = dp(6)
                }
                row.addView(chip)
            }
            box.addView(row)
            i += cols
        }
        // 隐藏的 chip 以 GONE 留在容器末尾（不占高度，保持可 findViewById）
        hidden.forEach { chip ->
            (chip.parent as? android.view.ViewGroup)?.removeView(chip)
            chip.visibility = android.view.View.GONE
            box.addView(chip)
        }
    }

    /**
     * 种子预览模式下的界面精简（2027-01-02）。
     * 用户：「在预览下把一些控件可以隐藏的就隐藏，还有移动玩家这个也
     * 可以隐藏起来，然后默认启用结构」。
     */
    private fun setPreviewUi(on: Boolean) {
        val vis = if (on) android.view.View.GONE else android.view.View.VISIBLE
        listOf(
            R.id.row_drawer_player,
            R.id.row_drawer_axes,
            R.id.tv_drawer_pending_inline,
            R.id.chip_drawer_selection,
            R.id.chip_drawer_player,
            R.id.chip_drawer_entities,
            R.id.chip_drawer_boundary,
            R.id.row_drawer_selection,
        ).forEach { id ->
            activity.findViewById<android.view.View?>(id)?.visibility = vis
        }
        // 网格（chip + 顶栏图标）、群系、史莱姆在预览里保留可用（2027-01-02 用户要求）
        btnLocate?.visibility = vis
        btnFit?.visibility = vis
        if (on) {
            btnMapUndo?.visibility = android.view.View.GONE
            btnMapRedo?.visibility = android.view.View.GONE
        } else {
            val showUndo = folder != null
            btnMapUndo?.visibility = if (showUndo) android.view.View.VISIBLE else android.view.View.GONE
            btnMapRedo?.visibility = if (showUndo) android.view.View.VISIBLE else android.view.View.GONE
        }
        // chip 显隐变了，按可见项重新排两列
        reflowLayerChips()
    }

    /** 退出种子预览，回到空态（可选存档或输入另一个种子）。 */
    private fun exitSeedPreview() {
        previewSeed = null
        previewSource?.shutdown()
        previewSource = null
        previewMask = null
        mapView?.setTileSource(null)
        mapView?.setBaseSource(null)
        mapView?.setBiomeMask(null)
        mapView?.worldSeed = null
        mapView?.clearStructureCacheNow()
        mapView?.clearStructureBiomeCache()
        mapView?.setEntities(emptyList())
        mapView?.setPlayerPosition(null, null)
        mapView?.setGesturesEnabled(false)
        mapView?.resetViewport()
        currentDim = MapSettings.DIM_OVERWORLD
        updateDimLabel()
        updateWorldLabel()
        showEmptyOverlay(true)
        setPreviewUi(false)
        // 空态期间不显示撤销/重做（等真正打开存档时再显示）
        btnMapUndo?.visibility = android.view.View.GONE
        btnMapRedo?.visibility = android.view.View.GONE
        // 恢复存档自己的图层状态（与预览隔离）
        restoreLayerSnapshotFromPreview()
        mapView?.showChunkGrid = gridOn
        mapView?.showGridLabels = labelsOn
        mapView?.showPlayerMarker = playerOn
        mapView?.showEntities = entitiesOn
        mapView?.showBiomes = biomesOn
        mapView?.showSlime = slimeOn && currentDim == 0
        applyGrid()
        applyChips()
        updateSelectionUi()
    }

    /** 进入预览前保存存档的图层状态（只在第一次进预览时存）。 */
    private fun saveLayerSnapshotForPreview() {
        if (previewSavedLayers != null) return
        previewSavedLayers = LayerSnapshot(
            gridOn = gridOn,
            labelsOn = labelsOn,
            playerOn = playerOn,
            entitiesOn = entitiesOn,
            biomesOn = biomesOn,
            slimeOn = slimeOn,
            structuresOn = structuresOn,
            biomeFilter = biomeFilter,
            biomeFilterExclude = biomeFilterExclude,
            entityFilter = entityFilter,
            entityFilterExclude = entityFilterExclude,
            structureFilterByDim = HashMap(structureFilterByDim),
            structureFilterExcludeByDim = HashMap(structureFilterExcludeByDim),
            structureFilterTouchedByDim = HashMap(structureFilterTouchedByDim),
        )
    }

    /** 退出预览时恢复存档的图层状态。 */
    private fun restoreLayerSnapshotFromPreview() {
        val snap = previewSavedLayers ?: return
        previewSavedLayers = null
        gridOn = snap.gridOn
        labelsOn = snap.labelsOn
        playerOn = snap.playerOn
        entitiesOn = snap.entitiesOn
        biomesOn = snap.biomesOn
        slimeOn = snap.slimeOn
        structuresOn = snap.structuresOn
        biomeFilter = snap.biomeFilter
        biomeFilterExclude = snap.biomeFilterExclude
        entityFilter = snap.entityFilter
        entityFilterExclude = snap.entityFilterExclude
        structureFilterByDim.clear()
        structureFilterByDim.putAll(snap.structureFilterByDim)
        structureFilterExcludeByDim.clear()
        structureFilterExcludeByDim.putAll(snap.structureFilterExcludeByDim)
        structureFilterTouchedByDim.clear()
        structureFilterTouchedByDim.putAll(snap.structureFilterTouchedByDim)
    }

    /** 预览自己的图层默认值（独立于存档）。 */
    private fun applyPreviewLayerDefaults() {
        gridOn = false
        labelsOn = false
        playerOn = false
        entitiesOn = false
        biomesOn = false
        slimeOn = false
        structuresOn = true
        biomeFilter = emptySet()
        biomeFilterExclude = false
        entityFilter = emptySet()
        entityFilterExclude = false
        structureFilterByDim.clear()
        structureFilterExcludeByDim.clear()
        structureFilterTouchedByDim.clear()
        mapView?.showChunkGrid = false
        mapView?.showGridLabels = false
        mapView?.showPlayerMarker = false
        mapView?.showEntities = false
        mapView?.showBiomes = false
        mapView?.showSlime = false
        applyGrid()
        applyChips()
    }

    private fun startSeedPreview(
        seed: Long,
        dim: Int = MapSettings.DIM_OVERWORLD,
        keepDimension: Boolean = false,
        manual: Boolean = true,
        recordHistory: Boolean = true,
    ) {
        if (!SeedTerrainSource.available) {
            android.widget.Toast.makeText(
                activity, R.string.map_seed_unavailable, android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (!keepDimension && recordHistory) {
            runCatching { MapSettings.addSeedHistory(activity, seed, manual) }
        }
        loadJob?.cancel()
        showEmptyOverlay(false)
        /*
         * 预览模式的界面精简（2027-01-02 二次修）：
         * 上一轮只把 setPreviewUi 定义和菜单加进去了，startSeedPreview
         * 里漏了调用 —— 所以用户看到「有的控件藏了跟没藏一样」。
         * 必须在 showEmptyOverlay(false) 之后调，否则会被它改回 VISIBLE。
         */
        setPreviewUi(true)
        mapView?.setGesturesEnabled(true)
        setStatus(activity.getString(R.string.map_seed_preview_loading))
        activity.lifecycleScope.launch {
            try {
                if (!keepDimension) {
                    currentDim = dim
                    updateDimLabel()
                }
                // 从真实存档进入预览时丢弃旧会话：预览不写盘
                if (session != null) {
                    dropSessionAndWait()
                }
                loadedFolder = null
                previewSource?.shutdown()
                previewSource = null
                if (previewSeed == null) {
                    // 第一次进入预览：存下存档的图层状态，再切成预览自己的默认值
                    saveLayerSnapshotForPreview()
                    applyPreviewLayerDefaults()
                    setPreviewUi(true)
                }
                previewSeed = seed
                val src = SeedTerrainSource(seed, 0, currentDim)
                previewSource = src
                /* 群系高亮在预览也支持：BiomeMask 可只靠 seedSource
                 * 推演（db=null），所以「群系」chip 能正常用。 */
                val pm = BiomeMask(null).apply {
                    seedSource = src
                    this.dim = currentDim
                    this.alpha = biomeMaskAlpha
                }
                previewMask = pm
                mapView?.setTileSource(src)
                mapView?.setBaseSource(null)
                mapView?.setChunkMask(null)
                mapView?.setBoundaryVisible(false, false)
                mapView?.setBiomeMask(pm)
                mapView?.setBiomeMaskAlpha(biomeMaskAlpha)
                mapView?.setBiomeFilter(biomeFilter, biomeFilterExclude)
                mapView?.setEntityFilter(entityFilter, entityFilterExclude)
                mapView?.setEntities(emptyList())
                mapView?.setPlayerPosition(null, null)
                mapView?.clearVisited()
                mapView?.clearSlimeCache()
                mapView?.clearStructureBiomeCache()
                mapView?.worldSeed = seed
                mapView?.structureDim = currentDim
                mapView?.structureVer = effectiveStructureVer()
                // 预览默认开启结构（2027-01-02 用户要求）
                structuresOn = true
                mapView?.setStructureFilter(effectiveStructureFilter(), structureFilterExclude)
                mapView?.clearStructureCacheNow()
                mapView?.showStructures = true
                /*
                 * 网格保留可用（用户后续：「网格 群系 史莱姆 这三个可以在
                 * 种子预览下也能用」）—— 不再强制关闭/隐藏。
                 */
                mapView?.showSlime = slimeOn && currentDim == 0
                val spawn = src.spawnPoint()
                if (spawn != null && currentDim == 0) {
                    mapView?.centerOn(spawn.first, spawn.second)
                } else {
                    mapView?.centerOn(0, 0)
                }
                tvWorld?.text = activity.getString(R.string.map_seed_preview_label, seed)
                applyChips()
                syncPlayerMarker()
                updateDirtyUi()
                refreshAxisLabels()
                // previewSeed 此时才确定 → 触发两列田字格重排
                reflowLayerChips()
                setStatus(activity.getString(R.string.map_seed_preview_status))
            } catch (e: Throwable) {
                AppLogger.warn("MapPage", "种子预览失败：${e.message}")
                setStatus(activity.getString(R.string.map_seed_invalid))
            }
        }
    }

    // ── 打开世界 ──

    /**
     * 打开世界并接上瓦片。
     *
     * 这里只做「开库 + 定位 + 挂数据 source」，
     * **不画任何东西** —— 画由 MapView 按视野自己发起。
     */
    private fun openWorld() {
        val f = folder ?: run {
            /*
             * 不调用 setStatus（2026-12-01 修）。
             *
             * 空态覆盖层本身已经写着「点击选择存档 / 选好后会直接打开
             * 这个存档的地图」，再冒一个「请先在主页打开一个世界」的
             * 气泡是自相矛盾的 —— 用户看到的是一屏两套说法，
             * 而上面那句还暗示要回主页，实际根本不需要。
             *
             * 这个分支只会出现在「没有任何存档被选中」的时候，
             * 此时覆盖层一定已经显示，不需要额外提示。
             */
            return
        }

        // 选到真实存档：退出种子预览（2027-01-02）
        val wasPreview = previewSeed != null
        previewSeed = null
        previewSource = null
        if (wasPreview) {
            setPreviewUi(false)
            // 恢复进入预览前的存档图层状态（若还没恢复）
            restoreLayerSnapshotFromPreview()
            mapView?.showChunkGrid = gridOn
            mapView?.showGridLabels = labelsOn
            mapView?.showPlayerMarker = playerOn
            mapView?.showEntities = entitiesOn
            mapView?.showBiomes = biomesOn
            mapView?.showSlime = slimeOn && currentDim == 0
            applyGrid()
            applyChips()
        }

        if (resetDimOnOpen) {
            resetDimOnOpen = false
            if (currentDim != MapSettings.DIM_OVERWORLD) {
                currentDim = MapSettings.DIM_OVERWORLD
                updateDimLabel()
            }
        }

        loadJob?.cancel()
        loadJob = activity.lifecycleScope.launch {
            try {
                setStatus(activity.getString(R.string.map_status_preparing))
                AppLogger.info("MapPage", "打开世界 $f 的地图")

                /*
                 * ⚠️ open() 必须在 IO 线程。
                 *
                 * 它内部要复制整个 db 目录，Android/data 下走 Shizuku 时
                 * 还要等一次远程进程退出。lifecycleScope.launch 默认是主线程，
                 * 日志里实测阻塞 2016ms → 直接 ANR（用户 2026-11-28 提供）。
                 */
                val s = session ?: withContext(Dispatchers.IO) {
                    MapSession.open(activity, vm, f)
                }.also { session = it }

                /*
                 * ⚠️ 这三件事都必须离开主线程，否则首帧卡住 → ANR：
                 *   · anchorChunk  → 全库扫一遍求包围盒（可能是几十万键）
                 *   · createTiles  → 打开 LevelDB + 解析两个配色 JSON
                 *   · hasChunkData → 又一次全库扫描
                 * 之前只把 anchorChunk 放进了 IO，另外两个漏了。
                 */
                val prepared = withContext(Dispatchers.IO) {
                    /*
                     * 群系遮罩也在这里建好（2026-12-17 修）。
                     *
                     * 它原来在下面的 withContext(Dispatchers.Main) 里调
                     * s.biomeMask() —— 首次会打开 LevelDB，直接卡主线程。
                     * 和 tiles / anchor 一样，凡是会碰数据库的都要留在 IO。
                     */
                    val biomeMask = runCatching { s.biomeMask(currentDim) }.getOrNull()

                    // 种子层：先建出来（读 level.dat），失败就算了，不影响存档层
                    val seedSrc = runCatching { s.createSeedSource(activity) }.getOrNull()
                    /*
                     * 维度必须在建瓦片**之前**设好：
                     *   · SaveTiles 的 key 里带 dimension，先建后设会缓存一堆主世界的图
                     *   · 种子层同理，setDimension 会 bumpGeneration 作废旧瓦片
                     */
                    val tiles = s.createTiles(activity)
                    s.setDimension(currentDim)

                    /*
                     * 读一次玩家位置（U5-1，2026-12-08）。
                     *
                     * 放在 IO 里：要解析一次 NBT，虽然只有几 KB，
                     * 但地图页首帧绝不能等这个。
                     */
                    s.refreshPlayerPos()

                    val anchor = s.anchorChunk(currentDim, MapSettings.anchorMode(activity))
                        // 这个维度一个区块都没有时，用种子层的出生点兜底 ——
                        // 否则切到下界/末地会直接「没有数据」
                        ?: seedSrc?.spawnPoint()?.let {
                            Pair(floorDiv(it.first, 16), floorDiv(it.second, 16))
                        }
                    if (anchor == null) null
                    else Prepared(anchor, tiles, seedSrc, biomeMask)
                }
                if (prepared == null) {
                    setStatus(activity.getString(R.string.map_status_no_data))
                    // 这个维度没有任何数据：把空态层放回来，用户能换一个存档
                    showEmptyOverlay(true)
                    // 空态层本身可点，但万一用户先划一下也不该卡死手势
                    mapView?.setGesturesEnabled(true)
                    return@launch
                }
                val anchor = prepared.anchor
                val tiles = prepared.tiles
                val seedSrc = prepared.seed
                val prebuiltMask = prepared.mask

                withContext(Dispatchers.Main) {
                    // 底层先设，上层后设：MapView 每帧都是先画底层再画上层，
                    // 顺序反了会让已探索区域在第一帧闪一下群系色
                    mapView?.setBaseSource(seedSrc)
                    mapView?.setTileSource(tiles)
                    /*
                     * 描边：两条线各自独立开关。
                     *
                     *   · 粉色 hasChunk → isChunkPopulated（玩家真加载过）
                     *   · 青色 isKnown   → isChunkKnown（查过，含没加载的）
                     *
                     * mask 始终挂上，是否绘制由 MapView 的开关决定 ——
                     * 这样改设置后不必重开地图页，下一帧就生效。
                     */
                    mapView?.setChunkMask(object : MapView.ChunkMask {
                        /*
                         * 粉色（已加载）以**数据库真实存在的区块**为准。
                         *
                         * 以前用的是渲染采样集合：缩小时只有被采到的区块
                         * 会被记上，于是描边变成一堆孤立小方框，而且
                         * 缩放过后永久留着 —— 用户看到的就是「加载完了
                         * 线还在那里」。
                         *
                         * 扫描还没完成时（chunkKeys == null）退回旧行为，
                         * 扫完再 invalidate 覆盖成准确版本。
                         */
                        override fun hasChunk(cx: Int, cz: Int): Boolean {
                            val keys = chunkKeys
                                ?: return tiles.isChunkPopulated(cx, cz)
                            return java.util.Arrays.binarySearch(
                                keys, ChunkIndex.pack(cx, cz)
                            ) >= 0
                        }

                        override fun isKnown(cx: Int, cz: Int): Boolean =
                            tiles.isChunkKnown(cx, cz)
                    })
                    mapView?.setBoundaryVisible(
                        loaded = MapSettings.loadedBoundaryEnabled(activity),
                        visited = MapSettings.visitedBoundaryEnabled(activity),
                    )
                    // 居中到出生点。区块中心 +8 让落点在该区块正中间
                    mapView?.centerOn(anchor.first * 16 + 8, anchor.second * 16 + 8)
                                        applyStatusCorner()
                    showEmptyOverlay(false)

                    if (folder != null) {
                        btnMapUndo?.visibility = android.view.View.VISIBLE
                        btnMapRedo?.visibility = android.view.View.VISIBLE
                    }                    /*
                     * ⚠️ 必须在这里解锁手势。
                     *
                     * onShown() 在「没有世界」时会 setGesturesEnabled(false)，
                     * 而选完存档后走的是 openWorld()，不经过 onShown——
                     * 于是手势一直是禁用的，用户选完世界发现滑不动，
                     * 必须先切回主页再切回来才恢复（用户 2026-11-28 反馈）。
                     */
                    mapView?.setGesturesEnabled(true)
                    /*
                     * 遮罩已经在 prepared 的 IO 块里建好 —— 主线程只挂上去。
                     * 不能在这里调 biomeMask()：首次会打开 LevelDB，卡主线程。
                     */
                    mapView?.setBiomeMask(prebuiltMask)
                    mapView?.setBiomeFilter(biomeFilter, biomeFilterExclude)
                    mapView?.setEntityFilter(entityFilter, entityFilterExclude)
                    mapView?.setBiomeMaskAlpha(biomeMaskAlpha)
                    mapView?.clearVisited()
                    mapView?.clearSlimeCache()
                    mapView?.showSlime = slimeOn && currentDim == 0
                    /*
                     * 结构层要用种子（2026-12-23）。
                     * ⚠️ 这一处 openWorld 之前漏了 —— 只在 switchDimension 里设过，
                     *    于是「刚打开地图」时 worldSeed 一直是 null，
                     *    结构层提示「读不到世界种子」。
                     */
                    mapView?.clearStructureBiomeCache()
                    mapView?.worldSeed = s.seedSourceOrNull()?.worldSeed
                    mapView?.structureDim = currentDim
                    /*
                     * 版本档位（2026-12-23）。
                     * 用户：「可以把选择版本给添加进去，这样子就不会说
                     * 不能选择对应的种子版本而搜索到不对应的版本」。
                     * 自动档 = 读存档的 InventoryVersion；用户可在结构菜单里改。
                     */
                    structureVerAuto = StructureFinder.Version.fromVersionString(
                        s.worldVersionString()
                    )
                    mapView?.structureVer = effectiveStructureVer()
                    mapView?.showStructures = structuresOn
                    mapView?.setStructureFilter(effectiveStructureFilter(), structureFilterExclude)
                    syncPlayerMarker()
                    // 换了世界 → 之前那份「已定位」的状态不再成立
                    setLocateFound(false)
                    loadChunkKeys(s, currentDim)
                    loadEntities(s, currentDim)
                    loadedFolder = f
                    // 重生点行（在玩家坐标旁）要读刚打开的 session
                    updateDirtyUi()
                    setStatus(
                        activity.getString(
                            R.string.map_status_tiles_ready,
                            anchor.first,
                            anchor.second,
                        )
                    )
                    AppLogger.info("MapPage", "地图就绪 中心区块=${anchor.first},${anchor.second}")
                }
                schedulePreload()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.error("MapPage", "打开地图失败", e)
                setStatus(activity.getString(R.string.map_status_failed, e.message ?: "unknown"))
            }
        }
    }

    // ── 预加载 ──

    /**
     * 按 [preloadRadius] 预热出生点周围的瓦片。
     *
     * ## 为什么不用 `request` 一次性投
     * `SaveTiles` 只有 2 个线程。半径 128 区块 → 257×257 区块 → 
     * 按 4 方块/采样点算约 16×16 块瓦片 = 256 块。看起来不多，
     * 但每块要解析 32×32=1024 个区块，一次性排队会让**首屏**排在最后。
     *
     * 所以这里只做「标记 wanting」，真正的生成仍然由视图按视野触发；
     * 预取只在**视图已经画完当前屏**之后，空闲时补一点点。
     *
     * 实现上：以 0.5 秒一批、每批最多 [PRELOAD_BATCH] 块的速度，
     * 从中心向外一圈圈投递，页面切走或滑动就取消。
     */
    private fun schedulePreload() {
        preloadJob?.cancel()
        val radius = preloadRadius ?: return   // 自动 = 不预取
        val s = session ?: return
        val view = mapView ?: return

        preloadJob = activity.lifecycleScope.launch {
            try {
                // createTiles 是幂等的；这里再取一次是为了拿到现成实例，
                // 若已建立则不碰磁盘。仍未建立时才真去开库 —— 挪到 IO。
                val tiles = withContext(Dispatchers.IO) { s.createTiles(activity) }
                val scale = scaleForView(view.currentBpp)
                val cells = tiles.tileCells()
                val cellBlocks = tiles.blocksPerCell(scale)
                val tileBlocks = cells * cellBlocks

                // 出生点所在瓦片为中心，按半径算出需要哪些
                val centerTileX = floorDiv(view.centerBlockX, tileBlocks)
                val centerTileZ = floorDiv(view.centerBlockZ, tileBlocks)
                // 半径（区块）→ 半径（瓦片）
                val rTiles = (radius * 16) / tileBlocks + 1

                val batch = ArrayList<Pair<Int, Int>>()
                for (dz in -rTiles..rTiles) {
                    for (dx in -rTiles..rTiles) {
                        // 圆形，不是方块 —— 角落没必要预取
                        if (dx * dx + dz * dz > rTiles * rTiles) continue
                        batch.add(Pair(centerTileX + dx, centerTileZ + dz))
                    }
                }
                // 由内向外：按到中心的距离排序
                batch.sortBy { (it.first - centerTileX) * (it.first - centerTileX) + (it.second - centerTileZ) * (it.second - centerTileZ) }

                var sent = 0
                for ((tx, tz) in batch) {
                    if (!isActive) return@launch
                    if (!visible) return@launch
                    tiles.request(scale, tx, tz)
                    sent++
                    if (sent % PRELOAD_BATCH == 0) {
                        kotlinx.coroutines.delay(PRELOAD_INTERVAL_MS)
                    }
                }
                AppLogger.info("MapPage", "预加载完成 半径=${radius}区块 瓦片=$sent")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.warn("MapPage", "预加载中断: ${e.message}")
            }
        }
    }

    /**
     * 把 blocks-per-pixel 说成人话。
     *
     * `1.6` 这种数字对用户没意义，换算成「1 像素 = N 方块 / N 方块 = 1 像素」
     * 才直观。也顺便暴露当前档位，方便反馈问题时描述。
     */
    private fun formatBpp(bpp: Float): String =
        if (bpp >= 1f) {
            val v = if (bpp >= 10f) Math.round(bpp).toString() else "%.1f".format(bpp)
            "1px=$v"
        } else {
            "1:${Math.round(1f / bpp)}"
        }

    /**
     * 与 [MapView.scaleFor] 保持一致。
     *
     * ⚠️ 视图那边是 private，这里只能重算一遍。
     * 两处必须同步：档位表不同的话，预取会往 `SaveTiles` 缓存里塞
     * 一批视图根本不读的键 —— 白占 20 MB 里的名额，还会挤掉有用的瓦片。
     */
    private fun scaleForView(bpp: Float): Int {
        var s = 1
        while (s < 256 && s < bpp * 1.5f) s *= 4
        return s
    }

    // ── 杂项 ──

    /**
     * 状态提示。
     *
     * 现在是「气泡」而不是固定的一整条：宽度随文字自适应，停留
     * [MapSettings.statusSeconds] 秒后淡出。停留 0 秒表示不自动消失，
     * 直到下一条消息把它顶掉。
     */
    private fun setStatus(text: String) {
        val tv = tvStatus ?: return
        /*
         * 每次显示前都按**当前设置**重新定位。
         *
         * 原先只有 openWorld() 成功时调一次 applyStatusCorner()，
         * 于是用户在设置里把「左上」改成「左下」后，气泡还留在原处，
         * 必须退出 App 重进才生效 —— 因为 openWorld() 只在打开世界时跑。
         *
         * 定位本身只是改 LayoutParams.gravity，开销可以忽略，
         * 没必要缓存。
         */
        applyStatusCorner()
        tv.text = text
        tv.animate().cancel()
        tv.visibility = android.view.View.VISIBLE
        tv.alpha = 0f
        tv.animate().alpha(1f).setDuration(140).start()

        val secs = MapSettings.statusSeconds(activity)
        tv.removeCallbacks(hideStatus)
        if (secs > 0) {
            tv.postDelayed(hideStatus, secs * 1000L)
        }
    }

    /** 气泡淡出。抽成字段是因为要 removeCallbacks，每次新建 lambda 删不掉。 */
    private val hideStatus = Runnable {
        tvStatus?.animate()?.alpha(0f)?.setDuration(220)?.withEndAction {
            tvStatus?.visibility = android.view.View.GONE
        }?.start()
    }

    /** 按设置把气泡挪到对应角落。 */
    private fun applyStatusCorner() {
        val tv = tvStatus ?: return
        val lp = tv.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        val corner = MapSettings.statusCorner(activity)
        lp.gravity = when (corner) {
            MapSettings.CORNER_TOP_END -> android.view.Gravity.TOP or android.view.Gravity.END
            MapSettings.CORNER_BOTTOM_START -> android.view.Gravity.BOTTOM or android.view.Gravity.START
            MapSettings.CORNER_BOTTOM_END -> android.view.Gravity.BOTTOM or android.view.Gravity.END
            else -> android.view.Gravity.TOP or android.view.Gravity.START
        }
        tv.layoutParams = lp
    }

    /**
     * 设置里改了「提示位置 / 停留时间」后调用，立刻生效。
     *
     * 与 [applyBoundary] 同样是「不需要重开地图页」的那类设置 ——
     * 都只是控件属性，下一帧就反映出来。
     */
    fun applyStatusSettings() {
        applyStatusCorner()

        /*
         * 已显示的气泡：按新的停留时长重新排一次淡出。
         *
         * ⚠️ 不能直接调 setStatus() —— 它会把 alpha 归零再淡入，
         * 用户在设置里改个秒数，地图上的气泡就会莫名其妙闪一下。
         * 这里只重排定时器，不碰动画与可见性。
         */
        val tv = tvStatus ?: return
        if (tv.text.isNullOrEmpty()) return   // 从没显示过，没什么可重排的

        /*
         * hideStatus 会把气泡置为 GONE。用户如果先改了停留时间、
         * 过一会儿又改位置，此时气泡可能已经隐藏了 ——
         * 重排一个「隐藏」的定时器没有意义，反而会在几秒后把它藏起来。
         * 所以只在它确实可见时才重排。
         */
        if (tv.visibility != android.view.View.VISIBLE) return

        tv.removeCallbacks(hideStatus)
        val secs = MapSettings.statusSeconds(activity)
        if (secs > 0) tv.postDelayed(hideStatus, secs * 1000L)
        // secs <= 0 表示「不自动消失」：刚删掉回调，正好符合语义
    }

    /** 坐标 / 缩放读数的可见性。 */

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }

    /**
     * 丢掉当前会话（连临时目录一起删）。
     *
     * ⚠️ 顺序很重要：瓦片生成线程正拿着 rawDb() 逐区块读，
     * 直接 close() 会让底层 LevelDB 句柄失效。
     * `cancel()` 是**协作式**的，投递到线程池的任务不会立刻停，
     * 所以先 join 再关库。
     */
    private suspend fun dropSessionAndWait() {
        resetTransientStateForSessionDrop()
        preloadJob?.cancel()
        preloadJob = null

        val old = session
        session = null
        loadedFolder = null

        val job = loadJob
        loadJob = null
        job?.cancel()
        if (job != null) {
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(3000) { job.join() }
            }
        }

        // 解绑视图，否则视图还会拿着已关闭的 SaveTiles 请求瓦片
        mapView?.setChunkMask(null)
        mapView?.setTileSource(null)
        mapView?.setBaseSource(null)
        mapView?.setPlayerPosition(null, null)

        // 关库 + 删目录都是阻塞 IO，不能占着主线程
        old?.let { s ->
            withContext(Dispatchers.IO) {
                s.close()
                try {
                    s.cleanupCopies()
                } catch (_: Exception) {
                }
                /*
                 * ⚠️ **不再删工作目录**（2026-12-13）。
                 *
                 * db 副本现在跨会话保留（按存档固定命名），下次打开时
                 * 只做增量同步 —— 玩家改了几个区块，就只复制那几个
                 * `.ldb`，不需要重抄几百 MB。
                 *
                 * 删除改由「设置 → 清理地图缓存」与
                 * [sweepStaleCopies] 负责，它们知道哪份该留。
                 */
            }
        }
    }

    /**
     * 丢弃会话时重置「一次性的界面/编辑状态」（2027-01-02 二次修）。
     *
     * 用户反馈：从存档切到种子预览时，存档上的未保存操作（玩家位置
     * 待保存等）被带进了预览 —— 因为 startSeedPreview 走的是
     * dropSessionAndWait，它之前只关库、没清这些状态。
     * 现在两个 drop 入口共用这一份清理。
     */
    private fun resetTransientStateForSessionDrop() {
        // 会话没了，草稿位置也失去意义（世界可能已经换掉）
        pendingPos = null
        pendingSpawn = null
        pendingOrder.clear()
        updateDirtyUi()

        // 换世界后旧的高亮也没意义，清掉免得下次进来一片灰
        if (biomeFilter.isNotEmpty()) {
            biomeFilter = emptySet()
            mapView?.setBiomeFilter(null)
            applyChips()
        }
        /*
         * 结构层同样是临时的（2026-12-24）：换世界 / 关掉地图后
         * 把开关和筛选都复位，下次进来从「关着、没筛选」开始。
         * 结构查找有 wasm 计算成本，不能让它跨世界自动跑。
         */
        if (structuresOn || structureFilterByDim.isNotEmpty() ||
            structureFilterExcludeByDim.isNotEmpty() ||
            structureFilterTouchedByDim.isNotEmpty()) {
            structuresOn = false
            structureFilterByDim.clear()
            structureFilterExcludeByDim.clear()
            structureFilterTouchedByDim.clear()
            mapView?.showStructures = false
            mapView?.setStructureFilter(emptySet(), false)
            mapView?.clearStructureCacheNow()
            applyChips()
        }
        mapView?.setEntities(emptyList())
    }

    /** 非挂起版本，给 release() 这种没有协程上下文的地方用。 */
    private fun dropSession() {
        resetTransientStateForSessionDrop()


        preloadJob?.cancel()
        preloadJob = null

        val old = session
        session = null
        loadedFolder = null

        val job = loadJob
        loadJob = null
        job?.cancel()

        mapView?.setChunkMask(null)
        mapView?.setTileSource(null)
        mapView?.setBaseSource(null)
        /*
         * 群系遮罩也必须摘掉（2026-12-13）。
         *
         * 它持有自己的一份区块缓存和推演网格。以前漏了这一行，
         * 换世界后旧遮罩仍然挂着 —— 不仅白占内存，重新打开时
         * 还可能用到上一个世界的群系数据。
         */
        mapView?.setBiomeMask(null)
        mapView?.setPlayerPosition(null, null)

        /*
         * onDestroy 里调，**不能阻塞主线程**：
         * shutdown 要等瓦片线程退出（最多 2s），删目录再删几十 MB。
         * 用一个独立线程收尾 —— Activity 已经在销毁，不需要等它。
         *
         * 注意这里不能用 lifecycleScope：onDestroy 时它已经取消了。
         */
        old?.let { s ->
            Thread({
                s.close()
                try {
                    s.cleanupCopies()
                } catch (_: Exception) {
                }
                // 工作目录要留着给下次增量同步用（见上面那段说明）
            }, "map-session-close").start()
        }
    }

    /**
     * 扫一遍 Works，把**除当前会话以外**的临时文件全删掉。
     *
     * 两类都要清：
     *   · `working_db_map_*`          db 副本目录
     *   · `map_level_*.dat`   Android/data 存档经 Shizuku 中转出来的 level.dat
     *
     * 只认这两个前缀，不碰 `working_db_*`（那是编辑器当前工作副本）。
     *
     * ⚠️ 以前只清目录、`isDirectory` 为 false 的直接 `return@forEach`，
     * 于是 `map_level_*.dat` 一路累积没人管 —— 每次打开一个
     * Android/data 下的存档就多留一个 3~4 KB 的文件。
     */
    private fun sweepStaleCopies(): Int {
        val keepDir = session?.workDir?.absolutePath
        val keepDat = session?.currentLevelDatPath()
        val works = vm.worksDir(activity)
        var removedDirs = 0
        var removedFiles = 0

        works.listFiles()?.forEach { f ->
            if (f.isDirectory) {
                /*
                 * ⚠️ 不要再无差别删除 `working_db_map_*`（2026-12-13）。
                 *
                 * 它们现在是**跨会话保留的工作副本**，删掉下次就得
                 * 重新把整个 db 抄一遍（几百 MB）。清理交给设置页的
                 * 「清理地图缓存」和容量上限（[MapSession.pruneWorks]）。
                 */
                return@forEach
            } else {
                if (!f.name.startsWith("map_level_") || !f.name.endsWith(".dat")) return@forEach
                if (keepDat != null && f.absolutePath == keepDat) return@forEach
                try {
                    if (f.delete()) removedFiles++
                } catch (e: Exception) {
                    AppLogger.warn("MapPage", "清理临时 level.dat 失败 ${f.name}: ${e.message}")
                }
            }
        }
        if (removedDirs > 0 || removedFiles > 0) {
            AppLogger.info("MapPage", "清理地图临时文件：目录 $removedDirs 个，level.dat $removedFiles 个")
        }
        return removedDirs + removedFiles
    }

    /** Activity 销毁：关库、删临时目录、取消任务。 */
    /**
     * 响应系统内存压力（2026-12-13）。
     *
     * ## 为什么必须有这个
     * 种子推演、瓦片、遮罩这三层都能重算，但都要占几十 MB 堆内存。
     * Android 在内存紧张时会回调 onTrimMemory —— 如果这里不主动
     * 放弃缓存，系统会直接杀掉进程（用户看到的就是「用久了闪退」）。
     *
     * 分两档：
     *   · 一般压力：只丢遮罩与史莱姆这类便宜货
     *   · 紧急（后台/低内存）：连瓦片与实体索引一起丢
     */
    /**
     * 拖动/缩放期间暂停数据源（2026-12-13）。
     *
     * 用户说得对：疯狂拖拽时，真正把系统拖垮的是「后台一直在算
     * 那些马上就被盖掉的瓦片」。暂停生成之后，内存与 CPU 的
     * 峰值只取决于停下那一瞬间要多少，和拖了多久无关。
     */
    private fun bindInteractionPause() {
        mapView?.onInteractionChanged = { active ->
            session?.tilesOrNull()?.paused = active
            session?.seedSourceOrNull()?.paused = active
        }
    }

    fun releaseCaches(aggressive: Boolean) {
        session?.releaseCaches(aggressive)
        mapView?.dropCaches()
    }

    fun release() {
        try {
            mapPrefs.unregisterOnSharedPreferenceChangeListener(mapPrefsListener)
        } catch (_: Throwable) {
        }
        dropSession()
        sweepStaleCopies()
    }

    companion object {
        /** 三轴步进的默认跨度：一个区块。 */
        private const val AXIS_STEP = 16

        /** 视图 Y 的合理范围（1.18+ 的世界高度）。 */
        private const val Y_MIN = -64
        private const val Y_MAX = 320

        /** Bedrock 世界边界。 */
        private const val WORLD_LIMIT = 30_000_000

        /** 自定义预加载半径的默认值（区块）。 */
        private const val PRELOAD_DEFAULT = 32

        /** 预加载半径上限（区块）。再大 LevelDB 要扫很久。 */
        private const val PRELOAD_MAX = 512

        /** 每投递这么多块瓦片就让出一次线程，保证 UI 和首屏优先。 */
        private const val PRELOAD_BATCH = 8

        private const val PRELOAD_INTERVAL_MS = 120L

        /** 向下取整除法。不用 Math.floorDiv（API 24，本项目 minSdk 23）。 */
        private fun floorDiv(a: Int, b: Int): Int {
            val q = a / b
            return if (a % b != 0 && (a xor b) < 0) q - 1 else q
        }
    }
}
