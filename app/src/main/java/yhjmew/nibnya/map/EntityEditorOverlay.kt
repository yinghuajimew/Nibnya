package yhjmew.nibnya.map

import android.app.Activity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import yhjmew.nibnya.MainActivity
import yhjmew.nibnya.R
import yhjmew.nibnya.editor.EditorViewModel
import yhjmew.nibnya.editor.dialogs.showEditValueDialog
import yhjmew.nibnya.nbt.adapter.NbtAdapter
import yhjmew.nibnya.nbt.adapter.NbtTreeAdapter
import yhjmew.nibnya.util.FontAlertDialog

/**
 * 地图页里就地编辑实体（2026-12-20）。
 *
 * ## 为什么不跳回主页
 * 用户原话：「我的本意是当你选中了某一个生物而不是直接跳转到主页的修改，
 * 直接在当前的第一张图片选择了一个生物就弹出一个全屏编辑……这样子的
 * 好处是如果你在主页再改别的也不会去影响到你在地图上编辑的生物」。
 *
 * 所以这是**第三份**编辑状态，和前两份互不干扰：
 * ```
 * 主页编辑玩家   editorVM + lv_nbt_list      保存 → level.dat
 * 主页编辑世界   同上                         保存 → level.dat
 * 地图编辑实体   本类自己的一份数据           保存 → LevelDB
 * ```
 *
 * ## 数据为什么不复用 editorVM
 * `editorVM` 里住着主页那份数据的导航栈、假 Map 栈、会话缓存。
 * 借用它的话，用户在主页前后切几下，这里的路径和内容就会被冲掉 ——
 * 正是用户担心的「主页改别的会影响到地图上编辑的生物」。
 *
 * 所以本类自己维护：根对象 + 导航栈 + 当前适配器。
 * 只复用 NbtAdapter / NbtTreeAdapter 这两个**纯渲染**组件。
 */
class EntityEditorOverlay(private val activity: MainActivity) {

    private val root: View? = activity.findViewById(R.id.layout_entity_editor)
    private val listView: ListView? = activity.findViewById(R.id.lv_entity_editor)
    private val titleView: TextView? = activity.findViewById(R.id.tv_entity_editor_title)
    private val searchBox: EditText? = activity.findViewById(R.id.et_entity_editor_search)
    private val btnTree: ImageView? = activity.findViewById(R.id.btn_entity_editor_tree)
    private val btnSave: ImageView? = activity.findViewById(R.id.btn_entity_editor_save)
    private val btnSearch: ImageView? = activity.findViewById(R.id.btn_entity_editor_search)
    private val btnBack: ImageView? = activity.findViewById(R.id.btn_entity_editor_back)

    /** 当前是否处在这个覆盖层里。地图页的返回键先问它。 */
    var isOpen: Boolean = false
        private set

    /** 根数据（实体 NBT 本体）。 */
    private var entityRoot: JsonObject? = null

    /** 当前展示的那一层（可能是根，也可能是某次下钻的子对象）。 */
    private var current: JsonObject? = null

    /** 本类自己的导航栈 —— 不碰 editorVM 的那份。 */
    private val navStack = ArrayDeque<JsonObject?>()
    private val keyStack = ArrayDeque<String?>()

    /**
     * 进入 List(9) 时用的「假 Map」：把数组元素做成 key = "0".."n-1" 的对象，
     * 编辑后要能写回原数组。和主页那套同构，但各自独立。
     */
    /** (父对象, List 的 key, 那个假 Map 本身)。 */
    private val fakeStacks = ArrayDeque<Triple<JsonObject, String, JsonObject>>()

    private var treeMode = false
    private var listAdapter: NbtAdapter? = null
    private var treeAdapter: NbtTreeAdapter? = null

    /** 保存回调：(根对象) -> 是否成功。由 MapPageController 提供。 */
    private var sink: ((JsonObject) -> Boolean)? = null

    private val showCostOf: (String) -> Unit = { activity.toast(it) }

