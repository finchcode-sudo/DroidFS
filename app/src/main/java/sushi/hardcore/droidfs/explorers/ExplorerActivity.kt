package sushi.hardcore.droidfs.explorers

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import sushi.hardcore.droidfs.CameraActivity
import sushi.hardcore.droidfs.Constants
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.MainActivity
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.SettingsActivity
import sushi.hardcore.droidfs.adapters.IconTextDialogAdapter
import sushi.hardcore.droidfs.file_operations.FileOperationService
import sushi.hardcore.droidfs.file_operations.OperationFile
import sushi.hardcore.droidfs.filesystems.Stat
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.widgets.ImportProgressDialog
import sushi.hardcore.droidfs.widgets.DuplicatesDialog
import sushi.hardcore.droidfs.widgets.EditTextDialog
import sushi.hardcore.droidfs.widgets.FolderPickerDialog

class ExplorerActivity : BaseExplorerActivity() {
    companion object {
        private enum class ItemsActions {NONE, COPY, MOVE}

        // 剪贴板是全局的(不属于某一个界面), 这样可以在一个卷里复制/剪切, 切到另一个卷再粘贴
        private var clipAction = ItemsActions.NONE
        private var clipSrcVolumeId = -1
        private val clipItems = ArrayList<OperationFile>()
    }

