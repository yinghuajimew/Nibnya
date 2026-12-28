package yhjmew.nibnya.editor.dialogs

import android.view.KeyEvent

import android.view.inputmethod.EditorInfo

import yhjmew.nibnya.map.MapSettings
import yhjmew.nibnya.map.MapCacheInfo
import yhjmew.nibnya.util.AppFont.tf
import yhjmew.nibnya.util.FontAlertDialog
import yhjmew.nibnya.util.CheckBoxStyler
import yhjmew.nibnya.util.ColorSlots
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Html
import android.text.InputType
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.core.content.edit
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import yhjmew.nibnya.MainActivity
import yhjmew.nibnya.R
import yhjmew.nibnya.editor.dialogs.ColorSettingsUi
import yhjmew.nibnya.util.ColorApplier
import yhjmew.nibnya.util.ColorScheme
import yhjmew.nibnya.nbt.adapter.NbtTreeAdapter
import yhjmew.nibnya.nbt.NbtTranslator
import yhjmew.nibnya.nbt.NbtTranslator.getString
import yhjmew.nibnya.util.AppLogger
import yhjmew.nibnya.util.SystemLogCapture
import yhjmew.nibnya.util.AuditLog
import yhjmew.nibnya.util.AppFont
import yhjmew.nibnya.ui.ButtonStyles
import yhjmew.nibnya.world.SessionPrefs
import yhjmew.nibnya.util.BackupSettings
import yhjmew.nibnya.util.DraftAutoSaver
import yhjmew.nibnya.util.DraftStore
import yhjmew.nibnya.util.TrashStore
import yhjmew.nibnya.util.NbtClipboard
import yhjmew.nibnya.update.UpdateUi
import yhjmew.nibnya.util.NbtExporter
import yhjmew.nibnya.util.PrivilegedExec

// ============================================
// 剪贴板（复制 / 粘贴）
// ============================================

/**
 * 复制 / 导出 NBT。两步选择：
 *
 * **第 1 步 选格式**：JSON（可再导入） / SNBT（游戏内格式） / 纯文本（方便阅读）
 *
 * **第 2 步 选目标**：
 * - 复制到剪贴板 —— 应用内保留结构化副本（存盘，进程被杀不丢）并写系统剪贴板
 * - 保存到下载目录 —— `Download/Nibnya/Exports/`，需所有文件访问权限
 * - 选择目录… —— 走 SAF，任何权限都不需要
 *
 * 之前只写应用内存却提示「已复制到剪贴板」，用户切到别处粘贴是空的。
 */
internal fun MainActivity.showCopyExportDialog(element: JsonElement, nameHint: String? = null) {
    val labels = arrayOf(
        getString(R.string.clip_format_json),
        getString(R.string.clip_format_snbt),
        getString(R.string.clip_format_text)
    )
    FontAlertDialog.DlgBuilder(this)
        .setTitle(getString(R.string.title_copy_as))
        .setItems(labels) { _, w ->
            val fmt = when (w) {
                NbtClipboard.FORMAT_SNBT -> NbtClipboard.FORMAT_SNBT
                NbtClipboard.FORMAT_TEXT -> NbtClipboard.FORMAT_TEXT
                else -> NbtClipboard.FORMAT_JSON
            }
            showExportDestDialog(element, fmt, labels[w], nameHint)
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

private fun MainActivity.showExportDestDialog(
    element: JsonElement,
    fmt: Int,
    fmtLabel: String,
    nameHint: String?
) {
    val dests = arrayOf(
        getString(R.string.export_dest_clipboard),
        getString(R.string.export_dest_download),
        getString(R.string.export_dest_choose)
    )
    FontAlertDialog.DlgBuilder(this)
        .setTitle(getString(R.string.title_export_to))
        .setItems(dests) { _, d ->
            when (d) {
                0 -> {
                    // 应用内结构化副本（落盘）
                    NbtClipboard.set(this, element)
                    // 系统剪贴板（按格式转文本）
                    NbtClipboard.writeToSystemClipboard(this, element, fmt)
                    toast(getString(R.string.toast_copied_format, fmtLabel))
                }
                1 -> exportToDefaultDir(element, fmt, nameHint)
                2 -> startExportToChosenDir(element, fmt, nameHint)
            }
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

/** 保存到公共下载目录（需所有文件访问权限；不可写时引导改用 SAF） */
private fun MainActivity.exportToDefaultDir(element: JsonElement, fmt: Int, nameHint: String?) {
    val content = NbtClipboard.formatAs(element, fmt)
    val dir = NbtExporter.defaultExportDir()
    val fileName = NbtExporter.buildFileName(nameHint, fmt)
    val saved = NbtExporter.saveToDir(dir, fileName, content)
    if (saved != null) {
        toast(getString(R.string.toast_exported_to, saved.absolutePath))
    } else {
        // 没权限：提示并引导选目录（SAF 不需要权限）
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.export_dest_download))
            .setMessage(getString(R.string.msg_export_need_permission))
            .setPositiveButton(getString(R.string.export_dest_choose)) { _, _ ->
                startExportToChosenDir(element, fmt, nameHint)
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }
}

// ============================================
// 剪贴板（粘贴）
// ============================================

/**
 * 取粘贴来源：
 * 1. 优先用应用内剪贴板（保留类型信息，最准确）
 * 2. 应用内为空时，尝试从系统剪贴板读取（自动识别 JSON / SNBT），
 *    这样从别的来源复制的内容也能直接粘进来
 */
internal fun MainActivity.getPasteSource(): JsonElement? {
    NbtClipboard.get(this)?.let { return it }
    val fromSystem = NbtClipboard.readFromSystemClipboard(this)
    if (fromSystem != null) {
        NbtClipboard.set(this, fromSystem)
        return fromSystem
    }
    return null
}

// ============================================
// 根菜单
// ============================================
fun MainActivity.showRootMenu() {
    val current = editorVM.nbtData.value ?: run { toast(getString(R.string.toast_no_data)); return }
    val ops = arrayOf(getString(R.string.action_add_tag), getString(R.string.action_paste_tag), getString(R.string.action_copy_root), getString(R.string.action_paste_root), getString(R.string.action_clear_all))
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.menu_root_title)).setItems(ops) { _, w ->
        when (w) {
            0 -> showAddChildDialog(current)
            1 -> {
                val clip = getPasteSource()
                if (clip == null) { toast(getString(R.string.toast_clipboard_empty)); return@setItems }
                val input = EditText(this).apply { hint = getString(R.string.hint_new_tag_name) }
                FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_paste_as)).setView(input)
                    .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                        val n = input.text.toString()
                        if (n.isNotEmpty() && !current.has(n)) {
                            current.add(n, clip.deepCopy())
                            refreshAfterEdit(); toast(getString(R.string.toast_pasted))
                        } else toast(getString(R.string.toast_name_empty_or_exists))
                    }.setNegativeButton(getString(R.string.btn_cancel), null).show()
            }
            2 -> {
                showCopyExportDialog(current, etWorldName?.text?.toString()?.trim())
            }
            3 -> {
                val clip = NbtClipboard.readFromSystemClipboard(this)
                if (clip == null || !clip.isJsonObject) {
                    toast(getString(R.string.toast_clipboard_empty)); return@setItems
                }
                val newObj = clip.asJsonObject
                // 若粘进来的是标签包装 {t,v}，取其内层 compound
                val incoming = if (newObj.has("t") && newObj.has("v") && newObj.get("v").isJsonObject)
                    newObj.getAsJsonObject("v") else newObj
                FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.msg_confirm_replace)).setMessage(getString(R.string.msg_replace_all_data))
                    .setPositiveButton(getString(R.string.btn_replace)) { _, _ ->
                        ArrayList(current.keySet()).forEach { current.remove(it) }
                        incoming.entrySet().forEach { current.add(it.key, it.value.deepCopy()) }
                        NbtClipboard.set(this, incoming)
                        refreshAfterEdit(); toast(getString(R.string.toast_replaced))
                    }.setNegativeButton(getString(R.string.btn_cancel), null).show()
            }
            4 -> FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.dialog_danger_title)).setMessage(getString(R.string.btn_confirm_clear))
                .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                    ArrayList(current.keySet()).forEach { current.remove(it) }
                    refreshAfterEdit(); toast(getString(R.string.toast_cleared))
                }.setNegativeButton(getString(R.string.btn_cancel), null).show()
        }
    }.show()
}

// ============================================
// 长按菜单
// ============================================
fun MainActivity.showLongPressMenu(key: String?, itemData: JsonObject) {
    val ops = arrayOf(getString(R.string.menu_copy), getString(R.string.menu_paste), getString(R.string.menu_delete), getString(R.string.menu_rename), getString(R.string.menu_add_child))
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_manage, key)).setItems(ops) { _, w ->
        if (editorVM.isTreeMode.value) {
            handleTreeLongPress(w, key ?: "", itemData)
        } else {
            handleListLongPress(w, key, itemData)
        }
    }.setNegativeButton(getString(R.string.btn_cancel), null).show()
}

/**
 * 列表模式的长按处理（保持原有行为）
 */
private fun MainActivity.handleListLongPress(w: Int, key: String?, itemData: JsonObject) {
    val parent = nbtAdapter?.data ?: return
    val nodeKey = key ?: return
    editorVM.pushUndo()
    when (w) {
        0 -> showCopyExportDialog(itemData, nodeKey)
        1 -> {
            val clip = getPasteSource()
            if (clip == null) { toast(getString(R.string.toast_clipboard_empty)); return }
            val pasteKey = nodeKey + "_copy"
            if (parent.has(pasteKey)) { toast(getString(R.string.toast_name_exists)); return }
            parent.add(pasteKey, clip.deepCopy())
            refreshAfterEdit(); toast(getString(R.string.toast_pasted))
        }
        2 -> { parent.remove(nodeKey); refreshAfterEdit(); toast(getString(R.string.toast_deleted)) }
        3 -> showRenameDialog(nodeKey, itemData, parent)
        4 -> addChildToNode(itemData)
    }
}

/**
 * 树形模式的长按处理。
 * 关键修复：用 getParentRef 区分「父是 compound」和「父是 List」，
 * 之前统一按 compound 处理，导致 List 元素的删除/粘贴落到错误对象上。
 */
private fun MainActivity.handleTreeLongPress(w: Int, fallbackKey: String, fallbackData: JsonObject) {
    val adapter = nbtTreeAdapter ?: return
    val pos = editorVM.lastTreeClickPosition
    // 防止 rebuild 后位置越界（getNode 有边界检查，越界返回 null）
    val node = if (pos in 0 until adapter.count) adapter.getNode(pos) else null
    val nodeData = node?.value as? JsonObject ?: fallbackData
    val nodeKey = node?.key ?: fallbackKey
    // 注意：根级字段的 parent 是虚拟 ROOT（不是 null），它们是普通字段，
    // 可以正常删除/重命名；真正的虚拟 ROOT 节点不会出现在可见列表里。
    val isRoot = node == null

    when (w) {
        0 -> showCopyExportDialog(nodeData, nodeKey)

        1 -> {  // 粘贴
            val clip = getPasteSource()
            if (clip == null) { toast(getString(R.string.toast_clipboard_empty)); return }
            if (isRoot) {
                // 根：作为新字段加入根数据，让用户输入字段名
                val rootObj = editorVM.nbtData.value ?: return
                val input = EditText(this).apply { hint = getString(R.string.hint_new_tag_name) }
                FontAlertDialog.DlgBuilder(this)
                    .setTitle(getString(R.string.title_paste_as))
                    .setView(input)
                    .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                        val n = input.text.toString().trim()
                        if (n.isEmpty() || rootObj.has(n)) {
                            toast(getString(R.string.toast_name_empty_or_exists))
                        } else {
                            rootObj.add(n, clip.deepCopy())
                            adapter.rebuild()
                            toast(getString(R.string.toast_pasted))
                        }
                    }
                    .setNegativeButton(getString(R.string.btn_cancel), null)
                    .show()
                return
            } else {
                val ref = adapter.getParentRef(pos) ?: run {
                    toast(getString(R.string.toast_operation_failed)); return
                }
                when (ref) {
                    is NbtTreeAdapter.ParentRef.Compound -> {
                        val pasteKey = ref.key + "_copy"
                        if (ref.obj.has(pasteKey)) { toast(getString(R.string.toast_name_exists)); return }
                        ref.obj.add(pasteKey, clip.deepCopy())
                    }
                    is NbtTreeAdapter.ParentRef.ListArr -> {
                        // List 元素：粘贴即覆盖该元素（clip 可能是 {t,v} 包装，取内层值）
                        val newVal = if (clip.isJsonObject && clip.asJsonObject.has("v"))
                            clip.asJsonObject.get("v").deepCopy()
                        else clip.deepCopy()
                        if (ref.index in 0 until ref.arr.size()) ref.arr.set(ref.index, newVal)
                    }
                }
            }
            adapter.rebuild()
            toast(getString(R.string.toast_pasted))
        }

        2 -> {  // 删除
            if (isRoot) { toast(getString(R.string.toast_root_cannot_delete)); return }
            val ref = adapter.getParentRef(pos) ?: run {
                toast(getString(R.string.toast_operation_failed)); return
            }
            when (ref) {
                is NbtTreeAdapter.ParentRef.Compound -> ref.obj.remove(ref.key)
                is NbtTreeAdapter.ParentRef.ListArr -> {
                    if (ref.index in 0 until ref.arr.size()) ref.arr.remove(ref.index)
                }
            }
            adapter.rebuild()
            toast(getString(R.string.toast_deleted))
        }

        3 -> {  // 重命名
            if (isRoot) { toast(getString(R.string.toast_root_cannot_rename)); return }
            val ref = adapter.getParentRef(pos)
            if (ref is NbtTreeAdapter.ParentRef.ListArr) {
                // List 元素由下标决定，没有独立名字
                toast(getString(R.string.toast_list_element_no_name))
                return
            }
            val compound = (ref as? NbtTreeAdapter.ParentRef.Compound)?.obj ?: run {
                toast(getString(R.string.toast_operation_failed)); return
            }
            showTreeRenameDialog(nodeKey, nodeData, compound, adapter)
        }

        4 -> addChildToNode(nodeData)
    }
}

/** 树形模式的重命名（完成后重建树） */
private fun MainActivity.showTreeRenameDialog(
    oldKey: String,
    itemData: JsonObject?,
    parent: JsonObject,
    adapter: NbtTreeAdapter
) {
    val input = EditText(this).apply { setText(oldKey) }
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_rename)).setView(input)
        .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
            val nk = input.text.toString().trim()
            if (nk.isEmpty() || parent.has(nk)) {
                toast(getString(R.string.toast_Invalid_name)); return@setPositiveButton
            }
            parent.remove(oldKey)
            parent.add(nk, itemData)
            adapter.rebuild()
            toast(getString(R.string.toast_renamed))
        }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
}

// ============================================
// 重命名
// ============================================
private fun MainActivity.showRenameDialog(oldKey: String?, itemData: JsonObject?, parent: JsonObject) {
    val input = EditText(this).apply { setText(oldKey) }
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_rename)).setView(input)
        .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
            val nk = input.text.toString().trim()
            if (nk.isEmpty() || parent.has(nk)) { toast(getString(R.string.toast_Invalid_name)); return@setPositiveButton }
            parent.remove(oldKey); parent.add(nk, itemData)
            refreshAfterEdit(); toast(getString(R.string.toast_renamed))
        }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
}

// ============================================
// 添加子项到节点
// ============================================
private fun MainActivity.addChildToNode(nodeData: JsonObject?) {
    val data = nodeData ?: return
    val type = data.get("t").asInt
    if (type == 10) {
        showAddChildDialog(data.getAsJsonObject("v"))
        if (editorVM.isTreeMode.value) {
            nbtTreeAdapter?.getNode(editorVM.lastTreeClickPosition)?.let {
                if (!it.isExpanded) nbtTreeAdapter?.toggleExpand(editorVM.lastTreeClickPosition)
            }
        }
    } else if (type == 9) {
        val itemType = data.get("itemType").asInt
        AppLogger.info("ListDebug", "addChildToNode: List itemType=$itemType, isTreeMode=${editorVM.isTreeMode.value}, 当前List v size=${data.get("v")?.asJsonArray?.size() ?: -1}")
        val newVal: JsonElement = when (itemType) {
            1 -> JsonPrimitive(0.toByte()); 2 -> JsonPrimitive(0.toShort())
            3 -> JsonPrimitive(0); 4 -> JsonPrimitive(0L)
            5 -> JsonPrimitive(0.0f); 6 -> JsonPrimitive(0.0)
            8 -> JsonPrimitive(""); 10 -> JsonObject(); else -> JsonPrimitive(0)
        }
        if (editorVM.isTreeMode.value) {
            data.getAsJsonArray("v").add(newVal)
            AppLogger.info("ListDebug", "addChildToNode(树形): 直接往 data.v 添加")
            // 树形模式：新增元素后必须重建树，否则新元素不显示
            nbtTreeAdapter?.rebuild()
        } else {
            val target = editorVM.findOriginalListData()
            if (target != null) {
                target.add(newVal)
                AppLogger.info("ListDebug", "addChildToNode(列表): findOriginalListData 找到数组，添加后 size=${target.size()}")
            } else {
                data.getAsJsonArray("v").add(newVal)
                AppLogger.warn("ListDebug", "addChildToNode(列表): findOriginalListData 返回 null，fallback 到 data.v 添加")
            }
            // 从源数组重建假 Map，再刷新列表
            editorVM.rebuildFakeMapFromSource()
            nbtAdapter?.refreshKeys()
        }
        toast(getString(R.string.toast_added_to_list))
        return  // 不走到末尾的 refreshAfterEdit
    }
}

// ============================================
// 添加子项对话框
// ============================================
fun MainActivity.showAddChildDialog(parent: JsonObject) {
    val types = arrayOf("Byte(1)","Short(2)","Int(3)","Long(4)","Float(5)","Double(6)",
        "ByteArray(7)","String(8)","List(9)","Compound(10)","IntArray(11)","LongArray(12)")
    val ids = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.menu_add_child)).setItems(types) { _, w ->
        showNameInputDialog(parent, ids[w])
    }.setNegativeButton(getString(R.string.btn_cancel), null).show()
}

