package com.kerenpandi.porttube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.Locale

class VideoAdapter(private val desktopMode: Boolean, private val onClick: (InfoItem) -> Unit) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<InfoItem>()
    private var showChannelHeaders = false

    fun setItems(list: List<InfoItem>, channelHeaders: Boolean = false) {
        showChannelHeaders = channelHeaders
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun addItems(list: List<InfoItem>) {
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.item_thumb)
        val title: TextView = v.findViewById(R.id.item_title)
        val meta: TextView = v.findViewById(R.id.item_meta)
        val duration: TextView = v.findViewById(R.id.item_duration)
        val channelAvatar: ImageView? = v.findViewById(R.id.item_channel_avatar)
    }

    class ChannelVH(v: View) : RecyclerView.ViewHolder(v) {
        val avatar: ImageView = v.findViewById(R.id.header_avatar)
        val name: TextView = v.findViewById(R.id.header_name)
    }

    override fun getItemViewType(position: Int): Int =
        if (showChannelHeaders && items[position] is ChannelInfoItem) TYPE_CHANNEL_HEADER else TYPE_VIDEO

    fun isChannelHeader(position: Int): Boolean = getItemViewType(position) == TYPE_CHANNEL_HEADER

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_CHANNEL_HEADER) {
            ChannelVH(inflater.inflate(R.layout.item_channel_header, parent, false))
        } else {
            VH(inflater.inflate(if (desktopMode) R.layout.item_video_desktop else R.layout.item_video, parent, false))
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        if (holder is ChannelVH) {
            holder.name.text = item.name
            val avatarUrl = item.thumbnails.maxByOrNull { it.height }?.url ?: ""
            Glide.with(holder.avatar)
                .load(avatarUrl)
                .circleCrop()
                .placeholder(R.color.thumb_bg)
                .into(holder.avatar)
            holder.itemView.setOnClickListener { onClick(item) }
            return
        }
        holder as VH
        holder.title.text = item.name

        if (item is StreamInfoItem) {
            val views = if (item.viewCount >= 0) formatViews(item.viewCount) + " ditonton" else ""
            val date = item.textualUploadDate ?: ""
            holder.meta.text = listOfNotNull(
                item.uploaderName,
                views.ifEmpty { null },
                date.ifEmpty { null }
            ).joinToString(" · ")

            if (item.streamType == StreamType.LIVE_STREAM) {
                holder.duration.visibility = View.VISIBLE
                holder.duration.text = "🔴 LIVE"
                holder.duration.setTextColor(0xFFFF5252.toInt())
            } else if (item.duration > 0) {
                holder.duration.visibility = View.VISIBLE
                holder.duration.text = formatDuration(item.duration)
                holder.duration.setTextColor(holder.duration.resources.getColor(R.color.text_primary))
            } else {
                holder.duration.visibility = View.GONE
            }
        } else if (item is ChannelInfoItem) {
            val subs = if (item.subscriberCount >= 0)
                formatViews(item.subscriberCount) + " subscriber" else ""
            holder.meta.text = listOfNotNull(
                "Channel",
                subs.ifEmpty { null }
            ).joinToString(" · ")
            holder.duration.visibility = View.GONE
        } else {
            holder.meta.text = ""
            holder.duration.visibility = View.GONE
        }

        val thumbUrl = item.thumbnails.maxByOrNull { it.height }?.url ?: ""
        Glide.with(holder.thumb)
            .load(thumbUrl)
            .centerCrop()
            .placeholder(R.color.thumb_bg)
            .into(holder.thumb)

        holder.channelAvatar?.let { avatar ->
            val avatarUrl = (item as? StreamInfoItem)?.uploaderAvatars
                ?.maxByOrNull { it.height }?.url ?: ""
            if (avatarUrl.isEmpty()) {
                avatar.visibility = View.INVISIBLE
            } else {
                avatar.visibility = View.VISIBLE
                Glide.with(avatar)
                    .load(avatarUrl)
                    .circleCrop()
                    .placeholder(R.color.thumb_bg)
                    .into(avatar)
            }
        }

        holder.itemView.setOnClickListener { onClick(item) }
    }

    companion object {
        private const val TYPE_VIDEO = 0
        private const val TYPE_CHANNEL_HEADER = 1

        fun formatViews(v: Long): String = when {
            v >= 1_000_000_000L -> String.format(Locale.US, "%.1f M", v / 1e9)
            v >= 1_000_000L -> String.format(Locale.US, "%.1f jt", v / 1e6)
            v >= 1_000L -> String.format(Locale.US, "%.0f rb", v / 1e3)
            else -> v.toString()
        }

        fun formatDuration(sec: Long): String {
            val h = sec / 3600
            val m = (sec % 3600) / 60
            val s = sec % 60
            return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            else String.format(Locale.US, "%d:%02d", m, s)
        }
    }
}