    override val rememberLocation = true
    private var usf_decrypt = false
    private var usf_share = false
    private var currentItemAction: ItemsActions
        get() = clipAction
        set(value) { clipAction = value }
    private val itemsToProcess: ArrayList<OperationFile>
        get() = clipItems
    private val unsafeFeaturesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        loadUnsafeFeatures()
    }
    private val pickFromOtherVolumes = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.let { resultIntent ->
                val srcVolumeId = resultIntent.getIntExtra("volumeId", -1)
                val srcEncryptedVolume = app.volumeManager.getVolume(srcVolumeId)!!
                val path = resultIntent.getStringExtra("path")
                if (path == null){ //multiples elements
                    val paths = resultIntent.getStringArrayListExtra("paths")
                    val types = resultIntent.getIntegerArrayListExtra("types")
                    if (types != null && paths != null){
                        object : LoadingTask<List<OperationFile>>(this, R.string.discovering_files) {
                            override suspend fun doTask(): List<OperationFile> {
                                val operationFiles = ArrayList<OperationFile>()
                                for (i in paths.indices) {
                                    operationFiles.add(OperationFile(paths[i], types[i]))
                                    if (types[i] == Stat.S_IFDIR) {
                                        srcEncryptedVolume.recursiveMapFiles(paths[i])?.forEach {
                                            operationFiles.add(OperationFile.fromExplorerElement(it))
                                        }
                                    }
                                }
                                return operationFiles
                            }
                        }.startTask(lifecycleScope) { operationFiles ->
                            importFilesFromVolume(srcVolumeId, operationFiles)
                        }
                    }
                } else {
                    importFilesFromVolume(srcVolumeId, arrayListOf(OperationFile(path, Stat.S_IFREG)))
                }
            }
        }
    }
    private val pickFiles = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            for (uri in uris) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (e: SecurityException) {
                    // GetContent 返回的 uri 很多时候本来就不支持持久授权，失败属正常情况，忽略即可
                    e.printStackTrace()
                }
            }
            importFilesFromUris(uris) {
                onImportComplete(uris)
            }
        }
    }
    private val pickExportDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val items = explorerAdapter.selectedItems.map { i -> explorerElements[i] }
            activityScope.launch {
                val result = fileOperationService.exportFiles(volumeId, items, uri)
                onTaskResult(result, R.string.export_failed, R.string.success_export)
            }
        }
        unselectAll()
    }
    private val pickImportDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { rootUri ->
        rootUri?.let {
            contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val tree = DocumentFile.fromTreeUri(this, it)!! //non-null after Lollipop
            val operation = OperationFile(PathUtils.pathJoin(currentDirectoryPath, tree.name!!), Stat.S_IFDIR)
            checkPathOverwrite(arrayListOf(operation), currentDirectoryPath) { checkedOperation ->
                checkedOperation?.let {
                    activityScope.launch {
                        val result = fileOperationService.importDirectory(volumeId, checkedOperation[0].dstPath!!, tree)
                        onTaskResult(result.taskResult, R.string.import_failed) {
                            onImportComplete(result.uris, tree)
                        }
                        refreshCurrentDirectory()
                    }
                }
            }
        }
    }

    private fun importFilesFromVolume(srcVolumeId: Int, operationFiles: List<OperationFile>) {
        checkPathOverwrite(operationFiles, currentDirectoryPath) { items ->
            if (items != null) {
                // stop loading thumbnails while writing files
                explorerAdapter.loadThumbnails = false
                activityScope.launch {
                    onTaskResult(
                        fileOperationService.copyElements(
                            volumeId,
                            items,
                            srcVolumeId
                        ), R.string.import_failed, R.string.success_import
                    )
                    explorerAdapter.loadThumbnails = true
                    refreshCurrentDirectory()
                }
            }
        }

    }

    private fun onImportComplete(urisToWipe: List<Uri>, rootFile: DocumentFile? = null) {
        Toast.makeText(this, R.string.success_import, Toast.LENGTH_SHORT).show()
    }

    override fun loadUnsafeFeatures() {
        super.loadUnsafeFeatures()
        usf_decrypt = sharedPrefs.getBoolean("usf_decrypt", false)
        usf_share = sharedPrefs.getBoolean("usf_share", false)
    }

    override fun init() {
        super.init()
        findViewById<FloatingActionButton>(R.id.fab).setOnClickListener {
            if (currentItemAction != ItemsActions.NONE){
                openDialogCreateFolder()
            } else {
                val adapter = IconTextDialogAdapter(this)
                adapter.items = listOf(
                    listOf("importFromOtherVolumes", R.string.import_from_other_volume, R.drawable.icon_transfer),
                    listOf("importFiles", R.string.import_files, R.drawable.icon_encrypt),
                    listOf("importFolder", R.string.import_folder, R.drawable.icon_import_folder),
                    listOf("createFile", R.string.new_file, R.drawable.icon_file_unknown),
                    listOf("createFolder", R.string.mkdir, R.drawable.icon_create_new_folder),
                    listOf("camera", R.string.camera, R.drawable.icon_photo)
                )
                MaterialAlertDialogBuilder(this)
                    .setSingleChoiceItems(adapter, -1){ thisDialog, which ->
                        when (adapter.getItem(which)){
                            "importFromOtherVolumes" -> {
                                val intent = Intent(this, MainActivity::class.java)
                                intent.action = "pick"
                                pickFromOtherVolumes.launch(intent)
                            }
                            "importFiles" -> {
                                app.isStartingExternalApp = true
                                pickFiles.launch("*/*")
                            }
                            "importFolder" -> {
                                app.isStartingExternalApp = true
                                pickImportDirectory.launch(null)
                            }
                            "createFile" -> {
                                createNewFile {
                                    encryptedVolume.closeFile(it)
                                    refreshCurrentDirectory()
                                    invalidateOptionsMenu()
                                }
                            }
                            "createFolder" -> {
                                openDialogCreateFolder()
                            }
                            "camera" -> {
                                val intent = Intent(this, CameraActivity::class.java)
                                intent.putExtra("path", currentDirectoryPath)
                                intent.putExtra("volumeId", volumeId)
                                startActivity(intent)
                            }
                        }
                        thisDialog.dismiss()
                    }
                    .setTitle(getString(R.string.add))
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onExplorerElementLongClick(position: Int) {
        super.onExplorerElementLongClick(position)
        cancelItemAction()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.explorer, menu)
        val result = super.onCreateOptionsMenu(menu)
        if (currentItemAction != ItemsActions.NONE) {
            menu.findItem(R.id.validate).isVisible = true
            menu.findItem(R.id.lock).isVisible = false
            menu.findItem(R.id.close).isVisible = false
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
        } else {
            if (usf_share){
                menu.findItem(R.id.share).isVisible = false
            }
            val anyItemSelected = explorerAdapter.selectedItems.isNotEmpty()
            menu.findItem(R.id.select_all).isVisible = anyItemSelected
            menu.findItem(R.id.delete).isVisible = anyItemSelected
            val selectedDirs = explorerAdapter.selectedItems.map { explorerElements[it] }.filter { it.isDirectory }
            menu.findItem(R.id.pin).apply {
                isVisible = selectedDirs.isNotEmpty()
                if (isVisible) {
                    val pinned = getPinnedFolders()
                    setTitle(if (selectedDirs.all { it.fullPath in pinned }) R.string.unpin_folder else R.string.pin_folder)
                }
            }
            menu.findItem(R.id.copy).isVisible = anyItemSelected
            menu.findItem(R.id.cut).isVisible = anyItemSelected
            menu.findItem(R.id.decrypt).isVisible = anyItemSelected && usf_decrypt
            menu.findItem(R.id.dissolve_folder).isVisible = explorerAdapter.selectedItems.any { explorerElements[it].isDirectory }
            menu.findItem(R.id.find_duplicates).isVisible = explorerAdapter.selectedItems.size > 1 ||
                    explorerAdapter.selectedItems.any { explorerElements[it].isDirectory }
            if (anyItemSelected && usf_share){
                var containsDir = false
                for (i in explorerAdapter.selectedItems) {
                    if (explorerElements[i].isDirectory) {
                        containsDir = true
                        break
                    }
                }
                if (!containsDir) {
                    menu.findItem(R.id.share).isVisible = true
                }
            }
        }
        return result
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                cancelItemAction()
                super.onOptionsItemSelected(item)
            }
            R.id.select_all -> {
                explorerAdapter.selectAll()
                invalidateOptionsMenu()
                true
            }
            R.id.pin -> {
                val paths = explorerAdapter.selectedItems.map { explorerElements[it] }.filter { it.isDirectory }.map { it.fullPath }
                val pinned = getPinnedFolders().toMutableSet()
                if (paths.all { it in pinned }) pinned.removeAll(paths.toSet()) else pinned.addAll(paths)
                setPinnedFolders(pinned)
                displayExplorerElements()
                true
            }
            R.id.cut -> {
                for (i in explorerAdapter.selectedItems){
                    itemsToProcess.add(OperationFile.fromExplorerElement(explorerElements[i]))
                }
                clipSrcVolumeId = volumeId
                currentItemAction = ItemsActions.MOVE
                unselectAll()
                showFolderPicker()
                true
            }
            R.id.copy -> {
                for (i in explorerAdapter.selectedItems){
                    itemsToProcess.add(OperationFile.fromExplorerElement(explorerElements[i]))
                }
                clipSrcVolumeId = volumeId
                currentItemAction = ItemsActions.COPY
                unselectAll()
                showFolderPicker()
                true
            }
            R.id.validate -> {
                paste(volumeId, currentDirectoryPath)
                true
            }
            R.id.delete -> {
                val size = explorerAdapter.selectedItems.size
                val dialog = MaterialAlertDialogBuilder(this)
                dialog.setTitle(R.string.warning)
                dialog.setPositiveButton(R.string.ok) { _, _ ->
                    val items = explorerAdapter.selectedItems.map { i -> explorerElements[i] }
                    activityScope.launch {
                        fileOperationService.removeElements(volumeId, items)?.let { failedItem ->
                            MaterialAlertDialogBuilder(this@ExplorerActivity)
                                .setTitle(R.string.error)
                                .setMessage(getString(R.string.remove_failed, failedItem))
                                .setPositiveButton(R.string.ok, null)
                                .show()
                        }
                        refreshCurrentDirectory()
                    }
                    unselectAll()
                }
                dialog.setNegativeButton(R.string.cancel, null)
                if (size > 1) {
                    dialog.setMessage(getString(R.string.multiple_delete_confirm, explorerAdapter.selectedItems.size.toString()))
                } else {
                    dialog.setMessage(getString(
                        R.string.single_delete_confirm,
                        explorerAdapter.explorerElements[explorerAdapter.selectedItems.first()].name
                    ))
                }
                dialog.show()
                true
            }
            R.id.share -> {
                val files = explorerAdapter.selectedItems.map { i ->
                    explorerElements[i].let {
                        Pair(it.fullPath, it.stat.size)
                    }
                }
                app.isExporting = true
                object : LoadingTask<Pair<Intent?, Int?>>(this, R.string.loading_msg_export) {
                    override suspend fun doTask(): Pair<Intent?, Int?> {
                        return fileShare.share(files, volumeId)
                    }
                }.startTask(lifecycleScope) { (intent, error) ->
                    if (intent == null) {
                        onExportFailed(error!!)
                    } else {
                        app.isStartingExternalApp = true
                        startActivity(Intent.createChooser(intent, getString(R.string.share_chooser)))
                    }
                    app.isExporting = false
                }
                unselectAll()
                true
            }
            R.id.decrypt -> {
                app.isStartingExternalApp = true
                pickExportDirectory.launch(null)
                true
            }
            R.id.dissolve_folder -> {
                val dirs = explorerAdapter.selectedItems.map { i -> explorerElements[i] }.filter { it.isDirectory }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.warning)
                    .setMessage(R.string.dissolve_folder_confirm)
                    .setPositiveButton(R.string.ok) { _, _ ->
                        unselectAll()
                        dissolveFolders(dirs)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                true
            }
            R.id.find_duplicates -> {
                val items = explorerAdapter.selectedItems.map { i -> explorerElements[i] }
                unselectAll()
                findDuplicates(items)
                true
            }
            R.id.unsafe_features -> {
                unsafeFeaturesLauncher.launch(Intent(this, SettingsActivity::class.java).apply {
                    putExtra("screen", "UnsafeFeaturesSettingsFragment")
                })
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /** 把每个文件夹里的内容移到它的上一级, 再删掉空文件夹; 重名的在名字后加 (n) */
    private fun dissolveFolders(dirs: List<ExplorerElement>) {
        activityScope.launch {
            val failedPath = withContext(Dispatchers.IO) {
                for (dir in dirs) {
                    val parent = dir.parentPath.ifEmpty { "/" }
                    val children = encryptedVolume.readDir(dir.fullPath) ?: return@withContext dir.fullPath
                    for (child in children) {
                        if (child.isParentFolder || child.name == "." || child.name == "..") continue
                        val dot = child.name.lastIndexOf('.')
                        val (base, ext) = if (child.isDirectory || dot <= 0) {
                            Pair(child.name, "")
                        } else {
                            Pair(child.name.substring(0, dot), child.name.substring(dot))
                        }
                        var dstName = child.name
                        var n = 1
                        while (encryptedVolume.pathExists(PathUtils.pathJoin(parent, dstName))) {
                            dstName = "$base ($n)$ext"
                            n++
                        }
                        if (!encryptedVolume.rename(child.fullPath, PathUtils.pathJoin(parent, dstName))) {
                            return@withContext child.fullPath
                        }
                    }
                    if (!encryptedVolume.rmdir(dir.fullPath)) {
                        return@withContext dir.fullPath
                    }
                }
                null
            }
            if (failedPath != null) {
                MaterialAlertDialogBuilder(this@ExplorerActivity)
                    .setTitle(R.string.error)
                    .setMessage(getString(R.string.dissolve_failed, failedPath))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            refreshCurrentDirectory()
        }
    }

    private fun findDuplicates(items: List<ExplorerElement>) {
        activityScope.launch {
            val progress = FileOperationService.ImportProgress()
            val progressDialog = ImportProgressDialog(this@ExplorerActivity, progress, R.string.find_duplicates_progress_title) {
                fileOperationService.cancelOperation(progress.taskId)
            }
            progressDialog.show()
            val result = try {
                fileOperationService.findDuplicates(volumeId, items, progress)
            } finally {
                progressDialog.dismiss()
            }
            onTaskResult(result.taskResult, R.string.error) {
                val report = result.report!!
                if (report.groups.isEmpty() && report.unreadable.isEmpty()) {
                    Toast.makeText(this@ExplorerActivity, R.string.no_duplicates_found, Toast.LENGTH_LONG).show()
                } else {
                    DuplicatesDialog(this@ExplorerActivity, report, ::deleteDuplicates).show()
                }
            }
        }
    }

    /** @param keptCopies 每个有文件要删除的组里, 保留下来的那些副本 */
    private fun deleteDuplicates(toDelete: List<ExplorerElement>, keptCopies: List<List<ExplorerElement>>) {
        activityScope.launch {
            // 扫描之后文件可能已经变动: 要保留的副本不在了就一个都不删
            val stillSafe = withContext(Dispatchers.IO) {
                keptCopies.all { copies ->
                    copies.any { encryptedVolume.getAttr(it.fullPath)?.size == it.stat.size }
                }
            }
            if (!stillSafe) {
                MaterialAlertDialogBuilder(this@ExplorerActivity)
                    .setTitle(R.string.error)
                    .setMessage(R.string.duplicates_changed)
                    .setPositiveButton(R.string.ok, null)
                    .show()
                return@launch
            }
            fileOperationService.removeElements(volumeId, toDelete)?.let { failedItem ->
                MaterialAlertDialogBuilder(this@ExplorerActivity)
                    .setTitle(R.string.error)
                    .setMessage(getString(R.string.remove_failed, failedItem))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            refreshCurrentDirectory()
        }
    }

    private fun showFolderPicker() {
        FolderPickerDialog(
            this,
            app.volumeManager,
            volumeId,
            currentItemAction == ItemsActions.MOVE,
            clipSrcVolumeId,
            itemsToProcess.toList(),
            { sharedPrefs.getString(Constants.SORT_ORDER_KEY, "name") ?: "name" },
            sharedPrefs.getBoolean("folders_first", true),
            ::showSortDialog,
            onPicked = ::paste,
            onCancelled = {
                cancelItemAction()
                invalidateOptionsMenu()
            },
        ).show()
    }

    /** 把剪贴板里的项目粘贴到指定卷的指定目录。同一卷内的移动要求目标就是当前打开的卷。 */
    private fun paste(dstVolumeId: Int, dstDirectoryPath: String) {
        val srcVolumeId = clipSrcVolumeId
        val srcVolume = app.volumeManager.getVolume(srcVolumeId)
        val dstVolume = app.volumeManager.getVolume(dstVolumeId)
        if (srcVolume == null || dstVolume == null) {
            // 复制/剪切时所在的卷 (或目标卷) 已经被锁定
            cancelItemAction()
            invalidateOptionsMenu()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(R.string.clipboard_volume_closed)
                .setPositiveButton(R.string.ok, null)
                .show()
            return
        }
        val crossVolume = srcVolumeId != dstVolumeId
        if (currentItemAction == ItemsActions.COPY || (currentItemAction == ItemsActions.MOVE && crossVolume)) {
            val isMove = currentItemAction == ItemsActions.MOVE
            // 跨卷剪切 = 先复制过去, 成功后再删除源卷里的原文件
            val sources = itemsToProcess.toList()
            object : LoadingTask<Pair<List<OperationFile>, String?>>(this, R.string.discovering_files) {
                override suspend fun doTask(): Pair<List<OperationFile>, String?> {
                    // 上一次粘贴被取消时留下的目标路径不能沿用, 目标文件夹可能已经换了
                    sources.forEach {
                        it.dstPath = null
                        it.overwriteConfirmed = false
                    }
                    val items = sources.toMutableList()
                    for (dir in sources.filter { it.isDirectory }) {
                        // 有任何一层目录读不出来就整个放弃, 否则漏掉的文件会在剪切时被删除
                        val children = srcVolume.recursiveMapFiles(dir.srcPath)
                            ?: return Pair(items, dir.srcPath)
                        children.forEach { items.add(OperationFile.fromExplorerElement(it)) }
                    }
                    return Pair(items, null)
                }
            }.startTask(lifecycleScope) { (items, unreadableDir) ->
                if (unreadableDir != null) {
                    cancelItemAction()
                    invalidateOptionsMenu()
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.error)
                        .setMessage(getString(R.string.paste_unreadable_dir, unreadableDir))
                        .setPositiveButton(R.string.ok, null)
                        .show()
                    return@startTask
                }
                checkPathOverwrite(items, dstDirectoryPath, dstVolume) {
                    it?.let { checkedItems ->
                        activityScope.launch {
                            onTaskResult(
                                fileOperationService.copyElements(dstVolumeId, checkedItems, srcVolumeId),
                                R.string.copy_failed,
                                if (isMove) R.string.move_success else R.string.copy_success,
                                onSuccess = if (isMove) {
                                    {
                                        Toast.makeText(this@ExplorerActivity, R.string.move_success, Toast.LENGTH_SHORT).show()
                                        activityScope.launch {
                                            val elements = sources.map { f ->
                                                ExplorerElement(f.name, Stat(f.type, 0, 0), f.parentPath)
                                            }
                                            fileOperationService.removeElements(srcVolumeId, elements)?.let { failed ->
                                                MaterialAlertDialogBuilder(this@ExplorerActivity)
                                                    .setTitle(R.string.error)
                                                    .setMessage(getString(R.string.remove_failed, failed))
                                                    .setPositiveButton(R.string.ok, null)
                                                    .show()
                                            }
                                        }
                                    }
                                } else null,
                            )
                            refreshCurrentDirectory()
                        }
                    }
                    cancelItemAction()
                    invalidateOptionsMenu()
                }
            }
        } else if (currentItemAction == ItemsActions.MOVE){
            itemsToProcess.forEach {
                it.dstPath = PathUtils.pathJoin(dstDirectoryPath, it.name)
                it.overwriteConfirmed = false // reset the field in case of a previous cancelled move
            }
            val toMove = ArrayList<OperationFile>(itemsToProcess.size)
            val toClean = ArrayList<String>()
            prepareFilesForMove(
                itemsToProcess,
                toMove,
                toClean,
            ) {
                activityScope.launch {
                    onTaskResult(
                        fileOperationService.moveElements(dstVolumeId, toMove, toClean),
                        R.string.move_failed,
                        R.string.move_success,
                    )
                    refreshCurrentDirectory()
                }
                cancelItemAction()
                invalidateOptionsMenu()
            }
        }
    }

    /**
     * Ask the user what to do if an item would overwrite another item in case of a move.
     *
     * All [OperationFile] must have a non-null [dstPath][OperationFile.dstPath].
     */
    private fun checkMoveOverwrite(items: List<OperationFile>, callback: (List<OperationFile>?) -> Unit) {
        for (item in items) {
            if (encryptedVolume.pathExists(item.dstPath!!) && !item.overwriteConfirmed) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.warning)
                    .setMessage(
                        getString(
                            if (item.isDirectory) {
                                R.string.dir_overwrite_question
                            } else {
                                R.string.file_overwrite_question
                            },
                            item.dstPath!!
                        )
                    )
                    .setPositiveButton(R.string.yes) {_, _ ->
                        item.overwriteConfirmed = true
                        checkMoveOverwrite(items, callback)
                    }.setNegativeButton(R.string.no) { _, _ ->
                        EditTextDialog(this, R.string.enter_new_name).setSelectedText(item.name)
                            .onSubmit {
                                item.dstPath = PathUtils.pathJoin(PathUtils.getParentPath(item.dstPath!!), it)
                                checkMoveOverwrite(items, callback)
                            }.show()
                    }
                    .show()
                return
            }
        }
        callback(items)
    }

    /**
     * Check for destination overwriting in case of a move operation.
     *
     * If the user decides to merge the content of a folder, the function recursively tests all
     * children of the source folder to see if they will overwrite.
     *
     * The items to be moved are stored in [toMove]. We also need to keep track of the merged
     * folders to delete them after the move. These folders are stored in [toClean].
     */
    private fun prepareFilesForMove(
        items: List<OperationFile>,
        toMove: ArrayList<OperationFile>,
        toClean: ArrayList<String>,
        onReady: () -> Unit
    ) {
        checkMoveOverwrite(items) { checkedItems ->
            checkedItems?.let {
                for (item in checkedItems) {
                    if (!item.overwriteConfirmed || !item.isDirectory) {
                        toMove.add(item)
                    }
                }
                val toCheck = mutableListOf<OperationFile>()
                for (item in checkedItems) {
                    if (item.overwriteConfirmed && item.isDirectory) {
                        val children = encryptedVolume.readDir(item.srcPath)
                        children?.map {
                            OperationFile(it.fullPath, it.stat.type, PathUtils.pathJoin(item.dstPath!!, it.name))
                        }?.let { toCheck.addAll(it) }
                        toClean.add(item.srcPath)
                    }
                }
                if (toCheck.isEmpty()) {
                    onReady()
                } else {
                    prepareFilesForMove(toCheck, toMove, toClean, onReady)
                }
            }
        }
    }

    private fun cancelItemAction() {
        if (currentItemAction != ItemsActions.NONE){
            currentItemAction = ItemsActions.NONE
            itemsToProcess.clear()
        }
    }
}