private fun MainActivity.showNameInputDialog(parent: JsonObject, type: Int) {
    val input = EditText(this).apply { hint = getString(R.string.text_name) }
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.hint_new_tag_name)).setView(input)
        .setPositiveButton(getString(R.string.btn_create)) { _, _ ->
            val name = input.text.toString()
            if (name.isEmpty() || parent.has(name)) { toast(getString(R.string.toast_Invalid_name)); return@setPositiveButton }
            AppLogger.info("ListDebug", "showNameInputDialog: 新增标签 name=$name, type=$type, parent.keys=${parent.keySet().joinToString(",") { it }}")
            val t = JsonObject().apply { addProperty("t", type) }
            when (type) {
                1 -> t.addProperty("v", 0.toByte()); 2 -> t.addProperty("v", 0.toShort())
                3 -> t.addProperty("v", 0); 4 -> t.addProperty("v", 0L)
                5 -> t.addProperty("v", 0.0f); 6 -> t.addProperty("v", 0.0)
                7 -> t.add("v", JsonArray()); 8 -> t.addProperty("v", "")
                9 -> { t.add("v", JsonArray()); t.addProperty("itemType", 10); AppLogger.info("ListDebug", "新增的是 List(9) 标签, itemType=10, v=[]") }
                10 -> t.add("v", JsonObject()); 11 -> t.add("v", JsonArray())
                12 -> t.add("v", JsonArray())
            }
            parent.add(name, t)
            AppLogger.info("ListDebug", "新增后 parent.keys=${parent.keySet().joinToString(",") { it }}, 是否已添加=$name=${parent.has(name)}")
            if (editorVM.isTreeMode.value) {
                // 树形模式：重建树，新增的字段才会出现
                nbtTreeAdapter?.rebuild()
                AppLogger.info("ListDebug", "树形模式：已 rebuild")
            } else if (nbtAdapter?.data === parent) {
                nbtAdapter?.refreshKeys()
            } else {
                AppLogger.warn("ListDebug", "nbtAdapter.data !== parent，不刷新（parent 可能不是当前显示层）")
            }
            toast(getString(R.string.toast_created_item, name))
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

// ============================================
// 编辑值对话框（带自动填充）
// ============================================
fun MainActivity.showEditValueDialog(key: String, item: JsonObject, listElementInfo: Pair<JsonArray, Int>? = null) {
    val type = item.get("t").asInt
    if (type == 9 || type == 10) { toast(getString(R.string.toast_click_detail)); return }

    /*
     * 记下旧值，供审计用（2026-12-06）。
     *
     * 只记「改了 GameType」没有用 —— 用户要复现的是
     * 「把 GameType 从 1 改成 0」这个具体动作。
     */
    val oldValue = if (item.has("v")) {
        val v = item.get("v")
        if (v.isJsonArray) v.toString() else v.asString
    } else {
        ""
    }

    val input = EditText(this)
    input.setText(oldValue)

    var showAutocomplete = false
    var detectedType = "all"
    val parent = if (editorVM.pathStack.isNotEmpty()) editorVM.pathStack.peek() else ""
    val grandParent = if (editorVM.pathStack.size >= 2) editorVM.pathStack[editorVM.pathStack.size - 2] else ""

    if (key in listOf("Name", "id", "name", "Id", "AttributeName")) {
        detectedType = detectAutocompleteType(parent, grandParent)
        showAutocomplete = true
    }
    if ((type == 1 || type == 2) && key == "Id") {
        val dt = detectAutocompleteType(parent, grandParent)
        if (dt != "all") { detectedType = dt; showAutocomplete = true }
    }

    val builder = FontAlertDialog.DlgBuilder(this)
    builder.setTitle(getString(R.string.title_edit_type_key, getTypeName(type), key))

    if (showAutocomplete) {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(input)
        layout.addView(Button(this).apply {
            // 用「🔍 从列表选择」这类明确说法，而不是光秃秃的「选择」——
            // 玩家才知道这个按钮是干什么的
            text = getString(R.string.title_choose)
            isAllCaps = false
            setTextColor(ContextCompat.getColor(context, R.color.c_accent))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { showAutocompleteDialog(input, detectedType) }
        })
        builder.setView(layout)
    } else {
        builder.setView(input)
    }

    builder.setPositiveButton(getString(R.string.btn_save)) { _, _ ->
        /*
         * 改数据之前先记一步快照（2026-12-20）。
         * 撤销栈在 EditorViewModel 里，深度拷贝的是整个根对象。
         */
        editorVM.pushUndo()
        try {
            val value = input.text.toString().trim()
            when (type) {
                1 -> {
                    val b = value.toInt()
                    if (b < Byte.MIN_VALUE || b > Byte.MAX_VALUE)
                        throw IllegalArgumentException(getString(R.string.msg_value_out_of_range, "Byte", "-128", "127"))
                    item.addProperty("v", b.toByte())
                }
                2 -> {
                    val s = value.toInt()
                    if (s < Short.MIN_VALUE || s > Short.MAX_VALUE)
                        throw IllegalArgumentException(getString(R.string.msg_value_out_of_range, "Short", "-32768", "32767"))
                    item.addProperty("v", s.toShort())
                }
                3 -> item.addProperty("v", value.toInt())
                4 -> item.addProperty("v", value.toLong())
                5, 6 -> item.addProperty("v", value.toDouble())
                8 -> item.addProperty("v", value)
                7, 11, 12 -> item.add("v", JsonParser.parseString(value).asJsonArray)
            }
            // List 元素编辑：把新值写回原数组，避免树形模式下临时 wrapper 丢失数据
            listElementInfo?.let { (arr, idx) ->
                val newV = item.get("v")
                if (newV != null && idx >= 0 && idx < arr.size()) {
                    arr.set(idx, newV)
                }
            }

            /*
             * 审计：记「改了什么」（2026-12-06）。
             *
             * 除了字段名，还要带上**在哪个路径下**：
             * 同一个 key 在 level.dat 里可能出现很多次（比如玩家物品里的
             * `Name`、村庄里的 `Name`），只写字段名用户根本认不出是哪一个。
             *
             * 路径取 editorVM.pathStack —— 它是「用户当前所在的那一层」，
             * 比自己去翻 JSON 树可靠。
             */
            run {
                val path = buildList {
                    addAll(editorVM.pathStack)
                }.filterNotNull().filter { it.isNotBlank() }.joinToString(" / ")
                val newValue = item.get("v")?.let {
                    if (it.isJsonArray) it.toString() else it.asString
                } ?: ""
                val where = listOfNotNull(
                    editorVM.currentTargetKey.value?.takeIf { it.isNotBlank() },
                    path.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                AuditLog.record(
                    this,
                    getString(R.string.audit_edit_value),
                    key,
                    buildString {
                        append(oldValue).append(" → ").append(newValue)
                        if (where.isNotBlank()) append("  @ ").append(where)
                    },
                )
            }

            refreshAfterEdit()
        } catch (e: Exception) { toast(getString(R.string.err_save_failed, e.message)) }
    }.show()
}

fun getTypeName(t: Int): String = when (t) {
    1 -> "Byte"; 2 -> "Short"; 3 -> "Int"; 4 -> "Long"; 5 -> "Float"; 6 -> "Double"
    7 -> "ByteArray"; 8 -> "String"; 11 -> "IntArray"; 12 -> "LongArray"; else -> "?"
}

// ============================================
// 数组分页
// ============================================
fun MainActivity.showArrayPaginationDialog(key: String, arr: JsonArray) {
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(50, 30, 50, 0)
    }
    layout.addView(TextView(this).apply {
        text = getString(R.string.text_huge_array_detected, arr.size()); textSize = 16f
    })
    val etStart = EditText(this).apply {
        hint = getString(R.string.hint_start_0); inputType = InputType.TYPE_CLASS_NUMBER; setText("0")
    }
    val etCount = EditText(this).apply {
        hint = getString(R.string.hint_count_200); inputType = InputType.TYPE_CLASS_NUMBER; setText("200")
    }
    layout.addView(etStart); layout.addView(etCount)

    if (key == "colors" && arr.size() >= 16384) {
        layout.addView(Button(this).apply {
            text = getString(R.string.text_import_map_images)
            setOnClickListener {
                currentTargetMapArray = arr

                mapImageLauncher.launch(arrayOf("image/*"))
            }
        })
    }
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_manage, key)).setView(layout)
        .setPositiveButton(getString(R.string.btn_view_and_edit_clips)) { _, _ ->
            try {
                var s = etStart.text.toString().toInt()
                var c = etCount.text.toString().toInt()
                if (s < 0) s = 0; if (c > 2000) c = 2000
                if (s + c > arr.size()) c = arr.size() - s
                showSubArrayEditDialog(arr, s, c)
            } catch (_: NumberFormatException) { toast(getString(R.string.toast_invalid_number)) }
        }.setNegativeButton(getString(R.string.btn_close), null).show()
}

private fun MainActivity.showSubArrayEditDialog(original: JsonArray, start: Int, count: Int) {
    val sb = StringBuilder("[")
    for (i in 0..<count) { sb.append(original[start + i]); if (i < count - 1) sb.append(",") }
    sb.append("]")
    val input = EditText(this).apply { setText(sb.toString()) }
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_edit_range, start, start + count - 1)).setView(input)
        .setPositiveButton(getString(R.string.btn_save)) { _, _ ->
            try {
                val parsed = JsonParser.parseString(input.text.toString())
                if (!parsed.isJsonArray || parsed.asJsonArray.size() != count) {
                    toast(getString(R.string.toast_count_mismatch)); return@setPositiveButton
                }
                for (i in 0..<count) original[start + i] = parsed.asJsonArray[i]
                refreshAfterEdit(); toast(getString(R.string.toast_saved))
            } catch (e: Exception) { toast(getString(R.string.err_format, e.message)) }
        }.setNegativeButton(getString(R.string.btn_cancel), null).show()
}

// ============================================
// NBT 搜索
// ============================================
fun MainActivity.showEditorSearchDialog() {
    val et = EditText(this).apply {
        hint = getString(R.string.text_search_key_or_translate)
        isSingleLine = true
        /*
         * 2026-12-28：搜索框重做。
         *  · 重新打开时带回上次搜索的内容（editorSearchQuery）
         *  · 键盘的回车 / 搜索键 = 确认搜索：应用筛选、关掉弹窗，
         *    内容留在 editorSearchQuery 里（换模式 / 刷新 adapter
         *    也不会丢）
         */
        setText(editorSearchQuery ?: "")
        setSelection(text.length)
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    // 树形 / 列表两种模式都支持搜索
    fun applyFilter(q: String?) {
        if (editorVM.isTreeMode.value) nbtTreeAdapter?.filter(q)
        else nbtAdapter?.filter(q)
    }

    fun commitSearch() {
        val q = et.text.toString()
        editorSearchQuery = q.takeIf { it.isNotBlank() }
        applyFilter(editorSearchQuery)
    }

    val dialog = FontAlertDialog.DlgBuilder(this)
        .setTitle(getString(R.string.title_search_nbt_data))
        .setView(et)
        .setPositiveButton(getString(R.string.btn_close), null)
        .setNeutralButton(getString(R.string.btn_clear)) { _, _ ->
            editorSearchQuery = null
            applyFilter(null)
            et.setText("")
        }
        .create()

    et.setOnEditorActionListener { _, actionId, event ->
        val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
            event.action == KeyEvent.ACTION_DOWN
        if (enter || actionId == EditorInfo.IME_ACTION_SEARCH ||
            actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
            commitSearch()
            // 关掉软键盘再关弹窗
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?)
                ?.hideSoftInputFromWindow(et.windowToken, 0)
            dialog.dismiss()
            true
        } else false
    }

    et.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) {}
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {
            editorSearchQuery = s.toString().takeIf { it.isNotBlank() }
            applyFilter(editorSearchQuery)
        }
    })
    dialog.setOnShowListener {
        et.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager?)
            ?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
    }
    dialog.show()
}

// ============================================
// 视图选项
// ============================================
fun MainActivity.showViewOptionsDialog() {
    val items = arrayOf(getString(R.string.mode_raw), getString(R.string.mode_raw_trans), getString(R.string.mode_smart), getString(R.string.mode_simple))
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_view_mode))
        .setSingleChoiceItems(items, editorVM.viewMode.value) { d, which ->
            editorVM.setViewMode(which)
            prefs?.edit { putInt("view_mode", which) }
            nbtAdapter?.setViewMode(which); nbtTreeAdapter?.setViewMode(which)
            d.dismiss(); toast(getString(R.string.toast_mode_changed))
        }.show()
}

// ============================================
// 按名称打开 Key
// ============================================
fun MainActivity.showOpenByKeyDialog() {
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(50, 40, 50, 20)
    }
    layout.addView(TextView(this).apply { text = getString(R.string.text_open_nbt_by_name_hint) })
    val etKey = EditText(this); layout.addView(etKey)
    val cbHex = CheckBox(this).apply { text = getString(R.string.title_hex_16_hexadecimal_mode) }; layout.addView(cbHex)
    FontAlertDialog.DlgBuilder(this).setTitle(getString(R.string.title_open_nbt_by_name)).setView(layout)
        .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
            val input = etKey.text.toString()
            if (input.isEmpty()) { toast(getString(R.string.toast_input_cannot_be_empty)); return@setPositiveButton }
            worldVM.loadCustomKey(input, cbHex.isChecked)
        }.setNegativeButton(getString(R.string.btn_cancel), null).show()
}

