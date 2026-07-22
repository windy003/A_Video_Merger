package com.example.videomerger

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.decode.VideoFrameDecoder
import coil.load
import coil.request.videoFrameMillis
import com.example.videomerger.databinding.ItemVideoBinding
import java.util.Locale

/**
 * 横向轨道的视频片段适配器。持有一份可变列表，便于拖拽时即时 [onItemMove]；
 * 外部数据变化通过 [submitList] 全量刷新。长按拖拽由 ItemTouchHelper 处理。
 */
class VideoAdapter(
    private val onClick: (position: Int, clip: VideoClip) -> Unit,
    private val onDelete: (VideoClip) -> Unit,
) : RecyclerView.Adapter<VideoAdapter.VH>() {

    private val items = mutableListOf<VideoClip>()

    fun currentItems(): List<VideoClip> = items.toList()

    @SuppressLint("NotifyDataSetChanged")
    fun submitList(newItems: List<VideoClip>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    /** 拖拽过程中把 from 位置的项移动到 to 位置。 */
    fun onItemMove(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices) return
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
        val lo = minOf(from, to)
        notifyItemRangeChanged(lo, maxOf(from, to) - lo + 1)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemVideoBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position)
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemVideoBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(clip: VideoClip, position: Int) {
            binding.duration.text = formatDuration(clip.durationMs)
            binding.orderBadge.text = (position + 1).toString()

            binding.thumbnail.load(clip.uri) {
                decoderFactory(VideoFrameDecoder.Factory())
                videoFrameMillis(1000)
                crossfade(true)
            }

            binding.root.setOnClickListener {
                onClick(bindingAdapterPosition, clip)
            }
            binding.deleteButton.setOnClickListener { onDelete(clip) }
        }
    }

    private fun formatDuration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val totalSec = ms / 1000
        return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
    }
}
