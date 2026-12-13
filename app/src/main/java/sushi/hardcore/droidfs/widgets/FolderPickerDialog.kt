package sushi.hardcore.droidfs.widgets

import android.app.Activity
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textview.MaterialTextView
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeManager
import sushi.hardcore.droidfs.explorers.ExplorerElement
import sushi.hardcore.droidfs.file_operations.OperationFile
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.widgets.EditTextDialog

/** 复制/剪切时选择目标文件夹, 只列出文件夹, 可以切换到其他已解锁的卷。 */
class FolderPickerDialog(
    private val context: Activity,
    private val volumeManager: VolumeManager,
    private val currentVolumeId: Int,
    private val isMove: Boolean,
    private val srcVolumeId: Int,
    private val sources: List<OperationFile>,
    /** 主界面当前的排序方式 (每次打开目录时读取, 所以和主界面保持同步) */
    private val sortOrder: () -> String,
    private val foldersFirst: Boolean,
    /** 打开主界面的排序对话框, 选择完成后调用传入的回调 */
    private val showSortDialog: (onChanged: () -> Unit) -> Unit,
    private val onPicked: (volumeId: Int, directoryPath: String) -> Unit,
    private val onCancelled: () -> Unit,
) {
    private var volumeId = currentVolumeId
    private var path = "/"
    private var folders: List<ExplorerElement> = emptyList()
    private lateinit var dialog: AlertDialog
    private lateinit var locationText: MaterialTextView
    private lateinit var listView: ListView

    private fun volumeName(id: Int): String {
        return volumeManager.listVolumes().firstOrNull { it.first == id }?.second?.shortName ?: ""
    }

    /** 正在复制/移动的文件夹本身及其子目录不能作为目标 */
    private fun isInsideSources(directoryPath: String): Boolean {
        return volumeId == srcVolumeId && sources.any {
            it.isDirectory && (directoryPath == it.srcPath || PathUtils.isChildOf(directoryPath, it.srcPath))
        }
    }

    private fun open(newVolumeId: Int, newPath: String) {
        val elements = volumeManager.getVolume(newVolumeId)?.readDir(newPath)
        if (elements == null) {
            Toast.makeText(context, R.string.folder_picker_read_failed, Toast.LENGTH_SHORT).show()
            return
        }
        volumeId = newVolumeId
        path = newPath
        folders = elements
            .filter { it.isDirectory && it.name != "." && it.name != ".." && !isInsideSources(it.fullPath) }
            .toMutableList()
            .also { ExplorerElement.sortBy(sortOrder(), foldersFirst, it) }
        val names = ArrayList<String>()
        if (path != "/") {
            names.add(context.getString(R.string.folder_picker_parent))
        }
        folders.forEach { names.add("📁  " + it.name) }
        listView.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, names)
        locationText.text = context.getString(R.string.folder_picker_location, volumeName(volumeId), path)
        // 原来的位置不能作为目标, 否则文件会覆盖它自己
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled =
            volumeId != srcVolumeId || sources.none { it.parentPath.ifEmpty { "/" } == path }
    }

    private fun createFolder() {
        EditTextDialog(context, R.string.enter_folder_name)
            .onSubmit { name ->
                if (name.isEmpty()) {
                    Toast.makeText(context, R.string.error_filename_empty, Toast.LENGTH_SHORT).show()
                } else {
                    val newPath = PathUtils.pathJoin(path, name)
                    if (volumeManager.getVolume(volumeId)?.mkdir(newPath) == true) {
                        open(volumeId, newPath)
                    } else {
                        Toast.makeText(context, R.string.error_mkdir, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun chooseVolume() {
        val volumes = volumeManager.listVolumes().sortedBy { it.first }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.folder_picker_switch_volume)
            .setItems(volumes.map { it.second.shortName }.toTypedArray()) { _, i ->
                open(volumes[i].first, "/")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun show() {
        val padding = (20 * context.resources.displayMetrics.density).toInt()
        locationText = MaterialTextView(context).apply {
            setPadding(padding, padding / 2, padding, 0)
        }
        val switchButton = MaterialButton(context).apply {
            setText(R.string.folder_picker_switch_volume)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = padding }
            isEnabled = volumeManager.getVolumeCount() > 1
            setOnClickListener { chooseVolume() }
        }
        val newFolderButton = MaterialButton(context).apply {
            setText(R.string.folder_picker_new_folder)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = padding / 2 }
            setOnClickListener { createFolder() }
        }
        val sortButton = ImageButton(context).apply {
            // 和主界面工具栏用同一个排序图标
            setImageResource(R.drawable.icon_sort)
            val tint = TypedValue()
            if (context.theme.resolveAttribute(R.attr.menuIconColor, tint, true)) {
                imageTintList = ColorStateList.valueOf(tint.data)
            }
            contentDescription = context.getString(R.string.sort_by)
            val outValue = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            layoutParams = LinearLayout.LayoutParams(padding * 2, padding * 2).apply { marginStart = padding / 2 }
            setOnClickListener { showSortDialog { open(volumeId, path) } }
        }
        listView = object : ListView(context) {
            override fun onMeasure(w: Int, h: Int) {
                // 固定高度, 切换目录时窗口不跳动, 也给底部按钮留出空间
                var height = resources.displayMetrics.heightPixels * 3 / 5
                if (View.MeasureSpec.getMode(h) != View.MeasureSpec.UNSPECIFIED) {
                    height = minOf(height, View.MeasureSpec.getSize(h))
                }
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            val parentRows = if (path == "/") 0 else 1
            if (position < parentRows) {
                open(volumeId, PathUtils.getParentPath(path))
            } else {
                open(volumeId, folders[position - parentRows].fullPath)
            }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(locationText)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(switchButton)
                addView(newFolderButton)
                addView(sortButton)
            })
            addView(listView)
        }
        dialog = MaterialAlertDialogBuilder(context)
            .setView(content)
            .setCancelable(false)
            .setBackgroundInsetTop(padding / 2)
            .setPositiveButton(if (isMove) R.string.folder_picker_move_here else R.string.folder_picker_copy_here) { _, _ ->
                onPicked(volumeId, path)
            }
            .setNeutralButton(R.string.folder_picker_later, null)
            .setNegativeButton(R.string.cancel) { _, _ -> onCancelled() }
            .show()
        dialog.window?.setGravity(Gravity.TOP)
        open(currentVolumeId, "/")
    }
}