// ============================================
// 应用信息
// ============================================
@Suppress("DEPRECATION")
fun MainActivity.showAppInfoDialog() {
    val dialogView = layoutInflater.inflate(R.layout.dialog_app_info, null, false)

    /*
     * 按钮样式固化（2026-12-01）。
     *
     * ⚠️ 必须在 show() **之前**做：show() 之后第一帧就会画出来，
     *    再改 background 会闪一下。
     *
     * 关闭（默认）时不动任何按钮，只靠布局里的 padding 修正防裁字；
     * 打开时才把按钮套回原样式。
     */
    if (ButtonStyles.isForcePlain(this)) {
        ButtonStyles.rememberThenApplyAll(dialogView)
    }

    val dialog = FontAlertDialog.DlgBuilder(this).setView(dialogView).create()
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    dialog.show()

    // 宽度固定 85%，高度按内容自适应但**不超过屏幕 85%** —— 否则内容一多
    // 就会超出屏幕，底部的选项既看不到也点不到（布局根节点是 ScrollView，
    // 有了高度上限才能真正滚动起来）。
    val metrics = resources.displayMetrics
    val winWidth = (metrics.widthPixels * 0.85).toInt()
    val maxHeight = (metrics.heightPixels * 0.85).toInt()
    dialog.window?.let { w ->
        // 先按不限高测量一次内容高度，再取「内容高」与「上限」的较小值
        dialogView.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(winWidth, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        )
        val contentHeight = dialogView.measuredHeight
        val targetHeight = if (contentHeight in 1 until maxHeight) contentHeight else maxHeight
        w.setLayout(winWidth, targetHeight)
    }

    // 展开/收起时重新计算高度，保证内容变化后依然可滚动
    fun remeasure() {
        dialogView.post {
            dialog.window?.let { w ->
                dialogView.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(winWidth, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
                )
                val h = dialogView.measuredHeight
                w.setLayout(winWidth, if (h in 1 until maxHeight) h else maxHeight)
            }
        }
    }

    /*
     * 版本号（2026-12-21）。
     *
     * 布局里原来写死 "1.0.4"，每次发版都要记得改，漏一次就显示旧版本。
     * 现在直接读 PackageManager 的 versionName，永远和 APK 一致。
     */
    dialogView.findViewById<TextView?>(R.id.tv_app_version)?.text = try {
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageInfo(packageName, 0)
        info.versionName ?: ""
    } catch (_: Throwable) {
        ""
    }

    /*
     * 帮助项（2026-12-21）。
     *
     * 位置在「设置」和「关于」之间，行为和它们一致：点一下就地展开。
     * 内容暂时只有一句占位说明 —— 用户要求先把入口留出来。
     */
    val helpHeader = dialogView.findViewById<LinearLayout?>(R.id.layout_help_header)
    val helpContent = dialogView.findViewById<TextView?>(R.id.tv_help_content)
    val helpExpand = dialogView.findViewById<TextView?>(R.id.tv_help_expand)
    helpHeader?.setOnClickListener {
        helpContent?.let {
            it.isVisible = !it.isVisible
            helpExpand?.text = if (it.isVisible) "▲" else "▼"
            remeasure()
        }
    }

    val aboutHeader = dialogView.findViewById<LinearLayout?>(R.id.layout_about_header)
    val aboutContent = dialogView.findViewById<TextView?>(R.id.tv_about_content)
    val aboutExpand = dialogView.findViewById<TextView?>(R.id.tv_about_expand)
    aboutContent?.let {
        it.text = Html.fromHtml(getString(R.string.msg_about_content_full).replace("\n", "<br>"))
        it.movementMethod = LinkMovementMethod.getInstance()
    }
    /*
     * 更新相关控件（2026-12-21），跟着「关于」一起展开。
     *
     * 放这里而不是单开一页：更新是低频操作，和「关于」同属
     * 「这个应用本身」的范畴。用户找版本号时顺手就能看到。
     */
    val updateRow = dialogView.findViewById<android.view.View?>(R.id.layout_update_row)
    val autoUpdateRow = dialogView.findViewById<android.view.View?>(R.id.layout_auto_update)
    val btnCheckUpdate = dialogView.findViewById<TextView?>(R.id.btn_check_update)
    val cbAutoUpdate = dialogView.findViewById<android.widget.CheckBox?>(R.id.cb_auto_update)

    cbAutoUpdate?.isChecked = prefs?.getBoolean("update_auto_check", true) ?: true
    cbAutoUpdate?.setOnCheckedChangeListener { _, checked ->
        prefs?.edit()?.putBoolean("update_auto_check", checked)?.apply()
    }
    btnCheckUpdate?.setOnClickListener {
        UpdateUi.check(this, lifecycleScope, manual = true) { src, ver ->
            UpdateUi.downloadAndInstall(this, lifecycleScope, src, ver)
        }
    }

    aboutHeader?.setOnClickListener {
        aboutContent?.let {
            it.isVisible = !it.isVisible
            aboutExpand?.text = if (it.isVisible) "▲" else "▼"
            // 更新控件跟着一起显隐
            val v = if (it.isVisible) android.view.View.VISIBLE else android.view.View.GONE
            updateRow?.visibility = v
            autoUpdateRow?.visibility = v
            remeasure()
        }
    }

    val settingsHeader = dialogView.findViewById<LinearLayout?>(R.id.layout_settings_header)
    val settingsContent = dialogView.findViewById<LinearLayout?>(R.id.layout_settings_content)
    val settingsExpand = dialogView.findViewById<TextView?>(R.id.tv_settings_expand)
    settingsHeader?.setOnClickListener {
        settingsContent?.let {
            it.isVisible = !it.isVisible
            settingsExpand?.text = if (it.isVisible) "▲" else "▼"
            remeasure()
        }
    }

    // ============================================
    // 设置分类标签栏：外观 / 编辑器 / 数据 / 高级
    // ============================================
    // 每个分类是一个独立的 LinearLayout 页面，切换只改可见性。
    // 所有控件仍在这棵 View 树里，findViewById 照常能取到，
    // 所以下面各段的绑定代码不用改，也不会因为切换标签而失效。
    // 供配色区回调：主题变更后重刷标签栏颜色（2026-11-02）
    var refreshSettingsTabs: (() -> Unit)? = null

    run {
        class Tab(val tabId: Int, val pageId: Int)

        val tabs = listOf(
            Tab(R.id.tab_settings_appearance, R.id.page_settings_appearance),
            Tab(R.id.tab_settings_editor, R.id.page_settings_editor),
            Tab(R.id.tab_settings_data, R.id.page_settings_data),
            Tab(R.id.tab_settings_advanced, R.id.page_settings_advanced),
            Tab(R.id.tab_settings_debug, R.id.page_settings_debug),
        )

        // 标签栏配色走色槽，跟随主题（2026-11-02）
        fun slotColor(key: String, fallback: Int): Int {
            val p = prefs ?: return fallback
            val ctx = dialogView.context
            val slot = yhjmew.nibnya.util.ColorSlots.build(ctx).firstOrNull { it.key == key }
                ?: return fallback
            return yhjmew.nibnya.util.ColorScheme.value(
                p, slot, yhjmew.nibnya.util.ColorScheme.isNight(ctx),
            )
        }
        fun accentNow() = slotColor("c_accent",
            ContextCompat.getColor(dialogView.context, R.color.nbt_key))
        fun dimNow() = slotColor("c_tab_unselected",
            ContextCompat.getColor(dialogView.context, R.color.tab_bar_text))
        fun selectedBgNow() = slotColor("c_tab_selected",
            ContextCompat.getColor(dialogView.context, R.color.tab_bar_selected_bg))

        fun selectTab(current: Tab) {
            tabs.forEach { tab ->
                val tv = dialogView.findViewById<TextView?>(tab.tabId)
                val page = dialogView.findViewById<View?>(tab.pageId)
                val on = tab == current
                page?.isVisible = on
                tv?.let {
                    it.setTextColor(if (on) accentNow() else dimNow())
                    it.setTypeface(
                        AppFont.styledOf(
                            it.context,
                            if (on) android.graphics.Typeface.BOLD
                            else android.graphics.Typeface.NORMAL
                        )
                    )
                    it.setBackgroundColor(
                        if (on) selectedBgNow() else android.graphics.Color.TRANSPARENT
                    )
                }
            }
            // 高度按当前页重算：外观只有两项、编辑器很长，不重算会留一大块空白
            remeasure()
        }

        /*
         * 记录「打开了设置」（2026-12-06）。
         *
         * 只记打开，不记每个标签的切换：
         * 用户翻标签找东西很频繁，逐条记会把真正有价值的
         * 「改了什么」淹掉。审计的价值在信噪比，不在覆盖率。
         */
        AuditLog.record(this, getString(R.string.audit_open_settings))

        // 默认停在「外观」
        var currentTab = tabs.first()
        selectTab(currentTab)
        tabs.forEach { tab ->
            dialogView.findViewById<View?>(tab.tabId)?.setOnClickListener {
                currentTab = tab
                selectTab(tab)
            }
        }

        // 暴露给配色区：主题变更后重刷标签栏颜色
        refreshSettingsTabs = {
            selectTab(currentTab)
        }
    }

    // ============================================
    // 地图渲染设置（编辑器页底部）
    // ============================================
    // 控件写在 dialog_app_info.xml 里（每项一行：标签 + Spinner + 自定义），
    // 这里只做绑定。数值项复用 bindPresetSpinner，与「并发线程数」同一套交互。
    MapSettingsUi.build(this, dialogView) {
        // 描边开关改完后让地图立刻重绘。MapSession 里已经挂了 mask，
        // 是否绘制由 MapView 的布尔值决定，所以不需要重开地图页。
        mapPage?.applyBoundary()
        // 提示位置 / 停留时间同理：只是控件的 LayoutParams 与延迟，
        // 不需要重建 session。之前漏了这一句，改完必须退出 App 才生效。
        mapPage?.applyStatusSettings()
    }

    // ---- 操作记录（U8，2026-12-05）----
    run {
        val act = this@showAppInfoDialog
        val sw = dialogView.findViewById<android.widget.Switch?>(R.id.sw_audit_enabled)
        val tvSize = dialogView.findViewById<TextView?>(R.id.tv_audit_size)

        /** 把当前占用刷到描述行。 */
        fun refreshSize() {
            val bytes = AuditLog.sizeBytes()
            tvSize?.text = getString(R.string.audit_size, formatBytesForAudit(bytes))
        }

        sw?.isChecked = AuditLog.isEnabled(act)
        refreshSize()

        sw?.setOnCheckedChangeListener { _, checked ->
            AuditLog.setEnabled(act, checked)
            /*
             * 打开后**立刻记一笔**。
             *
             * 理由：用户看到「已打开」，但接下来什么操作都没做就去反馈问题，
             * 打开时那份空的记录会让人以为功能坏了。留一行标记，
             * 也能在报告里看出「记录是从这个时刻开始的」。
             */
            if (checked) {
                AuditLog.record(act, getString(R.string.audit_enabled_mark))
            }
            refreshSize()
        }

        dialogView.findViewById<Button?>(R.id.btn_audit_view)?.setOnClickListener {
            val body = AuditLog.readAll()
            if (body.isBlank()) {
                toast(getString(R.string.msg_audit_empty))
                return@setOnClickListener
            }
            /*
             * 复用日志弹窗：它已经有滚动到底、搜索、上一条/下一条、
             * 底栏保存 —— 再写一个专用查看器纯属重复。
             */
            showLogDialog(
                title = getString(R.string.title_audit_view),
                detail = body,
                cancelText = getString(R.string.btn_close),
            )
        }

        dialogView.findViewById<Button?>(R.id.btn_audit_export)?.setOnClickListener {
            val body = AuditLog.readAll()
            if (body.isBlank()) {
                toast(getString(R.string.msg_audit_empty))
                return@setOnClickListener
            }
            showSaveLogsDialog(logsProvider = { AuditLog.readAll() })
        }

        dialogView.findViewById<Button?>(R.id.btn_audit_clear)?.setOnClickListener {
            FontAlertDialog.DlgBuilder(act)
                .setTitle(getString(R.string.title_audit_clear))
                .setMessage(getString(R.string.msg_audit_clear))
                .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                    AuditLog.clear()
                    refreshSize()
                    toast(getString(R.string.toast_audit_cleared))
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }
    }

    // ---- 会话保留（2026-12-03）----
    run {
        val cb = dialogView.findViewById<android.widget.CheckBox?>(R.id.cb_keep_session)
        cb?.isChecked = SessionPrefs.keepSession(this)
        cb?.setOnCheckedChangeListener { _, checked ->
            SessionPrefs.setKeepSession(this, checked)
            /*
             * 只改设置，**不动已有副本**（2026-12-20 改）。
             *
             * 和「保留地图工作副本」同一个理由：用户原话是
             * 「关闭勾选复选框不应该被随着清除，而是应该得点击那个清理
             * 副本按钮的」。复选框只表达「以后要不要留」，
             * 删除交给带确认框的按钮。
             */
            if (!checked) {
                toast(getString(R.string.toast_session_off))
            } else {
                /*
                 * 打开时说明「什么时候能看到效果」（2026-12-07）。
                 *
                 * 用户反馈：勾上之后去加载存档，什么提示都没有，
                 * 不知道有没有生效。
                 *
                 * 原因是这个功能的效果是「第二次打开变快」——
                 * 第一次加载本来就没有可复用的副本，自然什么都不发生。
                 * 必须把这一点讲清楚，否则用户会以为开关坏了。
                 */
                toast(getString(R.string.toast_session_on))
            }
        }
    }

    // ---- 地图缓存（2026-12-16 合并）----
    //
    // 原来这里只管「瓦片磁盘缓存」，另有一套统计我在「编辑器」页里
    // 加过（工作副本 / 临时文件）。两处都在说「地图占了多少磁盘」，
    // 数字还不一样 —— 用户只会更困惑。现在统一到这里：
    //   开关：瓦片写入磁盘 / 保留工作副本
    //   统计：瓦片 + 工作副本 + 临时
    //   清理：两个按钮，代价不同
    run {
        val act = this@showAppInfoDialog
        val cbTile = dialogView.findViewById<android.widget.CheckBox?>(R.id.cb_tile_disk_cache)
        val cbKeep = dialogView.findViewById<android.widget.CheckBox?>(R.id.cb_map_keep_copies)
        val tvSize = dialogView.findViewById<TextView?>(R.id.tv_tile_cache_size)
        val btnClearTiles = dialogView.findViewById<Button?>(R.id.btn_tile_cache_clear)
        val btnClearWorks = dialogView.findViewById<Button?>(R.id.btn_map_clear_works)

        val worksRoot = worldVM.worksDir(act)

        /**
         * 统计并刷新显示。
         *
         * 要遍历目录，务必在 IO 线程里跑 —— 瓦片多的时候
         * 几万个文件，主线程数一遍就是几百毫秒的卡顿。
         */
        fun refresh() {
            tvSize?.text = getString(R.string.map_cache_measuring)
            Thread {
                val b = MapCacheInfo.measure(act, worksRoot)
                runOnUiThread {
                    tvSize?.text = getString(
                        R.string.map_cache_detail_fmt,
                        MapCacheInfo.format(b.tiles),
                        MapCacheInfo.format(b.workCopies),
                        MapCacheInfo.format(b.tempLevelDat),
                    )
                    // 没有内容时禁用，避免误点后什么都没发生
                    btnClearTiles?.isEnabled = b.tiles > 0
                    btnClearTiles?.alpha = if (b.tiles > 0) 1f else 0.4f
                    btnClearWorks?.isEnabled = b.workCopies > 0
                    btnClearWorks?.alpha = if (b.workCopies > 0) 1f else 0.4f
                }
            }.start()
        }

        // ── 瓦片写入磁盘 ──
        cbTile?.isChecked = MapSettings.diskCacheEnabled(act)
        cbTile?.setOnCheckedChangeListener { _, checked ->
            MapSettings.setDiskCacheEnabled(act, checked)
            /*
             * 不重建界面：开关只影响「下次生成瓦片时写不写磁盘」，
             * 当前已经画出来的图不受影响。下次进地图页自然生效。
             */
            val msg = getString(if (checked) R.string.tile_cache_on else R.string.tile_cache_off)
            Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
            refresh()
        }

        // ── 保留地图工作副本 ──
        cbKeep?.isChecked = MapSettings.keepMapCopies(act)
        cbKeep?.setOnCheckedChangeListener { _, checked ->
            /*
             * 只改设置，**不动已有副本**（2026-12-20 改）。
             *
             * 用户原话：「当我关闭勾选复选框的保存世界副本不应该被随着清除，
             * 而是应该得点击那个清理副本按钮的」。
             *
             * 原来这里是「关掉就顺手清空」。那样有两个问题：
             *   1. 用户只是想「以后别保留了」，却当场丢掉了还能用的副本
             *   2. 清空是不可撤销的，而复选框本身是可撤销的 ——
             *      点错了就没法恢复，只能重新全量复制
             *
             * 现在复选框只表达「以后要不要留」，真正删除由下面那个
             * 「清理工作副本」按钮负责，那里有确认框。
             */
            MapSettings.setKeepMapCopies(act, checked)
            val msg = getString(
                if (checked) R.string.toast_keep_copies_on
                else R.string.toast_keep_copies_off
            )
            Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
            refresh()
        }

        // ── 清理瓦片（代价小）──
        btnClearTiles?.setOnClickListener {
            FontAlertDialog.DlgBuilder(act)
                .setTitle(getString(R.string.map_btn_clear_tiles))
                .setMessage(getString(R.string.tile_cache_clear_confirm_hint))
                .setPositiveButton(getString(R.string.btn_clear)) { _, _ ->
                    Thread {
                        val before = MapCacheInfo.measure(act, worksRoot).tiles
                        MapCacheInfo.clearTiles(worksRoot)
                        runOnUiThread {
                            Toast.makeText(
                                act,
                                if (before > 0)
                                    getString(R.string.map_cache_cleared, MapCacheInfo.format(before))
                                else getString(R.string.map_cache_nothing),
                                Toast.LENGTH_SHORT,
                            ).show()
                            refresh()
                        }
                    }.start()
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }

        // ── 清理工作副本（代价大：下次要重新全量复制）──
        btnClearWorks?.setOnClickListener {
            FontAlertDialog.DlgBuilder(act)
                .setTitle(getString(R.string.map_cache_confirm_works_title))
                .setMessage(getString(R.string.map_cache_confirm_works_msg))
                .setPositiveButton(getString(R.string.btn_ok)) { _, _ ->
                    Thread {
                        val before = MapCacheInfo.measure(act, worksRoot).workCopies
                        MapCacheInfo.clearWorkCopies(worksRoot)
                        runOnUiThread {
                            Toast.makeText(
                                act,
                                if (before > 0)
                                    getString(R.string.map_cache_cleared, MapCacheInfo.format(before))
                                else getString(R.string.map_cache_nothing),
                                Toast.LENGTH_SHORT,
                            ).show()
                            refresh()
                        }
                    }.start()
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }

        refresh()
    }

    // ---- 字体（U7，2026-12-07 改为行内展开）----
    run {
        val act = this@showAppInfoDialog
        val row = dialogView.findViewById<android.view.View?>(R.id.layout_app_font)
        val tvValue = dialogView.findViewById<TextView?>(R.id.tv_app_font_value)
        val listBox = dialogView.findViewById<LinearLayout?>(R.id.layout_font_list)

        fun currentLabel(): String {
            val id = AppFont.selectedId(act)
            if (id == AppFont.FONT_SYSTEM) return getString(R.string.font_system)
            val p = AppFont.customPath(act)
            return if (p.isNotBlank()) java.io.File(p).nameWithoutExtension
                   else getString(R.string.font_system)
        }

        fun refreshFontValue() {
            tvValue?.text = currentLabel()
        }

        /**
         * 重建展开区。
         *
         * ## 为什么要「整块重建」而不是原地改状态
         * 切换 / 卸载字体后，每一行的「✓」位置、颜色、可用状态都可能变。
         * 逐个控件去同步既啰嗦又容易漏 —— 这正是之前「卸载后有的地方
         * 还显示旧字体」的根因之一。直接 removeAllViews 重来，状态一定对。
         */
        fun rebuildList() {
            val box = listBox ?: return
            box.removeAllViews()

            val density = act.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()

            val installed = AppFont.installedFonts(act)
            val currentPath = AppFont.customPath(act)
            val currentId = AppFont.selectedId(act)

            /**
             * 加一行。
             *
             * @param onDelete 非空时在右侧显示「删除」，各自独立于行点击 ——
             *                 之前整行都是「切换」，想删还得再进一层弹窗勾选，
             *                 完全是多余的一步（用户明确吐槽过）。
             */
            fun addRow(
                label: String,
                selected: Boolean,
                onDelete: (() -> Unit)? = null,
                onClick: () -> Unit,
            ) {
                val ctx: android.content.Context = act
                val line = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                }

                line.addView(TextView(ctx).apply {
                    text = if (selected) "✓" else ""
                    textSize = 14f
                    setTextColor(ContextCompat.getColor(ctx, R.color.c_accent))
                    setPadding(0, 0, dp(6), 0)
                    AppFont.apply(this)
                })

                line.addView(TextView(ctx).apply {
                    text = label
                    textSize = 14f
                    setTextColor(
                        ContextCompat.getColor(
                            ctx,
                            if (selected) R.color.c_accent else R.color.app_text_primary
                        )
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                    AppFont.apply(this)
                })

                if (onDelete != null) {
                    line.addView(TextView(ctx).apply {
                        text = getString(R.string.font_delete_short)
                        textSize = 13f
                        setTextColor(ContextCompat.getColor(ctx, R.color.c_danger))
                        setPadding(dp(12), dp(4), dp(4), dp(4))
                        AppFont.apply(this)
                        setOnClickListener { onDelete() }
                    })
                }

                line.setOnClickListener { onClick() }
                box.addView(line)
            }

            // ① 跟随系统
            addRow(
                label = getString(R.string.font_system),
                selected = currentId == AppFont.FONT_SYSTEM,
            ) {
                /*
                 * 只清「选择」，**不删文件**（2026-12-07）。
                 * 用户可能只是暂时想回到系统字体，过两天又想换回来。
                 * 删文件是不可逆的，不该替他做这个决定。
                 */
                AppFont.setSelectedId(act, AppFont.FONT_SYSTEM)
                AppFont.invalidateCache()
                refreshFontValue()
                rebuildList()
                toast(getString(R.string.font_applied))
                act.recreateForFont()
            }

            // ② 每个已导入的字体
            installed.forEach { f ->
                val isCurrent = currentId != AppFont.FONT_SYSTEM &&
                    currentPath == f.absolutePath
                addRow(
                    label = AppFont.displayNameOf(f),
                    selected = isCurrent,
                    onDelete = {
                        FontAlertDialog.DlgBuilder(act)
                            .setTitle(getString(R.string.font_delete_title))
                            .setMessage(getString(R.string.font_delete_confirm, AppFont.displayNameOf(f)))
                            .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                                val wasCurrent = AppFont.customPath(act) == f.absolutePath
                                val ok = try { f.delete() } catch (_: Throwable) { false }
                                if (!ok) {
                                    toast(getString(R.string.font_delete_failed))
                                    return@setPositiveButton
                                }
                                if (wasCurrent) {
                                    // 删的正是当前用的 → 退回系统字体
                                    AppFont.setSelectedId(act, AppFont.FONT_SYSTEM)
                                    AppFont.setCustomPath(act, "")
                                }
                                AppFont.invalidateCache()
                                refreshFontValue()
                                rebuildList()
                                toast(getString(R.string.font_deleted_one))
                                if (wasCurrent) act.recreateForFont()
                            }
                            .setNegativeButton(getString(R.string.btn_cancel), null)
                            .show()
                    },
                ) {
                    AppFont.setSelectedId(act, AppFont.FONT_CUSTOM)
                    AppFont.setCustomPath(act, f.absolutePath)
                    refreshFontValue()
                    rebuildList()
                    toast(getString(R.string.font_applied))
                    act.recreateForFont()
                }
            }

            // ③ 导入
            addRow(getString(R.string.font_import), false) {
                fontPickLauncher.launch(arrayOf("*/*"))
            }
        }

        refreshFontValue()

        row?.setOnClickListener {
            val box = listBox ?: return@setOnClickListener
            if (box.visibility == android.view.View.VISIBLE) {
                box.visibility = android.view.View.GONE
            } else {
                rebuildList()
                box.visibility = android.view.View.VISIBLE
            }
        }
    }

    // ---- 按钮样式（2026-12-01）----
    run {
        val sw = dialogView.findViewById<android.widget.Switch?>(R.id.sw_button_style)
        val desc = dialogView.findViewById<TextView?>(R.id.tv_button_style_desc)

        fun refreshDesc() {
            val on = ButtonStyles.isForcePlain(this)
            desc?.text = getString(
                if (on) R.string.setting_button_style_desc_on
                else R.string.setting_button_style_desc_off
            )
        }

        sw?.isChecked = ButtonStyles.isForcePlain(this)
        refreshDesc()
        sw?.setOnCheckedChangeListener { _, checked ->
            ButtonStyles.setForcePlain(this, checked)
            refreshDesc()

            /*
             * 样式是在创建 View 时定下的，没法热更新到已经画出来的按钮上。
             *
             * 2026-12-01 用户要求：**先弹窗问**，不要默默重启。
             *
             * 为什么必须重启而不能重建弹窗：
             * 按钮的 background 是在 View 创建时设的，重建整个设置弹窗
             * 会丢当前标签页和滚动位置 —— 用户改的是一个开关，
             * 却要重新翻到那一页，体验更差。
             */
            FontAlertDialog.DlgBuilder(this)
                .setTitle(getString(R.string.title_restart_needed))
                .setMessage(getString(R.string.msg_restart_needed))
                .setPositiveButton(getString(R.string.btn_restart_now)) { d, _ ->
                    d.dismiss()
                    ButtonStyles.restartApp(this)
                }
                .setNegativeButton(getString(R.string.btn_later), null)
                .show()
        }
    }

    // ============================================
    // 配色（外观页底部，整块由代码构建）
    // ============================================
    // 色槽清单来自 ColorSlots 注册表，加一项不需要改布局。
    // 每次切标签 / 调完颜色都重建一次，保证显示的是当前值。
    dialogView.findViewById<LinearLayout?>(R.id.layout_color_settings)?.let { box ->
        prefs?.let { p ->
            fun rebuild() {
                ColorSettingsUi.build(this, p, box) {
                    // ⚠️ 必须 post 到下一帧再重建：
                    //    rebuild() 会 removeAllViews() 把整片列表销毁重建，
                    //    在点击回调里同步做，等于把正在派发事件的 View 抽走，
                    //    第二次点击会落到已分离的旧 View 上 —— 表现就是「只能点一次」。
                    box.post { rebuild() }
                    // 对话框自身跟着变（徽章圆底 / 顶部渐变）
                    ColorApplier.applyToDialogView(
                        dialogView, p, ColorScheme.isNight(this),
                        R.id.badge_settings_circle, R.id.badge_about_circle, R.id.badge_help_circle,
                    )
                    // 主页立刻刷成新颜色 —— 不用关对话框就能看到效果
                    // ⚠️ 之前漏了这行：改完要关掉对话框重进才生效（2026-11-02）
                    box.post { ColorApplier.apply(this, p) }
                    /*
                     * 再跑一遍强制简洁样式的按钮上色（2026-12-22）。
                     *
                     * ColorApplier.apply 只刷颜色，不重画 ButtonStyles 设的
                     * 背景 —— 撤销/重做/重新解析那三个按钮会留着换色前的
                     * 灰底，和已经变了色的其他按钮对不上。
                     */
                    box.post { applyPlainButtonStyles() }
                    // 设置页四个分类标签也要跟着换色（2026-11-02）
                    box.post { refreshSettingsTabs?.invoke() }
                    remeasure()
                }
            }
            rebuild()

            /*
             * 复选框 / 单选框换成我们自己的图形（2026-12-19）。
             *
             * 它们的方框由控件主题画，第三方主题或「强制简洁按钮样式」
             * 会把形状整个换掉。换成 ic_check_box* / ic_radio_* 之后
             * 任何主题下都一致。设置页这十几个控件一次扫完。
             */
            runCatching {
                val ctx = this@showAppInfoDialog
                fun slot(key: String, fallback: Int): Int {
                    val s = ColorSlots.build(ctx).firstOrNull { it.key == key }
                        ?: return ContextCompat.getColor(ctx, fallback)
                    return ColorScheme.value(p, s, ColorScheme.isNight(ctx))
                }
                CheckBoxStyler.applyToTree(
                    dialogView,
                    accent = slot("c_accent", R.color.c_accent),
                    dim = slot("c_tab_unselected", R.color.app_text_secondary),
                )
            }

            // 打开对话框时先按用户配色刷一遍（徽章圆底 / 顶部渐变）
            ColorApplier.applyToDialogView(
                dialogView, p, ColorScheme.isNight(this),
                R.id.badge_settings_circle, R.id.badge_about_circle, R.id.badge_help_circle,
            )
        }
    }

    // ① 文件操作多线程
    dialogView.findViewById<CheckBox?>(R.id.cb_dialog_multithread)?.let { cb ->
        cb.isChecked = prefs?.getBoolean("use_multithread", true) ?: true
        cb.setOnCheckedChangeListener { _, c ->
            worldVM.setUseMultiThread(c)
            prefs?.edit()?.putBoolean("use_multithread", c)?.apply()
            // 关闭多线程时，并发数选择失效（置灰）
            dialogView.findViewById<LinearLayout?>(R.id.layout_io_thread_count)?.alpha =
                if (c) 1f else 0.4f
        }
    }
    setupThreadCountSpinner(
        dialogView, R.id.sp_io_thread_count, R.id.layout_io_thread_count,
        prefKey = "io_thread_count",
        enabled = prefs?.getBoolean("use_multithread", true) ?: true,
        onChanged = { worldVM.setIoThreadCount(it) },
        customBtnId = R.id.btn_custom_io_thread_count
    )

    // ② 拼图生成多线程
    dialogView.findViewById<CheckBox?>(R.id.cb_dialog_puzzle_multithread)?.let { cb ->
        cb.isChecked = prefs?.getBoolean("puzzle_multithread", true) ?: true
        cb.setOnCheckedChangeListener { _, c ->
            mapVM.setPuzzleMultiThread(c)
            prefs?.edit()?.putBoolean("puzzle_multithread", c)?.apply()
            dialogView.findViewById<LinearLayout?>(R.id.layout_puzzle_thread_count)?.alpha =
                if (c) 1f else 0.4f
        }
    }
    setupThreadCountSpinner(
        dialogView, R.id.sp_puzzle_thread_count, R.id.layout_puzzle_thread_count,
        prefKey = "puzzle_thread_count",
        enabled = prefs?.getBoolean("puzzle_multithread", true) ?: true,
        onChanged = { mapVM.setPuzzleThreadCount(it) },
        customBtnId = R.id.btn_custom_puzzle_thread_count
    )

    // ③ 裁剪框最小尺寸（太小的框四个角把手会重叠，导致拖不动）
    bindPercentSpinner(
        sp = dialogView.findViewById(R.id.sp_puzzle_crop_min),
        presetPercent = listOf(8, 15, 25, 40),
        titleRes = R.string.title_crop_min_size,
        invalidMsgRes = R.string.msg_crop_min_invalid,
        currentPercent = (prefs?.getFloat("puzzle_crop_min", 0.25f) ?: 0.25f) * 100f,
        onApply = { pct ->
            prefs?.edit()?.putFloat("puzzle_crop_min", pct / 100f)?.apply()
        },
        customBtn = dialogView.findViewById(R.id.btn_custom_puzzle_crop_min)
    )

    // ⓪-1 运行模式选择器（行内展开，不弹窗）
    dialogView.findViewById<View?>(R.id.layout_exec_mode_row)?.let { row ->
        val valueTv = dialogView.findViewById<TextView?>(R.id.tv_exec_mode_value)
        val arrowTv = dialogView.findViewById<TextView?>(R.id.tv_exec_mode_arrow)
        val options = dialogView.findViewById<View?>(R.id.layout_exec_mode_options)
        val suBox = dialogView.findViewById<View?>(R.id.layout_su_template)

        fun modeLabel(key: String): String = when (key) {
            "root" -> getString(R.string.exec_mode_root)
            "shizuku" -> getString(R.string.exec_mode_shizuku)
            "normal" -> getString(R.string.exec_mode_normal)
            else -> getString(R.string.exec_mode_auto)
        }

        fun syncUi() {
            val selected = PrivilegedExec.selectedModePref(this)
            valueTv?.text = modeLabel(selected)
            // su 模板只在 ROOT 相关时显示（选了 root，或自动且真的检测到 root）
            val showSu = selected == "root" ||
                (selected == "auto" && PrivilegedExec.detectRoot(this))
            suBox?.isVisible = showSu
        }

        row.setOnClickListener {
            options?.let {
                it.isVisible = !it.isVisible
                arrowTv?.text = if (it.isVisible) "▲" else "▼"
                remeasure()
            }
        }

        fun pick(key: String) {
            prefs?.edit()?.putString(PrivilegedExec.PREF_EXEC_MODE, key)?.apply()
            // 立刻按新选择重新解析一次实际模式（可能降级）
            val resolved = PrivilegedExec.resolveMode(this, key)
            PrivilegedExec.setMode(resolved)
            worldVM.setUseShizuku(resolved != PrivilegedExec.Mode.NORMAL)
            options?.isVisible = false
            arrowTv?.text = "▼"
            syncUi()
            remeasure()
            toast(getString(R.string.status_root_ok).takeIf { resolved == PrivilegedExec.Mode.ROOT }
                ?: getString(R.string.status_shizuku_ok).takeIf { resolved == PrivilegedExec.Mode.SHIZUKU }
                ?: getString(R.string.status_no_privilege))
        }

        dialogView.findViewById<View?>(R.id.opt_exec_auto)?.setOnClickListener { pick("auto") }
        dialogView.findViewById<View?>(R.id.opt_exec_root)?.setOnClickListener { pick("root") }
        dialogView.findViewById<View?>(R.id.opt_exec_shizuku)?.setOnClickListener { pick("shizuku") }
        dialogView.findViewById<View?>(R.id.opt_exec_normal)?.setOnClickListener { pick("normal") }

        // su 预设：点一下直接把模板填进输入框并保存
        val suEt = dialogView.findViewById<android.widget.EditText?>(R.id.et_su_template)
        fun applyPreset(template: String) {
            suEt?.setText(template)
            prefs?.edit()?.putString(PrivilegedExec.PREF_SU_TEMPLATE, template)?.apply()
            // 立刻按新模板重新检测一次，让用户马上知道这个模板通不通
            val ok = PrivilegedExec.detectRoot(this)
            toast(getString(if (ok) R.string.toast_su_preset_ok else R.string.toast_su_preset_fail))
        }
        dialogView.findViewById<View?>(R.id.opt_su_plain)?.setOnClickListener {
            applyPreset("su -c {cmd}")
        }
        dialogView.findViewById<View?>(R.id.opt_su_zero)?.setOnClickListener {
            applyPreset("su -0 -c {cmd}")
        }
        dialogView.findViewById<View?>(R.id.opt_su_mount_master)?.setOnClickListener {
            applyPreset("su --mount-master -c {cmd}")
        }

        // su 模板输入
        dialogView.findViewById<android.widget.EditText?>(R.id.et_su_template)?.let { et ->
            et.setText(PrivilegedExec.suTemplate(this))

            et.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    val v = et.text.toString().trim()
                    if (PrivilegedExec.isTemplateValid(v)) {
                        prefs?.edit()?.putString(PrivilegedExec.PREF_SU_TEMPLATE, v)?.apply()
                    } else if (v.isNotEmpty()) {
                        toast(getString(R.string.msg_su_template_invalid))
                        et.setText(PrivilegedExec.suTemplate(this))
                    }
                }
            }
        }
        dialogView.findViewById<Button?>(R.id.btn_su_reset)?.setOnClickListener {
            prefs?.edit()?.putString(PrivilegedExec.PREF_SU_TEMPLATE, PrivilegedExec.DEFAULT_SU_TEMPLATE)?.apply()
            dialogView.findViewById<android.widget.EditText?>(R.id.et_su_template)
                ?.setText(PrivilegedExec.DEFAULT_SU_TEMPLATE)
        }

        syncUi()
    }

    // ⓪ 权限检查：点击立即检测，并把结果直接告诉用户
    dialogView.findViewById<Button?>(R.id.btn_check_permission_in_settings)?.setOnClickListener {
        // ⚠️ 按当前模式给出对应结论，不要一律说 Shizuku。
        //    root 用户看到「Shizuku 未运行」会非常困惑。
        val mode = PrivilegedExec.mode()
        val allFilesOk = android.os.Build.VERSION.SDK_INT < 30 ||
            try { android.os.Environment.isExternalStorageManager() } catch (_: Throwable) { false }

        // 目标目录：优先当前工作副本，否则用当前路径
        val targetDir = worldVM.currentWorkingDbPath?.let { java.io.File(it) }
            ?: java.io.File(worldVM.currentPath.value)

        // 真的往目标目录写一次，而不是只看「是否连接」
        val canWrite = try { worldVM.canShizukuWrite(targetDir) } catch (_: Throwable) { false }

        when (mode) {
            PrivilegedExec.Mode.ROOT -> {
                if (canWrite) {
                    toast(getString(R.string.toast_perm_root_ok))
                } else {
                    toast(getString(R.string.toast_root_unavailable))
                }
            }

            PrivilegedExec.Mode.SHIZUKU -> {
                val shizukuOk = try { worldVM.checkShizukuReady() } catch (_: Throwable) { false }
                when {
                    shizukuOk && !canWrite ->
                        // 连上了但写不了 —— 最常见是 HyperOS 的「USB 调试（安全设置）」没开
                        toast(getString(R.string.toast_shizuku_no_write))
                    shizukuOk && allFilesOk ->
                        toast(getString(R.string.toast_perm_all_granted))
                    shizukuOk ->
                        toast(getString(R.string.toast_perm_shizuku_only))
                    allFilesOk ->
                        toast(getString(R.string.toast_perm_files_only))
                    else -> {
                        toast(getString(R.string.toast_perm_none))
                        askAllFilesPermission(reason = null)
                    }
                }
            }

            else -> {
                // 正常模式：只能靠「所有文件访问」写公共目录
                if (allFilesOk) toast(getString(R.string.toast_perm_files_only))
                else {
                    toast(getString(R.string.toast_perm_none))
                    askAllFilesPermission(reason = null)
                }
            }
        }
    }

    // ⑤ 拼图命名前缀
    dialogView.findViewById<android.widget.EditText?>(R.id.et_puzzle_prefix)?.let { et ->
        et.setText(prefs?.getString("puzzle_prefix", "") ?: "")
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                prefs?.edit()?.putString("puzzle_prefix", s?.toString() ?: "")?.apply()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    // ⑥ 潜影盒颜色（17 色，与游戏一致）
    dialogView.findViewById<Spinner?>(R.id.sp_shulker_color)?.let { sp ->
        val ids = SHULKER_COLORS
        val labels = listOf(
            getString(R.string.color_pink), getString(R.string.color_white),
            getString(R.string.color_orange), getString(R.string.color_magenta),
            getString(R.string.color_light_blue), getString(R.string.color_yellow),
            getString(R.string.color_lime), getString(R.string.color_gray),
            getString(R.string.color_light_gray), getString(R.string.color_cyan),
            getString(R.string.color_purple), getString(R.string.color_blue),
            getString(R.string.color_brown), getString(R.string.color_green),
            getString(R.string.color_red), getString(R.string.color_black),
            getString(R.string.color_undyed)
        )
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).also {
            it.setDropDownViewResource(R.layout.item_spinner_dropdown)
        }
        val saved = prefs?.getString("shulker_color", "pink_shulker_box") ?: "pink_shulker_box"
        val idx = ids.indexOfFirst { it == saved }
        sp.setSelection(if (idx >= 0) idx else 0, false)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                prefs?.edit()?.putString("shulker_color", ids[pos])?.apply()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    // ④ 每次生成前是否询问是否调整裁剪
    dialogView.findViewById<CheckBox?>(R.id.cb_puzzle_ask_crop)?.let { cb ->
        cb.isChecked = prefs?.getBoolean("puzzle_ask_crop", true) ?: true
        cb.setOnCheckedChangeListener { _, c ->
            prefs?.edit()?.putBoolean("puzzle_ask_crop", c)?.apply()
        }
    }

    // ---- 保存前自动备份（放在草稿箱上面）----
    setupBackupSettings(dialogView)

    // ---- 草稿箱设置 ----
    setupDraftSettings(dialogView)

    // ---- 回收站自动清理 ----
    setupTrashSettings(dialogView)

    // 「跳过 Shizuku」复选框已移除，改由上面的「运行模式」统一控制。
    // 旧配置（skip_shizuku = true）在 MainActivity 启动时已迁移为 exec_mode = normal。

    dialogView.findViewById<Button?>(R.id.btn_migrate_data)?.setOnClickListener {
        dialog.dismiss()
        startDataMigration(manual = true)
    }

    // ---- 数据库引擎（2026-11-10）----
    // 默认 C++（JNI，快）。纯 Java 版慢一个数量级但不依赖 .so，
    // 是「存档死活打不开」时的逃生通道。
    // 放在「高级」而不是「调试」：用户进不去存档时会自己来找这个。
    setupDbEngine(dialogView)

    // ---- 调试页（2026-11-02 新增）----
    // 原本这些入口藏在「点应用图标 10 次」，用户找不到。
    // 现在独立成标签页，图标彩蛋保留（两种方式都能进）。
    // ---- 显示日志（2026-11-08）----
    // 交互定稿：点一次「显示日志」直接开日志弹窗，**不插任何中间弹窗**。
    // 切换都放在弹窗标题栏右侧的下拉里：
    //   「日志 · 全部 ▾」  ← 点开切级别
    //   「今天 ▾」         ← 点开切日期
    // 选完就地刷新正文，弹窗不关。
    val prefLevel = prefs?.getString("debug_log_level", "ALL") ?: "ALL"

    fun levelOf(sel: String): AppLogger.Level? = when (sel) {
        "WARN" -> AppLogger.Level.WARNING
        "ERROR" -> AppLogger.Level.ERROR
        else -> null
    }

    fun levelLabel(sel: String): String = when (sel) {
        "WARN" -> getString(R.string.debug_level_warn)
        "ERROR" -> getString(R.string.debug_level_error)
        else -> getString(R.string.debug_level_all)
    }

    /**
     * 日期显示：今天 / 昨天 / 2026-11-05
     *
     * 那天崩溃过的再加个 ⚠ —— 用户找崩溃原因时第一眼就能定位到哪天。
     */
    fun dayLabel(day: String): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val today = fmt.format(java.util.Date())
        val yesterday = fmt.format(java.util.Date(System.currentTimeMillis() - 24L * 3600_000L))
        val base = when (day) {
            today -> getString(R.string.log_day_today)
            yesterday -> getString(R.string.log_day_yesterday)
            else -> day
        }
        return if (AppLogger.hasCrashOn(day)) "$base ⚠" else base
    }

    val todayStr: String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /**
     * 日期对应的正文。
     *
     * ## 为什么「今天」也读磁盘（2026-11-30 改）
     * 原先 `day == null` 时走 `AppLogger.getLogs()`，读的是**内存里的
     * entries**，而那是 `MAX_ENTRIES = 500` 的环形缓冲。
     *
     * 后果：日志一多（接入系统采集后一天轻松上万行），今天的视图只剩最后
     * 500 条 —— 用户看到的合并计数只覆盖尾部那一小段，前面全丢。
     * 用户反馈的「有些没显示 ×N」有一部分就是它：被截断的那部分根本没进渲染。
     *
     * 现在磁盘才是唯一真相来源，内存条目只服务于「记录」本身。
     * 代价是每次切换级别/来源要重读一次当天的文件（几百 KB，可接受）。
     */
    fun bodyFor(levelSel: String, day: String?, source: Int = 0): String {
        val level = levelOf(levelSel)
        val targetDay = day ?: todayStr
        return buildString {
            appendLine("====== ${getString(R.string.log_header)} ======")
            appendLine(targetDay)
            appendLine("==============================")
            append(AppLogger.readDay(targetDay, level))
            // 崩溃堆栈：readDay 已并入，但只在「全部」时才有意义地排在末尾；
            // 单独再读一遍会重复，所以这里不再追加。
        }.filterByLogSource(source)
            .ifBlank { getString(R.string.label_sub_no_logs) }
    }

    /**
     * 按来源过滤整份文本。
     *
     * 逐行判断：`[TIME][LEVEL][TAG] body` 里 TAG 带 `sys:` 前缀的是系统日志。
     * 不带 `[` 开头的行（空行、崩溃日志的分隔头、堆栈续行）跟随上一行的归属 ——
     * 否则一堆堆栈会被错误地丢掉半截。
     */

    // 这个 lambda 是单独的接收者作用域，读不到 MainActivity 的 this，
    // 先存成局部变量，后面造 View / 弹子菜单都靠它。
    val act = this
    dialogView.findViewById<Button?>(R.id.btn_debug_show_logs)?.setOnClickListener {
        var curLevel = prefLevel
        var curDay: String? = null   // null = 看内存里今天的

        val density = act.resources.displayMetrics.density
        val pad = (4 * density).toInt()

        /**
         * 标题栏上的一个下拉：文字 + ▾，整块可点。
         *
         * 为什么不用 Spinner：Spinner 放进 AlertDialog 的标题区后，
         * 展开列表的定位会飘到屏幕别处，点起来很别扭。
         */
        fun makeChip(initial: String): Pair<LinearLayout, TextView> {
            val ctx: android.content.Context = act
            val label = TextView(ctx).apply {
                text = initial
                textSize = 14f
                setTextColor(ContextCompat.getColor(ctx, R.color.c_link_lang))
                setPadding(0, pad, 0, pad)
                tf()
            }
            val chip = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(label)
                addView(TextView(ctx).apply {
                    text = " ▾"
                    textSize = 14f
                    setTextColor(ContextCompat.getColor(ctx, R.color.c_link_lang))
                    setPadding(0, pad, 0, pad)
                    tf()
                })
            }
            return chip to label
        }

        val (levelChip, levelText) = makeChip(levelLabel(curLevel))
        val firstDay = AppLogger.logDays().firstOrNull()
        val (dayChip, dayText) = makeChip(if (firstDay == null) todayStr else dayLabel(firstDay))

        /*
         * 来源筛选（2026-11-29）：全部 / 应用内 / 系统。
         *
         * 「系统」= 从 logcat 采集回来的本进程日志（tag 带 sys: 前缀）。
         * 两者写在同一份文件里按时间交织，但用户经常只想看其中一边：
         * 排查自己的逻辑时嫌系统日志吵，查 native 崩溃时又只想看系统。
         */
        var curSource = 0     // 0 全部 / 1 应用内 / 2 系统

        /*
         * 切换来源 / 级别 / 日期后重新定位滚动位置。
         *
         * 由 showLogDialog 在 onShown 之后注入 —— show() 之前
         * ScrollView 还没有内容高度，直接 fullScroll 无效。
         */
        var doScrollTo: ((Boolean) -> Unit)? = null
        fun sourceLabel(s: Int): String = when (s) {
            1 -> getString(R.string.log_source_app)
            2 -> getString(R.string.log_source_system)
            else -> getString(R.string.log_source_all)
        }
        val (sourceChip, sourceText) = makeChip(sourceLabel(curSource))

        /*
         * 搜索（2026-12-02）。
         *
         * 放在标题栏最下面一行，和三个筛选项同一列 ——
         * 它也是一个「筛选正文」的动作，语义上是一路的。
         */
        val (searchChip, searchText) = makeChip(getString(R.string.log_search_hint))
        searchText.setTextColor(ContextCompat.getColor(act, R.color.app_text_secondary))

        /*
         * 搜索状态要跨三个回调共享（extraBar 建按钮 / tv 建搜索器 / chip 触发搜索），
         * 所以提到这里声明。null 表示正文还没挂上，此时点搜索什么也不做。
         */
        var logSearch: LogSearch? = null
        var searchExtraBar: LinearLayout? = null
        var searchCountTv: TextView? = null

        fun refreshSearchCount() {
            val s = logSearch ?: return
            val tv = searchCountTv ?: return
            tv.text = if (s.total() == 0) ""
            else getString(R.string.log_search_counter, s.current(), s.total())
        }

        fun clearSearch() {
            /*
             * 顺序很重要：先清掉高亮（setKeyword("") 会把 tv.text 还原成
             * **旧的** original），再 refresh 抓新正文。
             *
             * 如果不先 setKeyword，refresh 抓到的正是带高亮的 Spannable，
             * 之后再搜就是在高亮文本上再叠一层。
             */
            logSearch?.setKeyword("")
            logSearch?.refresh()
            searchExtraBar?.visibility = View.GONE
            searchText.text = getString(R.string.log_search_hint)
            refreshSearchCount()
        }

        val trailing = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.END
            addView(levelChip)
            addView(dayChip)
            addView(sourceChip)
            addView(searchChip)
        }

        showLogDialog(
            title = getString(R.string.title_logs),
            detail = bodyFor(curLevel, curDay, curSource),
            cancelText = getString(R.string.btn_close),
            titleTrailing = trailing,
            /*
             * 「全部」才滚到底；「仅应用」「仅系统」保持在顶部
             * （2026-12-01 用户要求）。
             */
            scrollToBottom = true,
            onScrollControllerReady = { scrollTo ->
                // 记下来，切换来源时用
                doScrollTo = scrollTo
            },
            onExtraBarReady = { extraBar ->
                /*
                 * 上一条 / 下一条（2026-12-02）。
                 *
                 * 和 MT 管理器一样：反复点不关窗，当前命中深色高亮，
                 * 到末尾回环到第一条。
                 *
                 * 这条边栏默认 GONE —— 只有搜到东西才显示，
                 * 不搜索时不该白白占掉一行高度。
                 */
                val dp = act.resources.displayMetrics.density
                fun mkBtn(label: String, onClick: () -> Unit) =
                    android.widget.Button(act, null, android.R.attr.borderlessButtonStyle).apply {
                        text = label
                        isAllCaps = false
                        textSize = 13f
                        setPadding((16 * dp).toInt(), paddingTop, (16 * dp).toInt(), paddingBottom)
                        setOnClickListener { onClick() }
                    }

                searchCountTv = android.widget.TextView(act).apply {
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(act, R.color.app_text_secondary))
                }

                extraBar.apply {
                    addView(
                        searchCountTv,
                        LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    addView(mkBtn(getString(R.string.log_search_prev)) {
                        logSearch?.prev()
                        refreshSearchCount()
                    })
                    addView(mkBtn(getString(R.string.log_search_next)) {
                        logSearch?.next()
                        refreshSearchCount()
                    })
                }
                searchExtraBar = extraBar
            },
            onTextViewReady = { tv, sv ->
                val search = LogSearch(tv, sv)
                logSearch = search
                logSearch = search

                /*
                 * 输入框：用 AlertDialog + EditText 而不是在标题栏内联。
                 *
                 * 内联输入框会把标题栏挤成一个很窄的条，而且键盘弹出时
                 * 弹窗会被顶上去，日志正文跟着跳 —— 很晃。
                 */
                fun askKeyword(current: String) {
                    val ctx: android.content.Context = act
                    val edit = android.widget.EditText(ctx).apply {
                        setText(current)
                        hint = getString(R.string.log_search_hint)
                        setSingleLine()
                        setSelection(text.length)
                    }
                    val pad = (16 * act.resources.displayMetrics.density).toInt()
                    val wrap = android.widget.FrameLayout(ctx).apply {
                        setPadding(pad, pad / 2, pad, 0)
                        addView(edit)
                    }
                    val dlg = FontAlertDialog.DlgBuilder(act)
                        .setTitle(getString(R.string.log_search))
                        .setView(wrap)
                        .setPositiveButton(getString(R.string.btn_search), null)
                        .setNegativeButton(getString(R.string.btn_cancel), null)
                        .setNeutralButton(getString(R.string.log_search_clear), null)
                        .create()

                    /*
                     * 不用 setPositiveButton 的默认行为：默认点完就关窗，
                     * 但用户很可能想「搜一个新的词」而不是清掉。
                     * 这里手动接管，让按「搜索」后能立刻看到命中数。
                     */
                    dlg.setOnShowListener {
                        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            val kw = edit.text.toString()
                            search.setKeyword(kw)
                            searchText.text = if (kw.isBlank()) {
                                getString(R.string.log_search_hint)
                            } else {
                                getString(R.string.log_search_result, search.total())
                            }
                            /*
                             * 有命中才把「上一条 / 下一条」露出来。
                             * 搜到 0 条时显示两个按不动的按钮只会让人困惑。
                             */
                            searchExtraBar?.visibility =
                                if (search.total() > 0) View.VISIBLE else View.GONE
                            if (search.total() > 0) {
                                search.next()
                            }
                            refreshSearchCount()
                            dlg.dismiss()
                        }
                        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                            search.setKeyword("")
                            searchText.text = getString(R.string.log_search_hint)
                            searchExtraBar?.visibility = View.GONE
                            edit.setText("")
                            dlg.dismiss()
                        }
                    }
                    dlg.show()
                }

                searchChip.setOnClickListener { askKeyword("") }

                levelChip.setOnClickListener {
                    val all = arrayOf("ALL", "WARN", "ERROR")
                    val labels = all.map { levelLabel(it) }.toTypedArray()
                    FontAlertDialog.DlgBuilder(act)
                        .setItems(labels) { d, which ->
                            curLevel = all[which]
                            prefs?.edit()?.putString("debug_log_level", curLevel)?.apply()
                            levelText.text = levelLabel(curLevel)
                            tv.text = bodyFor(curLevel, curDay, curSource)
                            // 正文换了，旧的命中位置全部失效
                            clearSearch()
                            d.dismiss()
                        }
                        .show()
                }
                sourceChip.setOnClickListener {
                    val labels = arrayOf(
                        getString(R.string.log_source_all),
                        getString(R.string.log_source_app),
                        getString(R.string.log_source_system),
                    )
                    FontAlertDialog.DlgBuilder(act)
                        .setItems(labels) { d, which ->
                            curSource = which
                            sourceText.text = sourceLabel(curSource)
                            tv.text = bodyFor(curLevel, curDay, curSource)
                            // 正文换了，旧的命中位置全部失效
                            clearSearch()
                            /*
                             * 2026-12-01 用户澄清：切到「仅应用」「仅系统」
                             * **也要滚到底**，和「全部」一样。
                             *
                             * 之前理解成「只有全部才滚」是错的 ——
                             * 日志始终是越往下越新，无论看哪个来源，
                             * 第一眼的落点都应当是最新那条。
                             */
                            doScrollTo?.invoke(true)
                            d.dismiss()
                        }
                        .show()
                }
                dayChip.setOnClickListener {
                    val days = AppLogger.logDays()
                    if (days.isNotEmpty()) {
                        val labels = days.map { dayLabel(it) }.toTypedArray()
                        FontAlertDialog.DlgBuilder(act)
                            .setItems(labels) { d, which ->
                                curDay = days[which]
                                dayText.text = dayLabel(curDay!!)
                                tv.text = bodyFor(curLevel, curDay, curSource)
                                // 正文换了，旧的命中位置全部失效
                                clearSearch()
                                d.dismiss()
                            }
                            .show()
                    }
                }
            },
        )
    }

    // ---- 记录开关 + 记录级别（2026-11-29）----
    run {
        val sw = dialogView.findViewById<android.widget.Switch?>(R.id.sw_debug_record_enabled)
        sw?.isChecked = AppLogger.isRecordingEnabled()
        sw?.setOnCheckedChangeListener { _, checked ->
            prefs?.edit()?.putBoolean(AppLogger.KEY_RECORD_ENABLED, checked)?.apply()
        }

        dialogView.findViewById<Button?>(R.id.btn_debug_record_levels)?.setOnClickListener { _ ->
            /*
             * 多选弹窗：七级全列，勾了的才记录。
             *
             * 用 setMultiChoiceItems 而不是自绘列表 —— 平台的这个 API 自带
             * 勾选框，而且不会被 AlertDialog 的按钮栏挤掉。
             */
            val all = AppLogger.Level.entries
            val checked = all.map { AppLogger.isLevelRecorded(it) }.toBooleanArray()

            // 这里在 showAppInfoDialog 的函数体里，直接调 MainActivity 的方法
            FontAlertDialog.DlgBuilder(this@showAppInfoDialog)
                .setTitle(getString(R.string.title_record_levels))
                .setMultiChoiceItems(
                    all.map { it.label }.toTypedArray(),
                    checked,
                ) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton(getString(R.string.btn_confirm)) { d, _ ->
                    val picked = all.filterIndexed { i, _ -> checked.getOrElse(i) { false } }.toSet()
                    if (picked.isEmpty()) {
                        // 一个都不选等于「记录但什么都不写」，容易让人以为坏了
                        toast(getString(R.string.msg_record_levels_none))
                        return@setPositiveButton
                    }
                    AppLogger.setRecordedLevels(picked)
                    d.dismiss()
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }
    }

    // ---- 系统日志采集（2026-11-29）----
    run {
        val sw = dialogView.findViewById<android.widget.Switch?>(R.id.sw_debug_capture_system)
        sw?.isChecked = AppLogger.isSystemCaptureEnabled()
        sw?.setOnCheckedChangeListener { _, checked ->
            prefs?.edit()?.putBoolean(AppLogger.KEY_CAPTURE_SYSTEM, checked)?.apply()
            // 立刻生效：开就起线程，关就杀掉子进程
            if (checked) SystemLogCapture.start(this) else SystemLogCapture.stop()
        }

        fun currentSystemMax(): Int =
            prefs?.getInt(AppLogger.KEY_SYSTEM_MAX_LINES, AppLogger.SYSTEM_MAX_LINES_DEFAULT)
                ?: AppLogger.SYSTEM_MAX_LINES_DEFAULT

        bindPresetSpinner(
            sp = dialogView.findViewById(R.id.sp_debug_system_max),
            presetLabels = listOf(
                getString(R.string.log_system_max_none),
                getString(R.string.log_system_max_fmt, 500),
                getString(R.string.log_system_max_fmt, 1000),
                getString(R.string.log_system_max_fmt, 2000),
                getString(R.string.log_system_max_fmt, 5000),
            ),
            presetValues = listOf(0, 500, 1000, 2000, 5000),
            titleRes = R.string.title_log_system_max,
            invalidMsgRes = R.string.msg_log_system_max_invalid,
            currentValue = { currentSystemMax() },
            applyValue = { limit ->
                prefs?.edit()?.putInt(AppLogger.KEY_SYSTEM_MAX_LINES, limit)?.apply()
            },
            customBtn = dialogView.findViewById(R.id.btn_custom_debug_system_max),
            customLabel = { n -> getString(R.string.log_system_max_fmt, n) },
        )
    }

    // ---- 系统日志过滤（2026-11-30）----
    run {
        dialogView.findViewById<Button?>(R.id.btn_debug_sys_log_filter)?.setOnClickListener { _ ->
            showSystemLogFilterDialog()
        }
    }

    // ---- 重复静音上限 ----
    run {
        fun currentRepeat(): Int =
            prefs?.getInt(SystemLogCapture.KEY_REPEAT_LIMIT, SystemLogCapture.REPEAT_LIMIT_DEFAULT)
                ?: SystemLogCapture.REPEAT_LIMIT_DEFAULT

        bindPresetSpinner(
            sp = dialogView.findViewById(R.id.sp_debug_sys_repeat),
            presetLabels = listOf(
                getString(R.string.log_repeat_none),
                getString(R.string.log_repeat_fmt, 10),
                getString(R.string.log_repeat_fmt, 20),
                getString(R.string.log_repeat_fmt, 50),
            ),
            presetValues = listOf(0, 10, 20, 50),
            titleRes = R.string.title_sys_repeat_limit,
            invalidMsgRes = R.string.msg_log_system_max_invalid,
            currentValue = { currentRepeat() },
            applyValue = { v ->
                prefs?.edit()?.putInt(SystemLogCapture.KEY_REPEAT_LIMIT, v)?.apply()
                // 采集线程在会话开始时缓存了规则，重启一次让它读到新值
                SystemLogCapture.stop()
                SystemLogCapture.start(this)
            },
            customBtn = dialogView.findViewById(R.id.btn_custom_debug_sys_repeat),
            customLabel = { n -> getString(R.string.log_repeat_fmt, n) },
        )
    }

    // ---- 自动清理范围（2026-11-08）----
    // 复用 bindPresetSpinner（回收站 / 备份 / 草稿都在用它），
    // 一套交互解决三件事：
    //   ① 自定义值显示成「✎ N」，和别处一致，不会只显示裸数字
    //   ② 自定义永远只有一行 —— syncSelection 每次重建列表，
    //      不会像手写版本那样每改一次就往后追加一项
    //   ③ 0 只表示「不自动清理」，绝不进入删除流程
    val logKeepSpinner = dialogView.findViewById<Spinner?>(R.id.sp_debug_log_keep)

    /** 0 = 不自动清理；>0 = 保留最近 N 天。 */
    fun currentKeepDays(): Int =
        prefs?.getInt("debug_log_keep_days", AppLogger.KEEP_DAYS_DEFAULT)
            ?: AppLogger.KEEP_DAYS_DEFAULT

    /** 描述文字跟随当前设置（0 时明确写「不自动清理」）。 */
    fun refreshDesc() {
        val d = currentKeepDays()
        dialogView.findViewById<TextView?>(R.id.tv_debug_logs_desc)?.text =
            if (d <= 0) getString(R.string.debug_logs_desc_forever)
            else getString(R.string.debug_logs_desc_days, d)
    }
    refreshDesc()

    bindPresetSpinner(
        sp = logKeepSpinner,
        presetLabels = listOf(
            getString(R.string.log_clear_days_none),
            getString(R.string.log_clear_days_fmt, 3),
            getString(R.string.log_clear_days_fmt, 7),
            getString(R.string.log_clear_days_fmt, 14),
            getString(R.string.log_clear_days_fmt, 30),
        ),
        // 上表顺序对应 0 / 3 / 7 / 14 / 30
        presetValues = listOf(0, 3, 7, 14, 30),
        titleRes = R.string.title_log_clear_custom,
        invalidMsgRes = R.string.msg_log_clear_custom_invalid,
        currentValue = { currentKeepDays() },
        applyValue = { days ->
            prefs?.edit()?.putInt("debug_log_keep_days", days)?.apply()
            refreshDesc()
            // ⚠️ 只存设置，不删文件。
            //
            // 「保留范围」是持久设置，下次启动由 AppLogger.pruneOldFiles()
            // 统一执行。在这里顺手删一次看着"即时生效"，实际是灾害：
            // 用户只是点开下拉看看、顺手选了「最近 3 天」，
            // 就被告知「已清理 4 个日志文件」——设置项不该有副作用。
            // 想立刻清理，用下面的「清理日志…」按钮。
        },
        customBtn = dialogView.findViewById(R.id.btn_custom_debug_log_keep),
        // 自定义行带上单位，和草稿「✎ 30 分」那种一致
        customLabel = { d -> getString(R.string.log_keep_custom_fmt, d) },
        // 记住自定义天数：切到预设后还能选回来，重启也不丢
        rememberCustom = { d ->
            prefs?.edit()?.putInt("debug_log_keep_custom", d)?.apply()
        },
        loadCustom = {
            prefs?.getInt("debug_log_keep_custom", 0) ?: 0
        },
    )

    // 「保存日志…」：导出的复制二选一（2026-11-29 合并，原先是两个按钮）
    dialogView.findViewById<Button?>(R.id.btn_debug_save_logs)?.setOnClickListener {
        showSaveLogsDialog(
            /*
             * 走磁盘而不是内存：内存只有 500 条环形缓冲，
             * 保存下来的日志会莫名其妙只剩尾部（见 bodyFor 的注释）。
             */
            logsProvider = { AppLogger.readDay(todayStr, levelOf(prefLevel)) },
        )
    }
    dialogView.findViewById<Button?>(R.id.btn_debug_clear_logs)?.setOnClickListener {
        // 手动清理是破坏性操作，说清楚范围再确认一次
        val total = AppLogger.logDays().size
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.debug_clear_logs))
            .setMessage(
                if (total <= 0) getString(R.string.msg_log_clear_noop)
                else getString(R.string.msg_log_clear_none_confirm)
            )
            .setPositiveButton(getString(R.string.log_clear_days_all)) { _, _ ->
                val n = AppLogger.deleteAll()
                toast(
                    if (n > 0) getString(R.string.debug_logs_cleared, n)
                    else getString(R.string.msg_log_clear_noop)
                )
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    // 测试区折叠：默认收起，点标题行展开
    val debugTestHeader = dialogView.findViewById<LinearLayout?>(R.id.layout_debug_test_header)
    val debugTestContent = dialogView.findViewById<LinearLayout?>(R.id.layout_debug_test_content)
    val debugTestExpand = dialogView.findViewById<TextView?>(R.id.tv_debug_test_expand)
    debugTestHeader?.setOnClickListener {
        debugTestContent?.let { c ->
            c.isVisible = !c.isVisible
            debugTestExpand?.text = if (c.isVisible) "▲" else "▼"
            remeasure()
        }
    }

    // ---- 布局对比（诊断用）----
    // 全部运行时构造，不依赖 XML，避免被 layout 里其他属性干扰。
    // 五种写法只差控件类型/宽度策略，用来定位到底哪一环出错。
    dialogView.findViewById<Button?>(R.id.btn_debug_layout_probe)?.setOnClickListener {
        val act = this
        val density = act.resources.displayMetrics.density
        val dp: (Int) -> Int = { (it * density).toInt() }

        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        fun makeAdapter(items: List<String>): android.widget.ArrayAdapter<String> =
            android.widget.ArrayAdapter(
                act, android.R.layout.simple_spinner_item, ArrayList(items)
            ).also {
                it.setDropDownViewResource(R.layout.item_spinner_dropdown)
            }

        fun addCaption(text: String) {
            root.addView(TextView(act).apply {
                this.text = text
                textSize = 12f
                setTextColor(0xFF888888.toInt())
                setPadding(0, dp(14), 0, dp(4))
            })
        }

        fun addCustomBtn(line: LinearLayout) {
            line.addView(android.widget.Button(act).apply {
                text = getString(R.string.btn_custom)
                textSize = 12f
                isAllCaps = false
                minWidth = 0
                minHeight = 0
                setPadding(dp(8), 0, dp(8), 0)
                setTextColor(0xFF2196F3.toInt())
                backgroundTintList = android.content.res.ColorStateList.valueOf(0)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        }

        fun baseRow(): LinearLayout {
            val line = LinearLayout(act)
            line.orientation = LinearLayout.HORIZONTAL
            line.gravity = android.view.Gravity.CENTER_VERTICAL
            line.setPadding(dp(16), 0, 0, 0)
            line.addView(TextView(act).apply {
                text = "间隔："
                textSize = 14f
                setTextColor(0xFF222222.toInt())
            })
            return line
        }

        fun addUnit(line: LinearLayout) {
            line.addView(TextView(act).apply {
                text = "分"
                textSize = 14f
                setTextColor(0xFF222222.toInt())
                setPadding(dp(6), 0, dp(6), 0)
            })
        }

        fun spinnerLine(widthPx: Int, weight: Float, caption: String) {
            addCaption(caption)
            val line = baseRow()
            val sp = Spinner(act).apply {
                id = android.view.View.generateViewId()
                adapter = makeAdapter(listOf("5", "5 甲", "5 乙"))
            }
            val lp = if (weight > 0f) {
                LinearLayout.LayoutParams(widthPx, dp(40), weight)
            } else {
                LinearLayout.LayoutParams(widthPx, dp(40))
            }
            line.addView(sp, lp)
            addUnit(line)
            addCustomBtn(line)
            root.addView(line)
        }

        spinnerLine(dp(88), 0f, "A  Spinner 固定 88dp")
        spinnerLine(dp(96), 0f, "B  Spinner 固定 96dp")
        spinnerLine(LinearLayout.LayoutParams.WRAP_CONTENT, 0f, "C  Spinner wrap_content")
        spinnerLine(0, 1f, "D  Spinner 0dp + weight=1")

        addCaption("E  静态文本（对照，完全不参与测量竞争）")
        val lineE = baseRow()
        lineE.addView(TextView(act).apply {
            text = "5"
            textSize = 16f
            setTextColor(0xFF222222.toInt())
            gravity = android.view.Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)))
        addUnit(lineE)
        addCustomBtn(lineE)
        root.addView(lineE)

        addCaption("· 五种里哪种能同时看见「5」「分」「自定义」，就用哪种")

        FontAlertDialog.DlgBuilder(act)
            .setTitle(getString(R.string.debug_layout_probe))
            .setView(android.widget.ScrollView(act).apply { addView(root) })
            .setPositiveButton(getString(R.string.btn_close), null)
            .show()
    }

    dialogView.findViewById<Button?>(R.id.btn_debug_crash)?.setOnClickListener {
        // 崩溃测试是真的把进程弄崩，必须二次确认。
        // 文案要明确说清楚「点了会发生什么」，不能只写「确定吗」。
        FontAlertDialog.DlgBuilder(this)
            .setTitle(getString(R.string.debug_crash_confirm_title))
            .setMessage(getString(R.string.debug_crash_confirm_msg))
            .setPositiveButton(getString(R.string.debug_crash_confirm_ok)) { _, _ ->
                AppLogger.warn("Debug", getString(R.string.debug_crash_log_marker))
                Handler(Looper.getMainLooper()).postDelayed(
                    { throw RuntimeException("Manual crash test") }, 1000
                )
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }


    dialogView.findViewById<Button?>(R.id.btn_dialog_theme)?.let {
        it.text = if (isNightMode) getString(R.string.action_switch_day) else getString(R.string.action_switch_night)
        it.setOnClickListener {
            isNightMode = !isNightMode; prefs?.edit { putBoolean("night_mode", isNightMode) }
            applyTheme(); dialog.dismiss(); recreate()
        }
    }
    dialogView.findViewById<Button?>(R.id.btn_dialog_lang)?.let {
        it.text = if ("zh" == currentLang) getString(R.string.switch_to_english) else getString(R.string.switch_to_chinese)
        it.setOnClickListener {
            val target = if ("zh" == currentLang) "en" else "zh"
            val skip = prefs?.getBoolean(PREF_SKIP_LANG_PROMPT, false) == true
            if (skip) {
                applyLanguageAndRestart(target, dialog)
            } else {
                showLanguageSwitchDialog(target, dialog)
            }
        }
    }

    // 应用图标的彩蛋（2026-11-08 改）
    // 调试入口已经有独立的「调试」标签页，这里不再弹调试菜单，
    // 只回一句问候。连点窗口 5 秒，点满 5 次触发。
    var clicks = 0; var lastClick = 0L
    dialogView.findViewById<View?>(R.id.in_app_icon)?.setOnClickListener {
        val now = System.currentTimeMillis()
        if (now - lastClick > 5000) clicks = 0
        lastClick = now; clicks++
        if (clicks >= 5) {
            clicks = 0
            toast(getString(R.string.toast_debug_egg))
        }
    }
}

// ============================================
// 辅助：编辑后刷新
// ============================================
private fun MainActivity.refreshAfterEdit() {
    AppLogger.info("ListDebug", "refreshAfterEdit 调用: isTreeMode=${editorVM.isTreeMode.value}")
    editorVM.syncListFakeMapToSource()
    // 标记草稿待保存：由 DraftAutoSaver 按用户设定的间隔写盘
    DraftAutoSaver.markDirty()
    if (editorVM.isTreeMode.value) {
        // 树形模式：结构可能变化（新增/删除/重命名），必须重建节点树，
        // 仅 notifyDataSetChanged() 不会产生新节点，导致改动看不见。
        nbtTreeAdapter?.rebuild()
    } else {
        nbtAdapter?.refreshKeys()
    }
}

// ============================================
// 草稿箱设置（自动保存间隔 / 单位 / 数量上限 / 保留原始数据）
// ============================================

/** 单位换算：0=秒 1=分 2=时 */
private fun unitFactor(unit: Int): Long = when (unit) {
    1 -> 60_000L
    2 -> 3_600_000L
    else -> 1_000L
}

private fun MainActivity.setupDraftSettings(root: android.view.View) {
    val intervalSp = root.findViewById<Spinner?>(R.id.sp_draft_interval)
    val unitSp = root.findViewById<Spinner?>(R.id.sp_draft_interval_unit)
    val maxSp = root.findViewById<Spinner?>(R.id.sp_draft_max)
    val cbAuto = root.findViewById<CheckBox?>(R.id.cb_draft_autosave) ?: return
    val cbKeep = root.findViewById<CheckBox?>(R.id.cb_draft_keep_original)

    // 当前值（从 prefs 读，缺省：30 秒 / 上限 10）
    var interval = prefs?.getInt("draft_interval", 30) ?: 30
    var unit = prefs?.getInt("draft_interval_unit", 0) ?: 0      // 0=秒
    var maxDrafts = prefs?.getInt("draft_max", DraftStore.DEFAULT_MAX_DRAFTS)
        ?: DraftStore.DEFAULT_MAX_DRAFTS
    // 程序回显复选框时抑制回调（否则 setChecked 会反过来改 interval）
    var suppressCheck = false

    /** 把当前设置应用到自动保存器 */
    fun applyAll() {
        val ms = if (interval <= 0) 0L else interval.toLong() * unitFactor(unit)
        DraftAutoSaver.setInterval(ms)
        DraftAutoSaver.maxDrafts = maxDrafts
        DraftStore.pruneTo(this, maxDrafts)
        prefs?.edit()?.putInt("draft_interval", interval)?.apply()
        prefs?.edit()?.putInt("draft_interval_unit", unit)?.apply()
        prefs?.edit()?.putInt("draft_max", maxDrafts)?.apply()
        // 单位选择在「关闭」时无意义，置灰
        unitSp?.isEnabled = interval > 0
        unitSp?.alpha = if (interval > 0) 1f else 0.4f
        // 顶部的复选框跟着「间隔是否 > 0」走
        suppressCheck = true
        cbAuto.isChecked = interval > 0
        suppressCheck = false
    }

    // ① 自动保存开关：关 = interval 0
    cbAuto.isChecked = interval > 0
    cbAuto.setOnCheckedChangeListener { _, checked ->
        if (suppressCheck) return@setOnCheckedChangeListener
        if (!checked) {
            interval = 0
            intervalSp?.setSelection(0)   // 「关闭」
        } else {
            val lastCustom = prefs?.getInt("draft_interval_last", 30) ?: 30
            interval = if (lastCustom > 0) lastCustom else 30
            /*
             * ⚠️ 不要用 DRAFT_INTERVAL_VALUES.indexOf(interval) 算下标：
             * 那个数组含 -1 哨兵（5 项），而 Spinner 的标签是
             * 「关闭/2/4/8 + 自定义」（4 或 5 项），两者数量口径不同。
             * 越界会直接崩在 Spinner.layout（ArrayAdapter.getItem）。
             * 一律以 adapter 实际条目数为准。
             */
            val count = intervalSp?.adapter?.count ?: 0
            val idx = DRAFT_INTERVAL_VALUES.indexOf(interval)
            intervalSp?.setSelection(
                when {
                    idx in 0 until count -> idx
                    count > 0 -> count - 1        // 兜底选中最后一项（自定义格）
                    else -> 0
                }
            )
        }
        applyAll()
    }

    // ② 间隔：关闭 / 2 / 4 / 8 / 自定义
    // 自定义格改成短图标 + 数值（`✎ 30`），避免被截断成看不到数字
    bindPresetSpinner(
        sp = intervalSp,
        presetLabels = listOf(getString(R.string.draft_interval_off), "2", "4", "8"),
        presetValues = listOf(0, 2, 4, 8),
        titleRes = R.string.title_custom_interval,
        invalidMsgRes = R.string.msg_draft_interval_invalid,
        currentValue = { interval },
        applyValue = { n ->
            interval = n
            if (n > 0) prefs?.edit()?.putInt("draft_interval_last", n)?.apply()
            applyAll()
        },
        customBtn = root.findViewById(R.id.btn_custom_draft_interval),
        rememberCustom = { n ->
            prefs?.edit()?.putInt("draft_interval_custom_last", n)?.apply()
        }
    )

    // ③ 单位
    unitSp?.adapter = ArrayAdapter(
        this, android.R.layout.simple_spinner_item,
        mutableListOf(
            getString(R.string.unit_seconds),
            getString(R.string.unit_minutes),
            getString(R.string.unit_hours)
        )
    ).also { it.setDropDownViewResource(R.layout.item_spinner_dropdown) }
    unitSp?.setSelection(unit.coerceIn(0, 2))
    var userPickedUnit = false
    unitSp?.setOnTouchListener { _, _ -> userPickedUnit = true; false }
    unitSp?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, position: Int, id: Long) {
            if (!userPickedUnit) return
            unit = position
            applyAll()
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // ④ 数量上限：5 / 10 / 20 / 自定义（同样用短图标 + 数值）
    bindPresetSpinner(
        sp = maxSp,
        presetLabels = listOf("5", "10", "20"),
        presetValues = listOf(5, 10, 20),
        titleRes = R.string.title_custom_draft_max,
        invalidMsgRes = R.string.msg_draft_interval_invalid,
        currentValue = { maxDrafts },
        applyValue = { n -> maxDrafts = n; applyAll() },
        customBtn = root.findViewById(R.id.btn_custom_draft_max),
        rememberCustom = { n ->
            prefs?.edit()?.putInt("draft_max_custom_last", n)?.apply()
        }
    )

    cbKeep?.isChecked = prefs?.getBoolean("draft_keep_original", false) ?: false
    cbKeep?.setOnCheckedChangeListener { _, checked ->
        DraftAutoSaver.keepOriginal = checked
        prefs?.edit()?.putBoolean("draft_keep_original", checked)?.apply()
    }

    applyAll()
}

/** 「关闭 / 2 / 4 / 8 / 自定义」对应的秒数；-1 表示自定义 */
private val DRAFT_INTERVAL_VALUES = listOf(0, 2, 4, 8, -1)

// ============================================
// 「保存前自动备份」设置（结构完全对齐草稿箱那组）
// ============================================

/**
 * 开关 + 间隔（关闭/2/4/8/自定义 + 秒·分·时） + 上限（5/10/20/自定义）。
 *
 * ⚠️ 与草稿箱那组一样有两个时序/适配器陷阱，这里照同样的方式规避：
 * 1. `Spinner.setSelection()` 的回调由**布局阶段**派发，时机不可控 → 只响应**用户真的触摸过**的操作
 * 2. `ArrayAdapter` 必须拿 **MutableList**（`remove`/`insert` 会改动底层集合）
 */
/**
 * 绑定「预设值 + 自定义…」下拉框。**统一解决两个老毛病**：
 *
 * 1. **自定义值显示不全**：以前自定义格用「自定义…」当前缀，加上数字后太长，
 *    在窄 Spinner 里被截断成「自定义…」，用户看不到自己设了几 → 改用**短图标** `✎ N`
 *    （草稿箱的间隔早就这么干了，其它几处没跟上）。
 * 2. **再次点击「自定义」没反应**：若 Spinner 的选中索引没变，`onItemSelected` **不会回调**，
 *    于是用户第二次点同一格时什么都不发生。→ 触摸后补一次检查兜底，并用时间戳防重入。
 */
internal fun MainActivity.bindPresetSpinner(
    sp: Spinner?,
    presetLabels: List<String>,
    presetValues: List<Int>,
    titleRes: Int,
    invalidMsgRes: Int,
    currentValue: () -> Int,
    applyValue: (Int) -> Unit,
    /** 「自定义」按钮：移出下拉，放在 Spinner 旁边独立成一个按钮 */
    customBtn: android.widget.Button? = null,
    /**
     * 自定义行在**下拉里**怎么显示。
     * 默认 `✎ 5`；日志保留范围传 `✎ 5 天`，和草稿那些带单位的保持一致。
     */
    customLabel: ((Int) -> String)? = null,
    /**
     * 把自定义值持久化下来。
     *
     * 不传的话，用户从「✎ 179」切到「最近 14 天」之后，
     * 179 就彻底没了 —— 再点自定义得从头输一遍。
     * 传了这个回调，值会存进 prefs，下次还能从下拉里直接选回来。
     */
    rememberCustom: ((Int) -> Unit)? = null,
    /** 读回上次存的自定义值（可选）。返回到列表里，让用户能直接选。 */
    loadCustom: (() -> Int)? = null
) {
    if (sp == null) return
    val pen = getString(R.string.draft_interval_custom)

    /**
     * 自定义值**只保留最后一个**。
     *
     * 以前记 3 个，用户反复改自定义（1 → 1000 → 5）时下拉里
     * 会同时攒出「✎ 1 天」「✎ 1000 天」「✎ 5 天」多条，看起来像
     * 每次都“多跑出一条”。用户要的是「改了就替换掉旧的」，
     * 不是攒历史。所以上限设为 1：新值进来就把旧的挤掉。
     */
    val MAX_REMEMBERED = 1

    /** 记下来的自定义值（去重，最近的排最后）。 */
    val rememberedCustom = linkedSetOf<Int>().apply {
        loadCustom?.invoke()?.let { if (it > 0) add(it) }
    }

    /** 当前值是否不在预设里（即用户设过自定义值） */
    fun hasCustomValue(): Boolean {
        val v = currentValue()
        return v > 0 && presetValues.indexOf(v) < 0
    }

    /**
     * 最多记住几个自定义值。
     *
     * 用户反复改自定义（179 → 55 → 200）时，全留着会把下拉撑得很长。
     * 只留最近 3 个，既能选回去，又不会无限增长。
     */
    fun remember(v: Int) {
        if (v <= 0 || presetValues.indexOf(v) >= 0) return
        rememberedCustom.remove(v)          // 已存在就挪到最新位置
        rememberedCustom.add(v)
        while (rememberedCustom.size > MAX_REMEMBERED) {
            rememberedCustom.remove(rememberedCustom.first())
        }
        rememberCustom?.invoke(v)
    }

    /**
     * 下拉里显示的文案。
     *
     * 「自定义」入口已**移出下拉**，改为旁边独立的按钮 —— 这样无论当前
     * 停在哪个预设上，都能随时点按钮改数值，不再受
     * 「Spinner 选中位置未变就不回调 onItemSelected」这个 Android 限制。
     *
     * 若当前值是自定义值（不在预设里），额外追加一行 `✎ 5` 用于展示。
     */
    fun customText(v: Int): String = customLabel?.invoke(v) ?: "$pen $v"

    /** 最近一次构建出的自定义值，下标 = `presetValues.size + i`。 */
    var customValues: List<Int> = emptyList()

    /**
     * 下拉列表 = 预设 + 记住的自定义值 + 当前值。
     *
     * 自定义值**不再随预设切换而消失**：切到「最近 14 天」之后，
     * 列表里仍然留着「✎ 179」，想换回去直接选就行，不用重输。
     */
    fun displayLabels(): MutableList<String> {
        val list = presetLabels.toMutableList()
        val seen = linkedSetOf<Int>()
        rememberedCustom.forEach { v ->
            if (v > 0 && presetValues.indexOf(v) < 0 && seen.add(v)) list.add(customText(v))
        }
        val cur = currentValue()
        if (cur > 0 && presetValues.indexOf(cur) < 0 && seen.add(cur)) list.add(customText(cur))
        customValues = seen.toList()
        return list
    }

    /** 当前列表（adapter 每次重建，这里只用于取长度 / 反查）。 */
    var labels = displayLabels()

    /**
     * 建一个全新的 Adapter。
     *
     * ⚠️ 不能沿用旧的 adapter 再 `clear()` + `addAll()`：
     * Spinner 的 `mOldSelectedPosition` 会停在旧的下标上，而
     * `ArrayAdapter.getItem()` 读的是它自己的 mObjects。
     * 一旦新列表比旧列表短（比如从「✎ 179 天」切回 4 个预设），
     * 下一帧 layout 就会用旧下标去取 —— 直接
     * `IndexOutOfBoundsException: Index: 4, Size: 4` 崩掉。
     * 换新 adapter 会让 Spinner 自己把选中状态重置，不会留下脏下标。
     */
    fun buildAdapter(): ArrayAdapter<String> {
        val data = displayLabels()
        labels = data
        return object : ArrayAdapter<String>(
            this@bindPresetSpinner, R.layout.item_spinner_selected, data
        ) {
            override fun getView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                // 越界兜底：即使 Spinner 送来脏下标也只显示空行，不崩
                if (position !in data.indices) {
                    return super.getView(0, convertView, parent)
                }
                val tv = super.getView(position, convertView, parent) as TextView
                /*
                 * 自定义那一行前面加图标（2026-12-19）。
                 *
                 * 原来文案里带一个 `✎` 字符。不同中文字体渲染出来的
                 * 铅笔粗细差别很大，有的还会显示成小方块。换成
                 * dashboard_customize 图标，和旁边「自定义」按钮上的同一个。
                 *
                 * 判断「是不是自定义行」：它的下标落在预设之后。
                 */
                val isCustom = position >= presetLabels.size
                if (isCustom) {
                    val d = androidx.core.content.ContextCompat.getDrawable(
                        context, R.drawable.ic_dashboard_customize,
                    )?.mutate()
                    val px = (12 * context.resources.displayMetrics.density).toInt()
                    d?.setBounds(0, 0, px, px)
                    d?.setTint(tv.currentTextColor)
                    tv.setCompoundDrawables(d, null, null, null)
                    tv.compoundDrawablePadding =
                        (3 * context.resources.displayMetrics.density).toInt()
                } else {
                    tv.setCompoundDrawables(null, null, null, null)
                }
                return tv
            }

            override fun getDropDownView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                if (position !in data.indices) {
                    return super.getDropDownView(0, convertView, parent)
                }
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.text = data[position]
                // ⚠️ 列表行不能挂 OnClickListener：会抢掉 AdapterView.onItemClick，
                //    导致其它行全部点不动（踩过这个坑）。
                tv.setOnClickListener(null)
                tv.isClickable = false
                return tv
            }
        }.also {
            it.setDropDownViewResource(R.layout.item_spinner_dropdown)
        }
    }

    sp.adapter = buildAdapter()

    /** 值变化后刷新文案与选中项（整表重建，自定义项永远只有一行）。 */
    fun syncSelection() {
        sp.adapter = buildAdapter()
        val hit = presetValues.indexOf(currentValue())
        sp.setSelection(if (hit >= 0) hit else labels.size - 1, false)
    }

    // 初始回显
    run {
        val hit = presetValues.indexOf(currentValue())
        sp.setSelection(if (hit >= 0) hit else labels.size - 1)
    }

    var userPicked = false
    sp.setOnTouchListener { _, _ -> userPicked = true; false }
    sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
            if (!userPicked) return              // 程序回显不处理
            userPicked = false

            // 预设位置直接写回；超出预设范围的是「✎ 自定义值」行，
            // 把这个值选回来（以前这里直接 return，等于那些行点了没反应）。
            val preset = presetValues.getOrNull(position)
            if (preset != null) {
                applyValue(preset)
            } else {
                customValues.getOrNull(position - presetValues.size)?.let { applyValue(it) }
            }
            syncSelection()
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // ---- 「自定义」独立按钮：随时可点 ----
    customBtn?.setOnClickListener {
        showCustomNumberDialog(
            getString(titleRes), 1, CUSTOM_VALUE_MAX, getString(invalidMsgRes),
            currentValue().takeIf { it > 0 } ?: 1
        ) { n ->
            remember(n)
            applyValue(n)
            syncSelection()
        }
    }
}

