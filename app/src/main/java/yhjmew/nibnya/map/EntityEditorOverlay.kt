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
import yhjmew.nibnya.util.NbtClipboard
import yhjmew.nibnya.editor.dialogs.showCopyExportDialog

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
        /*
         * 点标题 = 编辑根节点（2026-12-20）。
         *
         * 用户反馈：「点击根节点（实体名称）的时候没有任何反应，
         * 也不展示任何的根节点去编辑」。
         * 根对象本身不在列表里（列表显示的是它下面的字段），
         * 所以把这个入口放在标题上。
         */
        titleView?.setOnClickListener { editRootNode() }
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
        /*
         * 长按（2026-12-20 补）。
         *
         * 原来整个类没有长按监听 —— 根节点和子节点都长按不出菜单，
         * 用户原话：「没有办法长按生物名字进行根节点编辑」「子节点也没有
         * 办法进行长按编辑」。
         */
        listView?.onItemLongClickListener =
            AdapterView.OnItemLongClickListener { _, _, pos, _ ->
                onItemLongClick(pos)
                true
            }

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

        /*
         * 空实体提示（2026-12-21）。
         *
         * 用户点「添加实体」建出来的是一个空 Compound，什么都不填的话
         * 游戏会把它当成非法记录。直接告诉他下一步做什么，
         * 比让他对着空列表发呆好。
         */
        if (data.size() == 0) {
            FontAlertDialog.DlgBuilder(activity)
                .setTitle(activity.getString(R.string.map_entity_empty_title))
                .setMessage(activity.getString(R.string.map_entity_empty_msg))
                .setPositiveButton(activity.getString(R.string.btn_ok), null)
                .show()
        }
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
        /*
         * 跟随主页的翻译模式（2026-12-20 修）。
         *
         * 原来这里没调 setViewMode，适配器永远停在默认的 MODE_RAW ——
         * 用户在主页把视图切成「智能注释」后，进实体编辑还是只看到 key。
         * 用户原话：「key 翻译不跟随主页设置而走」。
         */
        val mode = activity.editorVM.viewMode.value
        if (treeMode) {
            treeAdapter = NbtTreeAdapter(activity, data).also { it.setViewMode(mode) }
            listView?.adapter = treeAdapter
        } else {
            listAdapter = NbtAdapter(activity, data).also {
                it.setViewMode(mode)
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

    /**
     * 编辑根节点（2026-12-20）。
     *
     * 操作和主页的根菜单（showRootMenu）完全对齐：
     * ```
     * 添加 TAG / 粘贴 TAG / 复制根 / 粘贴根 / 清空全部
     * ```
     * 用户原话：「实体的根节点肯定得主页那个根节点一样的所有操作」。
     */
    private fun editRootNode() {
        val current = entityRoot ?: return
        val ops = arrayOf(
            activity.getString(R.string.action_add_tag),
            activity.getString(R.string.action_paste_tag),
            activity.getString(R.string.action_copy_root),
            activity.getString(R.string.action_paste_root),
            activity.getString(R.string.action_clear_all),
        )
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.menu_root_title))
            .setItems(ops) { _, w ->
                when (w) {
                    0 -> showAddTagDialog(current)
                    1 -> pasteAsNewTag(current)
                    2 -> copyRoot(current)
                    3 -> replaceRoot(current)
                    4 -> clearRoot(current)
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 「添加 TAG」：先选类型，再输名字。和主页 showAddChildDialog 一致。 */
    private fun showAddTagDialog(parent: JsonObject) {
        val types = arrayOf(
            "Byte(1)", "Short(2)", "Int(3)", "Long(4)", "Float(5)", "Double(6)",
            "ByteArray(7)", "String(8)", "List(9)", "Compound(10)", "IntArray(11)", "LongArray(12)",
        )
        val ids = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.menu_add_child))
            .setItems(types) { _, w -> showTagNameDialog(parent, ids[w]) }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 输名字并建一个指定类型的空标签。 */
    private fun showTagNameDialog(parent: JsonObject, type: Int) {
        val input = android.widget.EditText(activity).apply {
            hint = activity.getString(R.string.text_name)
            setSingleLine(true)
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.hint_new_tag_name))
            .setView(input)
            .setPositiveButton(activity.getString(R.string.btn_create)) { _, _ ->
                val name = input.text.toString()
                if (name.isEmpty() || parent.has(name)) {
                    showCostOf(activity.getString(R.string.toast_Invalid_name))
                    return@setPositiveButton
                }
                val tag = JsonObject().apply { addProperty("t", type) }
                when (type) {
                    1 -> tag.addProperty("v", 0.toByte())
                    2 -> tag.addProperty("v", 0.toShort())
                    3 -> tag.addProperty("v", 0)
                    4 -> tag.addProperty("v", 0L)
                    5 -> tag.addProperty("v", 0.0f)
                    6 -> tag.addProperty("v", 0.0)
                    7 -> tag.add("v", JsonArray())
                    8 -> tag.addProperty("v", "")
                    9 -> {
                        tag.add("v", JsonArray())
                        tag.addProperty("itemType", 10)
                    }
                    10 -> tag.add("v", JsonObject())
                    11 -> tag.add("v", JsonArray())
                    12 -> tag.add("v", JsonArray())
                }
                parent.add(name, tag)
                refreshAfterEdit()
                showCostOf(activity.getString(R.string.toast_tag_added))
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 粘贴为根下的新字段。 */
    private fun pasteAsNewTag(current: JsonObject) {
        val clip = NbtClipboard.get(activity)
            ?: NbtClipboard.readFromSystemClipboard(activity)
            ?: run {
                showCostOf(activity.getString(R.string.toast_clipboard_empty))
                return
            }
        val input = android.widget.EditText(activity).apply {
            hint = activity.getString(R.string.hint_new_tag_name)
            setSingleLine(true)
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.title_paste_as))
            .setView(input)
            .setPositiveButton(activity.getString(R.string.btn_confirm)) { _, _ ->
                val n = input.text.toString()
                if (n.isNotEmpty() && !current.has(n)) {
                    current.add(n, clip.deepCopy())
                    refreshAfterEdit()
                    showCostOf(activity.getString(R.string.toast_pasted))
                } else {
                    showCostOf(activity.getString(R.string.toast_name_empty_or_exists))
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 复制整棵根（走主页那个三种格式的选择框）。 */
    private fun copyRoot(current: JsonObject) {
        // 主页的 showCopyExportDialog 只读传入的 element，不碰 editorVM，
        // 所以可以安全复用
        activity.showCopyExportDialog(current)
    }

    /** 用剪贴板里的对象整体替换根。 */
    private fun replaceRoot(current: JsonObject) {
        val clip = NbtClipboard.readFromSystemClipboard(activity) ?: run {
            showCostOf(activity.getString(R.string.toast_clipboard_empty))
            return
        }
        if (!clip.isJsonObject) {
            showCostOf(activity.getString(R.string.toast_clipboard_empty))
            return
        }
        val newObj = clip.asJsonObject
        // 若粘进来的是标签包装 {t,v}，取内层 compound
        val incoming = if (newObj.has("t") && newObj.has("v") && newObj.get("v").isJsonObject)
            newObj.getAsJsonObject("v") else newObj

        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.msg_confirm_replace))
            .setMessage(activity.getString(R.string.msg_replace_all_data))
            .setPositiveButton(activity.getString(R.string.btn_replace)) { _, _ ->
                val keys = ArrayList(current.keySet())
                keys.forEach { current.remove(it) }
                incoming.entrySet().forEach { current.add(it.key, it.value.deepCopy()) }
                refreshAfterEdit()
                showCostOf(activity.getString(R.string.toast_replaced))
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 清空根下的所有字段。 */
    private fun clearRoot(current: JsonObject) {
        if (current.size() == 0) {
            showCostOf(activity.getString(R.string.toast_cleared))
            return
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.action_clear_all))
            .setMessage(activity.getString(R.string.action_clear_all))
            .setPositiveButton(activity.getString(R.string.btn_clear)) { _, _ ->
                val keys = ArrayList(current.keySet())
                keys.forEach { current.remove(it) }
                refreshAfterEdit()
                showCostOf(activity.getString(R.string.toast_cleared))
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /**
     * 长按菜单（2026-12-20 补）。
     *
     * ## 为什么不复用主页的 showLongPressMenu
     * 那个函数读 `editorVM.isTreeMode` / `nbtAdapter.data` /
     * `editorVM.lastTreeClickPosition` —— 全是主页那一份状态。
     * 在这里调用会改到主页的数据（正是用户之前担心的串味）。
     *
     * 所以本类自己实现一份，只操作自己的 `current` / `entityRoot`。
     */
    private fun onItemLongClick(pos: Int) {
        val key: String
        val item: JsonObject
        val parent: JsonObject

        if (treeMode) {
            val ta = treeAdapter ?: return
            val node = ta.getNode(pos) ?: return
            val v = node.value as? JsonObject ?: return
            key = node.key
            item = v
            // 树形模式下取父容器：这里简化成「当前显示层」，
            // 因为树是从 current 展开的
            parent = current ?: return
        } else {
            val la = listAdapter ?: return
            key = la.getKey(pos)
            val raw = la.data?.get(key) ?: return
            item = activity.editorVM.wrapRawItem(raw)
            parent = current ?: return
        }

        val ops = arrayOf(
            activity.getString(R.string.menu_copy),
            activity.getString(R.string.menu_delete),
            activity.getString(R.string.menu_rename),
            activity.getString(R.string.menu_add_child),
        )
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.title_manage, key))
            .setItems(ops) { _, w ->
                when (w) {
                    0 -> copyNode(key, item)
                    1 -> {
                        parent.remove(key)
                        refreshAfterEdit()
                        showCostOf(activity.getString(R.string.toast_deleted))
                    }
                    2 -> renameNode(parent, key)
                    3 -> addChildTo(parent, key, item)
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 复制这个节点到系统剪贴板（JSON 文本）。 */
    private fun copyNode(key: String, item: JsonObject) {
        val v = item.get("v") ?: item
        val clip = (activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
            as android.content.ClipboardManager)
        clip.setPrimaryClip(android.content.ClipData.newPlainText(key, v.toString()))
        showCostOf(activity.getString(R.string.toast_key_copied, key))
    }

    /** 重命名一个字段。 */
    private fun renameNode(parent: JsonObject, oldKey: String) {
        val input = android.widget.EditText(activity).apply {
            setText(oldKey)
            setSingleLine(true)
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.menu_rename))
            .setView(input)
            .setPositiveButton(activity.getString(R.string.btn_confirm)) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isEmpty()) {
                    showCostOf(activity.getString(R.string.toast_name_empty_or_exists))
                    return@setPositiveButton
                }
                if (n != oldKey && parent.has(n)) {
                    showCostOf(activity.getString(R.string.toast_name_exists))
                    return@setPositiveButton
                }
                val v = parent.remove(oldKey)
                if (v != null) parent.add(n, v)
                refreshAfterEdit()
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 给容器加一个新子项（默认字符串）。 */
    private fun addChildTo(parent: JsonObject, key: String, item: JsonObject) {
        val target = when (item.get("t")?.asInt) {
            10 -> item.getAsJsonObject("v")
            else -> parent
        }
        val input = android.widget.EditText(activity).apply {
            hint = activity.getString(R.string.hint_new_tag_name)
            setSingleLine(true)
        }
        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.menu_add_child))
            .setView(input)
            .setPositiveButton(activity.getString(R.string.btn_confirm)) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isEmpty() || target.has(n)) {
                    showCostOf(activity.getString(R.string.toast_name_empty_or_exists))
                    return@setPositiveButton
                }
                target.addProperty(n, "")
                refreshAfterEdit()
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }

    /** 数据改过之后重建适配器，保持滚动位置。 */
    private fun refreshAfterEdit() {
        val keepPos = listView?.firstVisiblePosition ?: 0
        if (treeMode) treeAdapter?.rebuild() else listAdapter?.refreshKeys()
        listView?.post { listView?.setSelection(keepPos) }
    }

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

    /**
     * 保存（2026-12-20 加二次确认）。
     *
     * 用户原话：「在编辑实体上的保存和地图上的保存，多一个双重确认
     * 是否要保存」。
     *
     * 保存是写 LevelDB，虽然工作副本可以重建，但用户改了半天点错一个
     * 按钮就落盘了，还是问一句稳妥。
     */
    private fun save() {
        flushFakeMaps()
        val data = entityRoot ?: return
        val cb = sink ?: return

        FontAlertDialog.DlgBuilder(activity)
            .setTitle(activity.getString(R.string.title_confirm_save))
            .setMessage(activity.getString(R.string.msg_confirm_save_entity))
            .setPositiveButton(activity.getString(R.string.btn_save_now)) { _, _ ->
                val ok = try {
                    cb(data)
                } catch (_: Throwable) {
                    false
                }
                showCostOf(
                    activity.getString(
                        if (ok) R.string.toast_entity_saved
                        else R.string.toast_entity_save_failed
                    )
                )
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }
}