    init {
        btnBack?.setOnClickListener { close() }
        btnTree?.setOnClickListener { toggleTree() }
        btnSave?.setOnClickListener { save() }
        btnSearch?.setOnClickListener { toggleSearch() }

        searchBox?.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                applyFilter(v.text.toString())
                true
            } else {
                false
            }
        }
        searchBox?.addTextChangedListener(
            object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    applyFilter(s?.toString() ?: "")
                }
            }
        )

        listView?.onItemClickListener =
            AdapterView.OnItemClickListener { _, _, pos, _ -> onItemClick(pos) }

        root?.visibility = View.GONE
    }

    /**
     * 打开。
     *
     * @param name  显示名（`enderman` 这种）
     * @param data  实体 NBT 根对象
     * @param onSave 保存回调，返回 true 表示写成功
     */
    fun open(name: String, data: JsonObject, onSave: (JsonObject) -> Boolean) {
        entityRoot = data
        current = data
        navStack.clear()
        keyStack.clear()
        fakeStacks.clear()
        treeMode = false
        sink = onSave
        isOpen = true

        titleView?.text = name
        searchBox?.setText("")
        searchBox?.visibility = View.GONE

        root?.visibility = View.VISIBLE
        render()
    }

    fun close() {
        if (!isOpen) return
        // 离开前先把当前层的假 Map 同步回源数组，否则最后一层白改
        flushFakeMaps()
        isOpen = false
        root?.visibility = View.GONE
        entityRoot = null
        current = null
        navStack.clear()
        keyStack.clear()
        fakeStacks.clear()
        listAdapter = null
        treeAdapter = null
        sink = null
    }

    /** 地图页按返回键时调用。@return true = 已消费 */
    fun handleBack(): Boolean {
        if (!isOpen) return false
        if (navStack.isNotEmpty()) {
            goBackOneLevel()
        } else {
            close()
        }
        return true
    }

    // ── 渲染 ─────────────────────────────────────────────

    private fun render() {
        val data = current ?: return
        if (treeMode) {
            treeAdapter = NbtTreeAdapter(activity, data)
            listView?.adapter = treeAdapter
        } else {
            listAdapter = NbtAdapter(activity, data).also {
                it.setPathContext(keyStack.lastOrNull() ?: "")
            }
            listView?.adapter = listAdapter
        }
    }

    private fun toggleTree() {
        treeMode = !treeMode
        if (treeMode) {
            /*
             * 进树形时回到根 —— 和主页同一个理由：
             * 树形展示的是整棵结构，从某个子层切过去会让人以为
             * 保存的只是那一小块。
             */
            flushFakeMaps()
            navStack.clear()
            keyStack.clear()
            current = entityRoot
        } else {
            // 回列表模式时回到当前树节点所在的层（简化：直接回根，代价是
            // 可能要多点几下；比「显示的层和保存的对象对不上」安全）
            current = entityRoot
        }
        render()
        showCostOf(
            activity.getString(
                if (treeMode) R.string.toast_view_tree
                else R.string.toast_tree_switch_mode_default
            )
        )
    }

    private fun toggleSearch() {
        val box = searchBox ?: return
        if (box.visibility == View.VISIBLE) {
            box.setText("")
            box.visibility = View.GONE
            applyFilter("")
        } else {
            box.visibility = View.VISIBLE
            box.requestFocus()
        }
    }

    private fun applyFilter(q: String) {
        if (treeMode) treeAdapter?.filter(if (q.isBlank()) null else q)
        else listAdapter?.filter(q)
    }

    // ── 点击 ─────────────────────────────────────────────

    private fun onItemClick(pos: Int) {
        if (treeMode) {
            val ta = treeAdapter ?: return
            if (ta.isContainer(pos)) {
                ta.toggleExpand(pos)
            } else {
                val node = ta.getNode(pos) ?: return
                val valueObj = node.value as? JsonObject ?: return
                openValueEditor(node.key, valueObj)
            }
            return
        }

        val la = listAdapter ?: return
        val key = la.getKey(pos)
        val raw = la.data?.get(key) ?: return
        val item = activity.editorVM.wrapRawItem(raw)
        val type = item.get("t").asInt

        if (type == 10) {
            flushOneFakeMap()
            navStack.addLast(current)
            keyStack.addLast(key)
            current = item.getAsJsonObject("v")
            render()
        } else if (type == 9) {
            flushOneFakeMap()
            val arr = item.get("v") as? JsonArray ?: return
            val parentMap = JsonObject()
            arr.forEachIndexed { i, el ->
                val wrapped = activity.editorVM.wrapRawItem(el)
                parentMap.add(i.toString(), wrapped)
            }
            navStack.addLast(current)
            keyStack.addLast(key)
            fakeStacks.addLast(Triple(current!!, key, parentMap))
            current = parentMap
            render()
        } else {
            openValueEditor(key, item)
        }
    }

    /**
     * 打开值编辑框。
     *
     * 直接复用主页的 `showEditValueDialog` —— 它只改传入的那个
     * `item` 对象，不发任何写回、不碰 editorVM 的数据。
     * 唯一的耦合是自动补全推断会读 editorVM.pathStack，影响很小。
     */
    private fun openValueEditor(key: String, item: JsonObject) {
        val type = item.get("t")?.asInt ?: return
        if (type == 9 || type == 10) {
            showCostOf(activity.getString(R.string.toast_click_detail))
            return
        }
        activity.showEditValueDialog(key, item)
    }

    private fun goBackOneLevel() {
        flushFakeMaps()
        current = navStack.removeLastOrNull()
        keyStack.removeLastOrNull()
        render()
    }

    /**
     * 把假 Map 同步回源 List。
     *
     * 和主页 `syncListFakeMapToSource` 同一件事，但作用在本类自己的栈上。
     */
    private fun flushFakeMaps() {
        while (fakeStacks.isNotEmpty()) flushOneFakeMap()
    }

    private fun flushOneFakeMap() {
        val (parent, key, map) = fakeStacks.removeLastOrNull() ?: return
        val arr = parent.get(key)?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("v") as? JsonArray ?: return
        while (arr.size() > 0) arr.remove(arr.size() - 1)
        map.keySet().sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }.forEach { k ->
            val v = map.get(k) ?: return@forEach
            if (v.isJsonObject) {
                val o = v.asJsonObject
                arr.add(o.get("v") ?: return@forEach)
            } else {
                arr.add(v)
            }
        }
    }

    // ── 保存 ─────────────────────────────────────────────

    private fun save() {
        flushFakeMaps()
        val data = entityRoot ?: return
        val cb = sink ?: return
        val ok = try {
            cb(data)
        } catch (_: Throwable) {
            false
        }
        showCostOf(
            activity.getString(
                if (ok) R.string.toast_entity_saved else R.string.toast_entity_save_failed
            )
        )
    }
}
