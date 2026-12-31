package sushi.hardcore.droidfs.adapters

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeManager
import sushi.hardcore.droidfs.filesystems.EncryptedVolume

class VolumeAdapter(
    private val context: Context,
    private val volumeDatabase: VolumeDatabase,
    private val volumeManager: VolumeManager,
    private val allowSelection: Boolean,
    private val showReadOnly: Boolean,
    private val listener: Listener,
) : SelectableAdapter<VolumeData>(listener::onSelectionChanged) {
    private val inflater: LayoutInflater = LayoutInflater.from(context)
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    lateinit var volumes: List<VolumeData>

    init {
        reloadVolumes()
        volumeManager.observe(object : VolumeManager.Observer {
            override fun onVolumeStateChanged(volume: VolumeData) {
                notifyItemChanged(volumes.indexOf(volume))
            }

            @SuppressLint("NotifyDataSetChanged")
            override fun onAllVolumesClosed() {
                notifyDataSetChanged()
            }
        })
    }

    companion object {
        private const val ORDER_KEY = "volume_order"
    }

    interface Listener {
        fun onSelectionChanged(size: Int)
        fun onVolumeItemClick(volume: VolumeData, position: Int)
        fun onVolumeItemLongClick()
    }

    override fun getItems(): List<VolumeData> {
        return volumes
    }

    private fun savedOrder(): List<String> =
        (prefs.getString(ORDER_KEY, "") ?: "").split(",").filter { it.isNotEmpty() }

    private fun reloadVolumes() {
        val all = if (showReadOnly) {
            volumeDatabase.getVolumes()
        } else {
            volumeDatabase.getVolumes().filter { v -> v.canWrite(context.filesDir.path) }
        }
        // 按用户调整过的顺序排, 新增的卷排在最后 (sortedBy 是稳定排序)
        val index = savedOrder().withIndex().associate { it.value to it.index }
        volumes = all.sortedBy { index[it.uuid] ?: Int.MAX_VALUE }
    }

    /** 把 from 处的卷拖到 to 处, 选中状态跟着走, 并记住顺序 */
    fun moveItem(from: Int, to: Int) {
        if (from == to || from !in volumes.indices || to !in volumes.indices) return
        val list = volumes.toMutableList()
        list.add(to, list.removeAt(from))
        volumes = list
        val uuids = list.map { it.uuid }
        prefs.edit().putString(ORDER_KEY, (uuids + savedOrder().filter { it !in uuids }).joinToString(",")).apply()
        selectedItems = selectedItems.map {
            when {
                it == from -> to
                from < to && it in (from + 1)..to -> it - 1
                from > to && it in to until from -> it + 1
                else -> it
            }
        }.toMutableSet()
        notifyItemMoved(from, to)
    }

    /** 拖动结束后重新绑定, 让点击监听里的位置更新 */
    fun rebindAll() {
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onItemClick(position: Int): Boolean {
        listener.onVolumeItemClick(volumes[position], position)
        return if (allowSelection) {
            super.onItemClick(position)
        } else {
            false
        }
    }

    override fun onItemLongClick(position: Int): Boolean {
        listener.onVolumeItemLongClick()
        return if (allowSelection)
            super.onItemLongClick(position)
        else
            false
    }

    fun onVolumeDataChanged(position: Int) {
        reloadVolumes()
        notifyItemChanged(position)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun refresh() {
        reloadVolumes()
        unSelectAll(false)
        notifyDataSetChanged()
    }

    inner class VolumeViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        fun bind(position: Int) {
            val volume = volumes[position]
            itemView.findViewById<TextView>(R.id.text_volume_name).text = volume.shortName
            itemView.findViewById<TextView>(R.id.text_path).text = if (volume.isHidden)
                context.getString(R.string.hidden_volume)
            else
                volume.name
            itemView.findViewById<ImageView>(R.id.icon_unlocked).isVisible = volumeManager.isOpen(volume)
            itemView.findViewById<ImageView>(R.id.icon_fingerprint).isVisible = volume.encryptedHash != null
            itemView.findViewById<TextView>(R.id.text_info).text = context.getString(
                if (volume.canWrite(context.filesDir.path)) {
                    R.string.volume_type
                } else if (volume.canRead(context.filesDir.path)) {
                    R.string.volume_type_read_only
                } else {
                    R.string.volume_type_inaccessible
                },
                context.getString(if (volume.type == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) {
                    R.string.gocryptfs
                } else {
                    R.string.cryfs
                })
            )
            setSelectable(itemView, layoutPosition)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view: View = inflater.inflate(R.layout.adapter_volume, parent, false)
        return VolumeViewHolder(view)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (holder as VolumeViewHolder).bind(position)
    }
}