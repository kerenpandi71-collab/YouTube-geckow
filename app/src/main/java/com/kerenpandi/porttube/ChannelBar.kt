package com.kerenpandi.porttube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

data class SubscribedChannel(val name: String, val avatarUrl: String, val url: String)

class ChannelBarAdapter(private val onClick: (SubscribedChannel) -> Unit) :
    RecyclerView.Adapter<ChannelBarAdapter.VH>() {

    private val items = ArrayList<SubscribedChannel>()

    fun setItems(list: List<SubscribedChannel>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val avatar: ImageView = v.findViewById(R.id.bar_avatar)
        val name: TextView = v.findViewById(R.id.bar_name)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel_bar, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        holder.name.text = entry.name
        Glide.with(holder.avatar)
            .load(entry.avatarUrl)
            .circleCrop()
            .placeholder(R.color.thumb_bg)
            .into(holder.avatar)
        holder.itemView.setOnClickListener { onClick(entry) }
    }
}
