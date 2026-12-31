package sushi.hardcore.droidfs.file_viewers

import android.annotation.SuppressLint
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Menu
import android.view.MotionEvent
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.R
import java.io.File

class TextEditor: FileViewerActivity() {
    private lateinit var fileName: String
    private lateinit var editor: EditText
    private var changedSinceLastSave = false
    private var wordWrap = true

    override fun getFileType(): String {
        return "text"
    }

    override fun viewFile() {
        fileName = File(fileViewerViewModel.filePath!!).name
        title = fileName
        loadWholeFile(fileViewerViewModel.filePath!!) {
            try {
                loadLayout(String(it))
                onBackPressedDispatcher.addCallback(this) {
                    checkSaveAndExit()
                }
            } catch (e: OutOfMemoryError){
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(R.string.outofmemoryerror_msg)
                    .setCancelable(false)
                    .setPositiveButton(R.string.ok) { _, _ -> goBackToExplorer()}
                    .show()
            }
        }
    }
    // 双击默认只选一个"词", 遇到 % & = : 就断开; 双击落在链接上时改为选中整条链接
    private val linkRegex = Regex("(?i)(?:[a-z][a-z0-9+.-]*://|magnet:\\?|mailto:)\\S+")

    private fun selectWholeLink() {
        val text = editor.text
        val sel = editor.selectionStart.coerceAtLeast(0)
        if (sel >= text.length) return
        var start = sel
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = sel
        while (end < text.length && !text[end].isWhitespace()) end++
        val match = linkRegex.findAll(text.substring(start, end)).firstOrNull {
            sel >= start + it.range.first && sel <= start + it.range.last + 1
        } ?: return
        editor.setSelection(start + match.range.first, start + match.range.last + 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLinkSelection() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    // 等系统先完成选词, 再扩大选区
                    editor.post { selectWholeLink() }
                }
                return false
            }
        })
        editor.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            false
        }
    }

    private fun loadLayout(fileContent: String){
        if (wordWrap){
            setContentView(R.layout.activity_text_editor_wrap)
        } else {
            setContentView(R.layout.activity_text_editor)
        }
        applyInsets()
        ViewCompat.requestApplyInsets((findViewById<ViewGroup>(android.R.id.content)))
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        editor = findViewById(R.id.text_editor)
        editor.setText(fileContent)
        setupLinkSelection()
        editor.addTextChangedListener(object: TextWatcher {
            override fun afterTextChanged(s: Editable?) {
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!changedSinceLastSave){
                    changedSinceLastSave = true
                    @SuppressLint("SetTextI18n")
                    title = "*$fileName"
                }
            }
        })
    }
    private fun save(): Boolean{
        var success = false
        val content = editor.text.toString().toByteArray()
        val fileHandle = encryptedVolume.openFileWriteMode(fileViewerViewModel.filePath!!)
        if (fileHandle != -1L) {
            var offset: Long = 0
            while (offset < content.size && encryptedVolume.write(fileHandle, offset, content, offset, content.size.toLong()).also { offset += it } > 0) {}
            if (offset == content.size.toLong()){
                success = encryptedVolume.truncate(fileViewerViewModel.filePath!!, offset)
            }
            encryptedVolume.closeFile(fileHandle)
        }
        if (success){
            Toast.makeText(this, getString(R.string.file_saved), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
        return success
    }

    private fun checkSaveAndExit(){
        if (changedSinceLastSave){
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.warning)
                .setMessage(R.string.ask_save)
                .setPositiveButton(R.string.save) { _, _ ->
                    if (save()){
                        goBackToExplorer()
                    }
                }
                .setNegativeButton(R.string.discard){ _, _ -> goBackToExplorer()}
                .show()
        } else {
            goBackToExplorer()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.text_editor, menu)
        menu.findItem(R.id.word_wrap).isChecked = wordWrap
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId){
            android.R.id.home -> {
                checkSaveAndExit()
            }
            R.id.menu_save -> {
                if (save()){
                    changedSinceLastSave = false
                    title = fileName
                }
            }
            R.id.word_wrap -> {
                wordWrap = !item.isChecked
                loadLayout(editor.text.toString())
                invalidateOptionsMenu()
            }
            else -> super.onOptionsItemSelected(item)
        }
        return true
    }
}