/**
 * 百分比版的下拉框：预设几档 + 「自定义」。
 *
 * 与 [bindPresetSpinner] 同一套交互（✎ N（点此修改）），
 * 但值是百分比（Float），内部用**整数万分比**传参给实现，
 * 这样复用同一套 Spinner 逻辑，避免浮点在 indexOf 上比较失败。
 *
 * @param presetPercent 预设档位（百分数，如 8 / 15 / 25 / 40）
 * @param currentPercent 当前值（百分数）
 * @param onApply 用户选定后回调（百分数）
 */
private fun MainActivity.bindPercentSpinner(
    sp: Spinner?,
    presetPercent: List<Int>,
    titleRes: Int,
    invalidMsgRes: Int,
    currentPercent: Float,
    onApply: (Int) -> Unit,
    /** 「自定义」按钮：移出下拉，放在 Spinner 旁边 */
    customBtn: android.widget.Button? = null
) {
    if (sp == null) return
    val pen = getString(R.string.draft_interval_custom)

    var value = currentPercent.toInt()

    fun hasCustomValue(): Boolean = value > 0 && presetPercent.indexOf(value) < 0

    /** 下拉文案：预设档位 + （若当前是自定义值）追加一行 `✎ 37%` 用于展示 */
    fun displayLabels(): MutableList<String> {
        val list = presetPercent.map { "$it%" }.toMutableList()
        if (hasCustomValue()) list.add("$pen $value%")
        return list
    }

    var labels = displayLabels()

    /**
     * 每次整表重建（原因同 [bindPresetSpinner]：
     * 复用旧 adapter 会让 Spinner 留着指向更短列表的脏下标，
     * 下一帧 layout 直接 IndexOutOfBoundsException）。
     */
    fun buildAdapter(): ArrayAdapter<String> {
        val data = displayLabels()
        labels = data
        return object : ArrayAdapter<String>(
            this@bindPercentSpinner, R.layout.item_spinner_selected, data
        ) {
            override fun getView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                if (position !in data.indices) return super.getView(0, convertView, parent)
                return super.getView(position, convertView, parent)
            }

            override fun getDropDownView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                if (position !in data.indices) {
                    return super.getDropDownView(0, convertView, parent)
                }
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.text = data[position]
                // 同 bindPresetSpinner：列表行不能挂监听，否则会抢掉其它行的点击
                tv.setOnClickListener(null)
                tv.isClickable = false
                return tv
            }
        }.also {
            it.setDropDownViewResource(R.layout.item_spinner_dropdown)
        }
    }

    sp.adapter = buildAdapter()

    fun syncSelection() {
        sp.adapter = buildAdapter()
        val hit = presetPercent.indexOf(value)
        sp.setSelection(if (hit >= 0) hit else labels.size - 1, false)
    }

    run {
        val hit = presetPercent.indexOf(value)
        sp.setSelection(if (hit >= 0) hit else labels.size - 1)
    }

    var userPicked = false
    sp.setOnTouchListener { _, _ -> userPicked = true; false }
    sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) {
            if (!userPicked) return          // 程序回显不处理
            val preset = presetPercent.getOrNull(position) ?: return
            value = preset
            onApply(preset)
            syncSelection()   // 选完重建，旧的自定义行不会残留
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // ---- 「自定义」独立按钮 ----
    customBtn?.setOnClickListener {
        showCustomNumberDialog(
            getString(titleRes), 1, 100, getString(invalidMsgRes),
            value.takeIf { it > 0 } ?: 25
        ) { n ->
            value = n
            onApply(n)
            syncSelection()
        }
    }
}

