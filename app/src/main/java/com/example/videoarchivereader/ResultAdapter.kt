package com.example.videoarchivereader

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.videoarchivereader.databinding.ItemArchiveResultBinding

class ResultAdapter(
    private val onCopyItem: (ArchiveResultItem) -> Unit,
    private val onRemoveItem: (ArchiveResultItem) -> Unit
) : RecyclerView.Adapter<ResultAdapter.ViewHolder>() {

    private var items: List<ArchiveResultItem> = emptyList()
    private var decimals: Int = 1

    fun submit(newItems: List<ArchiveResultItem>, newDecimals: Int) {
        items = newItems.toList()
        decimals = newDecimals
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemArchiveResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(
        private val binding: ItemArchiveResultBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ArchiveResultItem) {
            val ctx = binding.root.context
            binding.tvArchiveName.text = item.baseName
            binding.tvExtBadge.text = item.extBadge

            val isError = item.error != null
            binding.cardRoot.setBackgroundResource(
                if (isError) R.drawable.bg_item_card_error else R.drawable.bg_item_card
            )

            binding.btnCopyOne.visibility =
                if (!isError && item.videos.isNotEmpty()) View.VISIBLE else View.GONE
            binding.btnCopyOne.setOnClickListener { onCopyItem(item) }
            binding.btnRemoveOne.setOnClickListener { onRemoveItem(item) }

            when {
                isError -> {
                    binding.tvStatusBadge.text = item.error
                    binding.tvStatusBadge.setBackgroundResource(R.drawable.bg_pill_red)
                    binding.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.danger))
                }
                item.videos.isEmpty() -> {
                    binding.tvStatusBadge.text = "未找到视频文件"
                    binding.tvStatusBadge.setBackgroundResource(R.drawable.bg_pill_red)
                    binding.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.danger))
                }
                else -> {
                    val unique = item.videos
                        .map { ResultFormatter.formatSeconds(it.durationSeconds, decimals) }
                        .distinct()
                    if (item.videos.size == 1) {
                        binding.tvStatusBadge.text = "1 个视频"
                        binding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_green)
                        binding.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.success))
                    } else if (unique.size == 1) {
                        binding.tvStatusBadge.text = "${item.videos.size} 个视频 · 秒数一致（已合并）"
                        binding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_green)
                        binding.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.success))
                    } else {
                        binding.tvStatusBadge.text = "${item.videos.size} 个视频 · 秒数不同（已全部列出）"
                        binding.tvStatusBadge.setBackgroundResource(R.drawable.bg_pill_amber)
                        binding.tvStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.warning))
                    }
                }
            }

            binding.layoutVideos.removeAllViews()
            if (item.videos.isEmpty()) {
                binding.layoutVideos.visibility = View.GONE
            } else {
                binding.layoutVideos.visibility = View.VISIBLE
                for (video in item.videos) {
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 6, 0, 2)
                    }
                    val tvName = TextView(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        )
                        text = video.fileName
                        textSize = 13f
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                        maxLines = 1
                    }
                    val tvDur = TextView(ctx).apply {
                        text = ResultFormatter.formatSeconds(video.durationSeconds, decimals)
                        textSize = 13f
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }
                    row.addView(tvName)
                    row.addView(tvDur)
                    binding.layoutVideos.addView(row)
                }
            }
        }
    }
}
