package com.kerenpandi.porttube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

class FavoriteAdapter(
    private var entries: List<FavoriteEntry>,
    private val onClick: (FavoriteEntry) -> Unit,
    private val onDelete: (FavoriteEntry) -> Unit
) : RecyclerView.Adapter<FavoriteAdapter.Holder>() {

    fun submitEntries(newEntries: List<FavoriteEntry>) {
        entries = newEntries
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.fav_thumb)
        val title: TextView = view.findViewById(R.id.fav_title)
        val channel: TextView = view.findViewById(R.id.fav_channel)
        val duration: TextView = view.findViewById(R.id.fav_duration)
        val delete: TextView = view.findViewById(R.id.fav_delete)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_favorite, parent, false))

    override fun getItemCount(): Int = entries.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = entries[position]
        holder.title.text = entry.title
        holder.channel.text = entry.uploaderName.ifBlank { "Video favorit" }
        if (entry.durationMs > 0L) {
            holder.duration.text = "Durasi " + formatDuration(entry.durationMs)
            holder.duration.visibility = View.VISIBLE
        } else {
            holder.duration.visibility = View.GONE
        }
        Glide.with(holder.thumbnail).load(entry.thumbnailUrl)
            .centerCrop().placeholder(R.color.thumb_bg).into(holder.thumbnail)
        holder.itemView.setOnClickListener { onClick(entry) }
        holder.delete.setOnClickListener { onDelete(entry) }
    }

    companion object {
        fun formatDuration(ms: Long): String {
            val seconds = (ms / 1000L).coerceAtLeast(0L)
            val hours = seconds / 3600L
            val minutes = (seconds % 3600L) / 60L
            val remainder = seconds % 60L
            return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, remainder)
            else "%d:%02d".format(minutes, remainder)
        }
    }
}