/** 潜影盒颜色 ID（顺序与设置里的下拉一致） */
private val SHULKER_COLORS = listOf(
    "pink_shulker_box", "white_shulker_box", "orange_shulker_box", "magenta_shulker_box",
    "light_blue_shulker_box", "yellow_shulker_box", "lime_shulker_box", "gray_shulker_box",
    "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box", "blue_shulker_box",
    "brown_shulker_box", "green_shulker_box", "red_shulker_box", "black_shulker_box",
    "undyed_shulker_box"
)

private fun MainActivity.setupBackupSettings(root: android.view.View) {
    val cbAuto = root.findViewById<CheckBox?>(R.id.cb_backup_auto) ?: return
    val intervalSp = root.findViewById<Spinner?>(R.id.sp_backup_interval)
    val unitSp = root.findViewById<Spinner?>(R.id.sp_backup_interval_unit)
    val maxSp = root.findViewById<Spinner?>(R.id.sp_backup_max)
    val layoutInterval = root.findViewById<android.view.View?>(R.id.layout_backup_interval)
    val layoutMax = root.findViewById<android.view.View?>(R.id.layout_backup_max)

    var auto = prefs?.getBoolean(BackupSettings.PREF_AUTO, true) ?: true
    var interval = prefs?.getInt(BackupSettings.PREF_INTERVAL, BackupSettings.DEFAULT_INTERVAL)
        ?: BackupSettings.DEFAULT_INTERVAL
    var unit = prefs?.getInt(BackupSettings.PREF_INTERVAL_UNIT, BackupSettings.DEFAULT_UNIT)
        ?: BackupSettings.DEFAULT_UNIT
    var maxKeep = prefs?.getInt(BackupSettings.PREF_MAX, BackupSettings.DEFAULT_MAX)
        ?: BackupSettings.DEFAULT_MAX

    fun writePrefs() {
        prefs?.edit()
            ?.putBoolean(BackupSettings.PREF_AUTO, auto)
            ?.putInt(BackupSettings.PREF_INTERVAL, interval)
            ?.putInt(BackupSettings.PREF_INTERVAL_UNIT, unit)
            ?.putInt(BackupSettings.PREF_MAX, maxKeep)
            ?.apply()
        // 关掉总开关时整组置灰（和草稿箱「关闭时单位置灰」一个思路）
        layoutInterval?.alpha = if (auto) 1f else 0.4f
        layoutMax?.alpha = if (auto) 1f else 0.4f
        intervalSp?.isEnabled = auto
        unitSp?.isEnabled = auto && interval > 0
        maxSp?.isEnabled = auto
    }

    cbAuto.isChecked = auto
    cbAuto.setOnCheckedChangeListener { _, checked ->
        auto = checked
        writePrefs()
    }

    // ---- 间隔：关闭 / 2 / 4 / 8 / 自定义（+ 秒·分·时）----
    bindPresetSpinner(
        sp = intervalSp,
        presetLabels = listOf(getString(R.string.backup_interval_off), "2", "4", "8"),
        presetValues = listOf(0, 2, 4, 8),
        titleRes = R.string.title_custom_interval,
        invalidMsgRes = R.string.msg_draft_interval_invalid,
        currentValue = { interval },
        applyValue = { n ->
            interval = n
            if (n > 0) prefs?.edit()?.putInt(BackupSettings.PREF_INTERVAL_LAST, n)?.apply()
            writePrefs()
        },
        customBtn = root.findViewById(R.id.btn_custom_backup_interval),
        rememberCustom = { n ->
            prefs?.edit()?.putInt("backup_interval_custom_last", n)?.apply()
        }
    )

    unitSp?.adapter = ArrayAdapter(
        this, android.R.layout.simple_spinner_item,
        mutableListOf(
            getString(R.string.unit_seconds),
            getString(R.string.unit_minutes),
            getString(R.string.unit_hours)
        )
    ).also { it.setDropDownViewResource(R.layout.item_spinner_dropdown) }
    unitSp?.setSelection(unit.coerceIn(0, 2))
    var userPickedUnit = false
    unitSp?.setOnTouchListener { _, _ -> userPickedUnit = true; false }
    unitSp?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, position: Int, id: Long) {
            if (!userPickedUnit) return
            unit = position
            writePrefs()
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // ---- 上限：5 / 10 / 20 / 自定义 ----
    bindPresetSpinner(
        sp = maxSp,
        presetLabels = listOf("5", "10", "20"),
        presetValues = listOf(5, 10, 20),
        titleRes = R.string.title_custom_backup_max,
        invalidMsgRes = R.string.msg_draft_interval_invalid,
        currentValue = { maxKeep },
        applyValue = { n ->
            maxKeep = n
            writePrefs()
        },
        customBtn = root.findViewById(R.id.btn_custom_backup_max),
        rememberCustom = { n ->
            prefs?.edit()?.putInt("backup_max_custom_last", n)?.apply()
        }
    )

    writePrefs()
}

private fun MainActivity.showCustomNumberDialog(
    title: String, min: Int, max: Int, invalidMsg: String,
    current: Int, onOk: (Int) -> Unit
) {
    val input = EditText(this).apply {
        // TYPE_CLASS_NUMBER 让键盘只有数字；再加 InputFilter 挡住粘贴进来的
        // 小数点 / 科学记数法 / 负号（用户明确要求只能填整数）
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(digitsOnlyFilter())
        hint = getString(R.string.hint_number_range, min, max)
        setText(if (current in min..max) current.toString() else "")
    }
    FontAlertDialog.DlgBuilder(this)
        .setTitle(title)
        .setView(input)
        .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
            // toIntOrNull 顺带挡住 "1.5" / "1e3" 这类非法输入
            val n = input.text.toString().trim().toIntOrNull()
            if (n == null || n < min || n > max) toast(invalidMsg) else onOk(n)
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

// ============================================
// 回收站设置（自动清理天数）
// ============================================

/** 自定义数字框允许的最大值（用户要求：最大不超过 1 万） */
internal const val CUSTOM_VALUE_MAX = 10_000

/** 只允许纯数字（挡掉小数点、科学记数法、负号；粘贴同样被过滤） */
private fun digitsOnlyFilter(): android.text.InputFilter =
    android.text.InputFilter { source, _, _, _, _, _ ->
        if (source.isEmpty()) return@InputFilter source
        if (source.all { it in '0'..'9' }) source else ""
    }

/**
 * 「不自动清 / 7 / 30 / 90」对应的天数。
 *
 * ⚠️ 这里**只放真正的预设**，不要放 -1 之类的哨兵值。
 * 曾经它是 `listOf(0, 7, 30, 90, -1)`，-1 表示「自定义」，
 * 但下拉标签只建 4 项（自定义已移到旁边的按钮），于是
 * 回显时 `indexOf(-1)` 算出 4，`setSelection(4)` 到一个只有
 * 4 项的列表 —— 布局阶段直接崩（见 setupTrashSettings 的注释）。
 * 现在值列表与标签列表**严格一一对应**，不再有这种错位。
 */
private val TRASH_KEEP_VALUES = listOf(0, 7, 30, 90)

// ============================================
// 数据库引擎选择（2026-11-10）
// ============================================

/** 下拉顺序必须和 [ENGINE_KEYS] 一一对应（见 Spinner 那条铁律）。 */
private val ENGINE_KEYS = listOf(
    yhjmew.nibnya.db.LevelDbEngine.ENGINE_CPP,
    yhjmew.nibnya.db.LevelDbEngine.ENGINE_JAVA,
)

/**
 * 「设置 → 高级 → 数据库引擎」。
 *
 * 为什么放在「高级」而不是「调试」：
 * 这不是给开发者看的诊断开关，而是**用户真的会用到**的东西 ——
 * 某个存档打不开、或者设备的 ABI 没有对应的 .so 时，
 * 切到 Java 版就能绕过。放在调试页等于让普通用户找不到。
 */
private fun MainActivity.setupDbEngine(root: android.view.View) {
    val sp = root.findViewById<Spinner?>(R.id.sp_db_engine)
    val btnTest = root.findViewById<Button?>(R.id.btn_db_engine_test)

    fun labels(): MutableList<String> = mutableListOf(
        getString(R.string.db_engine_cpp),
        getString(R.string.db_engine_java),
    )

    if (sp != null) {
        var labels = labels()

        fun buildAdapter(): ArrayAdapter<String> = object : ArrayAdapter<String>(
            this, R.layout.item_spinner_selected, labels
        ) {
            override fun getView(
                position: Int, convertView: android.view.View?, parent: android.view.ViewGroup
            ): android.view.View {
                if (position !in labels.indices) return super.getView(0, convertView, parent)
                return super.getView(position, convertView, parent)
            }

            override fun getDropDownView(
                position: Int, convertView: android.view.View?, parent: android.view.ViewGroup
            ): android.view.View {
                if (position !in labels.indices) {
                    return super.getDropDownView(0, convertView, parent)
                }
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.text = labels[position]
                tv.setOnClickListener(null)
                tv.isClickable = false
                return tv
            }
        }.also { it.setDropDownViewResource(R.layout.item_spinner_dropdown) }

        sp.adapter = buildAdapter()
        val cur = yhjmew.nibnya.db.LevelDbEngine.get(this)
        // auto 在界面上等同于 C++（自动 = 先试 C++，失败才回退）
        val idx = ENGINE_KEYS.indexOf(if (cur.isEmpty()) ENGINE_KEYS[0] else cur)
        sp.setSelection(if (idx >= 0) idx else 0, false)

        var userPicked = false
        sp.setOnTouchListener { _, _ -> userPicked = true; false }
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                p: AdapterView<*>?, v: android.view.View?, position: Int, id: Long
            ) {
                if (!userPicked) return
                val key = ENGINE_KEYS.getOrNull(position) ?: return
                yhjmew.nibnya.db.LevelDbEngine.set(this@setupDbEngine, key)
                // 切引擎后旧连接仍然有效，但下次打开存档才会用新的，
                // 所以这里只提示、不重启任何东西
                labels = labels()   // 保持与 adapter 条目数一致
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    btnTest?.setOnClickListener {
        val engine = yhjmew.nibnya.db.LevelDbEngine.get(this)
        val name = yhjmew.nibnya.db.LevelDbEngine.labelOf(engine)
        // 自检跑在后台：Java 版要建索引，主线程做会 ANR
        Thread {
            val (ok, msg) = if (engine == yhjmew.nibnya.db.LevelDbEngine.ENGINE_JAVA) {
                yhjmew.nibnya.db.JavaLevelDb.selfTest()
            } else {
                yhjmew.nibnya.db.LitlLevelDb.selfTest()
            }
            runOnUiThread {
                /*
                 * selfTest 的 msg 可能带「原生库没加载」标记（2026-12-17）。
                 * 标记是中性串，本地化在这里做，才能跟随当前语言。
                 */
                val shownMsg = msg.replace(
                    yhjmew.nibnya.db.LitlLevelDb.SELF_TEST_ERR_NATIVE,
                    getString(R.string.db_native_not_loaded),
                )
                val text = if (ok) {
                    getString(R.string.toast_db_engine_ok, name)
                } else {
                    getString(R.string.toast_db_engine_fail, name, shownMsg)
                }
                android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}

private fun MainActivity.setupTrashSettings(root: android.view.View) {
    val sp = root.findViewById<Spinner?>(R.id.sp_trash_keep) ?: return
    val prefKey = "trash_keep_days"
    var days = prefs?.getInt(prefKey, TrashStore.DEFAULT_KEEP_DAYS)
        ?: TrashStore.DEFAULT_KEEP_DAYS

    fun labelFor(d: Int): String = when (d) {
        0 -> getString(R.string.trash_keep_never)
        else -> getString(R.string.trash_keep_days, d)
    }

    /**
     * 单位是「天」的自定义值（3650 这类）。
     * 它不属于任何预设，只能作为额外一项追加在末尾展示。
     */
    fun isCustomValue(): Boolean = days > 0 && TRASH_KEEP_VALUES.indexOf(days) < 0

    /**
     * 下拉标签 = 预设 + （可选）自定义值。
     *
     * 关键：**标签列表和值列表必须同步生成**。
     * 以前两者各写各的，一旦数量对不上就取越界。
     */
    fun buildLabels(): MutableList<String> {
        val list = mutableListOf(
            labelFor(0), labelFor(7), labelFor(30), labelFor(90)
        )
        if (isCustomValue()) list.add(labelFor(days))
        return list
    }

    /** 当前 days 在标签里的下标；找不到就回到第 0 项（永不越界）。 */
    fun indexOfDays(labels: List<String>): Int {
        val i = labels.indexOf(labelFor(days))
        return if (i >= 0) i else 0
    }

    var labels: MutableList<String> = buildLabels()

    /**
     * 每次整表重建（原因同 bindPresetSpinner）。
     *
     * 复用旧 adapter 只 clear+addAll 时，Spinner 的 mOldSelectedPosition
     * 仍停在旧下标上。新列表一变短，下一帧 layout 就取越界 ->
     * `IndexOutOfBoundsException: Index: 4, Size: 4`（就是本函数曾崩的那个）。
     * 换新 adapter 会让 Spinner 自己重置选中位置。
     */
    fun buildAdapter(): ArrayAdapter<String> {
        val data = buildLabels()
        labels = data
        return object : ArrayAdapter<String>(
            this@setupTrashSettings, R.layout.item_spinner_selected, data
        ) {
            override fun getView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                if (position !in data.indices) return super.getView(0, convertView, parent)
                return super.getView(position, convertView, parent)
            }

            override fun getDropDownView(
                position: Int, convertView: View?, parent: android.view.ViewGroup
            ): View {
                if (position !in data.indices) {
                    return super.getDropDownView(0, convertView, parent)
                }
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.text = data[position]
                // 列表行不能挂监听，否则会抢掉其它行的点击
                tv.setOnClickListener(null)
                tv.isClickable = false
                return tv
            }
        }.also {
            it.setDropDownViewResource(R.layout.item_spinner_dropdown)
        }
    }

    fun apply() {
        prefs?.edit()?.putInt(prefKey, days)?.apply()
    }

    // ⚠️ 时序陷阱：setSelection 的回调由**布局阶段**派发，时机不可控
    // （post{} / 延迟标志都不可靠）。改为只响应**用户真的触摸过**的操作，
    // 程序回显不产生触摸事件，因此天然被忽略。
    var userPicked = false
    sp.setOnTouchListener { _, _ -> userPicked = true; false }
    sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, position: Int, id: Long) {
            if (!userPicked) return
            // 只有前 4 项是预设；末尾的自定义只是展示，选了不改写天数
            val picked = TRASH_KEEP_VALUES.getOrNull(position) ?: return
            days = picked
            apply()
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    // 回显：先装 adapter、再按**标签列表**算下标（顺序反了会留脏下标）
    run {
        labels = buildLabels()
        sp.adapter = buildAdapter()
        sp.setSelection(indexOfDays(labels), false)
    }
    apply()

    // ---- 「自定义」独立按钮：随时可点，不受下拉选中位置限制 ----
    root.findViewById<android.widget.Button?>(R.id.btn_custom_trash_keep)?.setOnClickListener {
        showCustomNumberDialog(
            getString(R.string.title_custom_trash_keep), 1, CUSTOM_VALUE_MAX,
            getString(R.string.msg_trash_keep_invalid),
            if (days > 0) days else 30
        ) { n ->
            days = n
            apply()
            // 自定义值不属于任何预设 -> 重建整表并选中最后一项。
            // （不能往旧 adapter 里 add：那样会留着脏下标）
            labels = buildLabels()
            sp.adapter = buildAdapter()
            sp.setSelection(labels.size - 1, false)
        }
    }
}

// ============================================
// 并发线程数选择器（自动 / 2 / 4 / 8 / 自定义…）
// ============================================

/**
 * 绑定一个线程数 Spinner。
 * @param onChanged 最终值回调：0 = 自动，>0 = 指定线程数
 * @param enabled   父开关是否开启（关闭时置灰禁用）
 */
private fun MainActivity.setupThreadCountSpinner(
    root: View,
    spinnerId: Int,
    containerId: Int,
    prefKey: String,
    enabled: Boolean,
    onChanged: (Int) -> Unit,
    customBtnId: Int = 0
) {
    val spinner = root.findViewById<Spinner?>(spinnerId) ?: return
    val container = root.findViewById<LinearLayout?>(containerId)

    var saved = prefs?.getInt(prefKey, 0) ?: 0

    // 选项：自动 / 2 / 4 / 8 / 自定义（与草稿·备份走同一套 bindPresetSpinner，
    // 共用「✎ N（点此修改）」文案与「自定义行可点击」的行为）
    bindPresetSpinner(
        sp = spinner,
        presetLabels = listOf(getString(R.string.thread_count_auto), "2", "4", "8"),
        presetValues = listOf(0, 2, 4, 8),
        titleRes = R.string.title_custom_thread_count,
        invalidMsgRes = R.string.msg_thread_count_invalid,
        currentValue = { saved },
        applyValue = { n ->
            saved = n
            prefs?.edit()?.putInt(prefKey, n)?.apply()
            onChanged(n)
        },
        customBtn = if (customBtnId != 0) root.findViewById(customBtnId) else null,
        rememberCustom = { n ->
            prefs?.edit()?.putInt("${prefKey}_custom_last", n)?.apply()
        }
    )

    spinner.isEnabled = enabled
    container?.alpha = if (enabled) 1f else 0.4f

}

/**
 * 「系统日志过滤」设置弹窗（2026-11-30）。
 *
 * ## 为什么默认规则是只读
 * 它们是按实测噪音比例挑出来的（约 90% 的 logcat 都来自这些 tag），
 * 允许逐条改会让「恢复默认」变得无路可走。用户真正需要的是**追加**：
 * 换一台设备，噪音源就不一样了。
 *
 * ## 追加规则怎么输入
 * 一个多行 EditText，一行一个关键字。匹配是「包含」而不是严格前缀 ——
 * 用户写 `Foo` 希望连 `FooBar` 一起丢。
 */
internal fun MainActivity.showSystemLogFilterDialog() {
    val ctx: android.content.Context = this
    val density = resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
    }

    root.addView(TextView(ctx).apply {
        text = getString(R.string.msg_sys_log_filter_hint)
        textSize = 12f
        setTextColor(ContextCompat.getColor(ctx, R.color.app_text_secondary))
    }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(12) })

    /*
     * 默认名单：默认**只读**，点「修改默认规则」才展开编辑
     * （2026-12-02 用户要求）。
     *
     * 为什么要多一道门：
     * 这份名单是「实测挑出来的噪音比例最高的一批 tag」，
     * 随手删掉一条可能就把真正的报错一起丢了，而用户往往
     * 是在排查问题时才发现 —— 那时损失已经发生。
     */
    root.addView(TextView(ctx).apply {
        text = getString(R.string.label_sys_log_filter_default)
        textSize = 13f
        setTextColor(ContextCompat.getColor(ctx, R.color.app_text_primary))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    })

    val defaultView = TextView(ctx).apply {
        text = SystemLogCapture.effectiveDefaultBlocklist(ctx).joinToString("  ")
        textSize = 11f
        setTextColor(ContextCompat.getColor(ctx, R.color.app_text_secondary))
        setPadding(0, dp(2), 0, dp(6))
    }
    root.addView(defaultView)

    // 默认名单的编辑框：初始 GONE，点按钮才出现
    val defaultInput = android.widget.EditText(ctx).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        gravity = android.view.Gravity.TOP or android.view.Gravity.START
        minLines = 4
        maxLines = 8
        hint = getString(R.string.hint_sys_log_filter_default)
        setText(SystemLogCapture.effectiveDefaultBlocklist(ctx).joinToString("\n"))
        setPadding(dp(8), dp(8), dp(8), dp(8))
        visibility = android.view.View.GONE
    }
    root.addView(defaultInput, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(120)
    ))

    val editDefaultBtn = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
        text = getString(R.string.btn_edit_default_blocklist)
        isAllCaps = false
        textSize = 13f
        setTextColor(ContextCompat.getColor(ctx, R.color.c_link_lang))
        setPadding(dp(4), dp(6), dp(4), dp(6))
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
    }
    root.addView(editDefaultBtn)

    // 「恢复内置默认」只在用户改过之后才有意义
    val resetDefaultBtn = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
        text = getString(R.string.btn_reset_default_blocklist)
        isAllCaps = false
        textSize = 13f
        setTextColor(ContextCompat.getColor(ctx, R.color.app_text_secondary))
        setPadding(dp(4), dp(6), dp(4), dp(12))
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        visibility = if (SystemLogCapture.hasCustomDefaultBlocklist(ctx)) {
            android.view.View.VISIBLE
        } else {
            android.view.View.GONE
        }
    }
    root.addView(resetDefaultBtn)

    // 追加规则
    root.addView(TextView(ctx).apply {
        text = getString(R.string.label_sys_log_filter_extra)
        textSize = 13f
        setTextColor(ContextCompat.getColor(ctx, R.color.app_text_primary))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    })

    val input = android.widget.EditText(ctx).apply {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        gravity = android.view.Gravity.TOP or android.view.Gravity.START
        minLines = 4
        maxLines = 8
        hint = getString(R.string.hint_sys_log_filter_extra)
        setText(SystemLogCapture.extraBlocklist(ctx).joinToString("\n"))
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }
    root.addView(input, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(120)
    ))

    /*
     * 内置规则有更新时，先问一句「要不要合并」。
     *
     * 只在「用户改过默认名单」且「我们升过版本」时出现一次 ——
     * 没改过的人本来就用最新的内置名单，不需要任何提示。
     */
    if (SystemLogCapture.isDefaultBlocklistOutdated(ctx)) {
        root.addView(TextView(ctx).apply {
            text = getString(R.string.msg_blocklist_update_hint)
            textSize = 12f
            setTextColor(ContextCompat.getColor(ctx, R.color.app_text_primary))
            setPadding(0, dp(4), 0, dp(8))
        })
        root.addView(Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.btn_merge_new_defaults)
            isAllCaps = false
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.c_link_lang))
            setPadding(dp(4), dp(6), dp(4), dp(12))
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            setOnClickListener {
                FontAlertDialog.DlgBuilder(ctx)
                    .setTitle(getString(R.string.title_merge_defaults))
                    .setMessage(getString(R.string.msg_merge_defaults))
                    .setPositiveButton(getString(R.string.btn_merge)) { _, _ ->
                        val n = SystemLogCapture.mergeNewDefaults(ctx)
                        defaultView.text = SystemLogCapture
                            .effectiveDefaultBlocklist(ctx).joinToString("  ")
                        defaultInput.setText(
                            SystemLogCapture.effectiveDefaultBlocklist(ctx).joinToString("\n")
                        )
                        resetDefaultBtn.visibility = android.view.View.VISIBLE
                        SystemLogCapture.stop()
                        SystemLogCapture.start(ctx)
                        toast(getString(R.string.msg_blocklist_merged, n))
                    }
                    .setNegativeButton(getString(R.string.btn_cancel), null)
                    .show()
            }
        })
    }

    val scroll = android.widget.ScrollView(ctx).apply { addView(root) }

    editDefaultBtn.setOnClickListener {
        /*
         * 第一次点「修改默认规则」时弹二次确认。
         *
         * 这是一次性的「你确定要动这个吗」—— 展开之后再点不重复问，
         * 否则改一条规则要确认三遍就没法用了。
         */
        if (defaultInput.visibility != android.view.View.VISIBLE) {
            FontAlertDialog.DlgBuilder(ctx)
                .setTitle(getString(R.string.title_edit_default_blocklist))
                .setMessage(getString(R.string.msg_edit_default_blocklist))
                .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                    defaultInput.visibility = android.view.View.VISIBLE
                    defaultView.visibility = android.view.View.GONE
                    editDefaultBtn.text = getString(R.string.btn_hide_default_blocklist)
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        } else {
            defaultInput.visibility = android.view.View.GONE
            defaultView.visibility = android.view.View.VISIBLE
            editDefaultBtn.text = getString(R.string.btn_edit_default_blocklist)
        }
    }

    resetDefaultBtn.setOnClickListener {
        FontAlertDialog.DlgBuilder(ctx)
            .setTitle(getString(R.string.title_reset_default_blocklist))
            .setMessage(getString(R.string.msg_reset_default_blocklist))
            .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
                SystemLogCapture.resetDefaultBlocklist(ctx)
                defaultView.text = SystemLogCapture.defaultBlocklist().joinToString("  ")
                defaultInput.setText(SystemLogCapture.defaultBlocklist().joinToString("\n"))
                resetDefaultBtn.visibility = android.view.View.GONE
                SystemLogCapture.stop()
                SystemLogCapture.start(ctx)
                toast(getString(R.string.msg_sys_log_filter_saved))
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    FontAlertDialog.DlgBuilder(this)
        .setTitle(getString(R.string.title_sys_log_filter))
        .setView(scroll)
        .setPositiveButton(getString(R.string.btn_confirm)) { _, _ ->
            /* 默认名单：只有展开编辑过才写回，否则保持用户原有设置 */
            if (defaultInput.visibility == android.view.View.VISIBLE) {
                val defaults = defaultInput.text.toString()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toList()
                SystemLogCapture.setCustomDefaultBlocklist(ctx, defaults)
            }

            val lines = input.text.toString()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            SystemLogCapture.setExtraBlocklist(ctx, lines)

            // 采集线程会话开始时缓存过滤规则，重启让它读到新值
            SystemLogCapture.stop()
            SystemLogCapture.start(ctx)
            toast(getString(R.string.msg_sys_log_filter_saved))
        }
        .setNegativeButton(getString(R.string.btn_cancel), null)
        .show()
}

/**
 * 把字节数格式化成「123 B / 45.6 KB / 1.2 MB」。
 *
 * 审计区的占用显示用，不需要精确到个位 —— 用户关心的是「这东西占不占地方」。
 */
internal fun formatBytesForAudit(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val kb = 1024.0
    return when {
        bytes < kb -> "$bytes B"
        bytes < kb * kb -> String.format(java.util.Locale.US, "%.1f KB", bytes / kb)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (kb * kb))
    }
}

/**
 * 删除已导入的字体文件（U7，2026-12-07）。
 *
 * 和「切回系统字体」是两件事：那个只是不用，这个才是真删。
 * 分成两步是因为删文件不可逆 —— 用户可能只是暂时不想用。
 */
