package com.kerenpandi.porttube

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor
import java.util.concurrent.Executors

class ChannelActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }


    private lateinit var adapter: VideoAdapter
    private lateinit var rv: RecyclerView
    private lateinit var progress: View
    private lateinit var errorView: TextView
    private lateinit var subscribeBtn: TextView

    private var channelUrl: String? = null
    private var channelId: String? = null
    private var channelName: String = ""
    private var isBusySubscribing = false
    private var tabExtractor: ChannelTabExtractor? = null
    private var nextPage: Page? = null
    @Volatile private var loadingMore = false
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_channel)

        rv = findViewById(R.id.rv_channel)
        progress = findViewById(R.id.progress_channel)
        errorView = findViewById(R.id.tv_error_channel)
        subscribeBtn = findViewById(R.id.btn_subscribe)

        adapter = VideoAdapter(desktopMode = false) { item ->
            val intent = Intent(this, PlayerActivity::class.java)
            intent.putExtra(PlayerActivity.EXTRA_URL, item.url)
            intent.putExtra(PlayerActivity.EXTRA_TITLE, item.name)
            startActivity(intent)
        }
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 6) loadMore()
            }
        })

        findViewById<TextView>(R.id.btn_back).setOnClickListener { finish() }
        subscribeBtn.setOnClickListener { toggleSubscribe() }

        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrEmpty()) {
            finish()
            return
        }
        channelUrl = url
        refreshSubscribeUi()
        load(url)
    }

    @Suppress("UNCHECKED_CAST")
    private fun load(url: String) {
        progress.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        executor.execute {
            var error: String? = null
            var items: List<InfoItem>? = null
            try {
                val info = ChannelInfo.getInfo(ServiceList.YouTube, url)
                runOnUiThread {
                    channelId = info.id
                    channelName = info.name
                    findViewById<TextView>(R.id.tv_channel_name).text = info.name
                    val avatarView = findViewById<ImageView>(R.id.channel_avatar)
                    Glide.with(avatarView)
                        .load(info.avatars.maxByOrNull { it.height }?.url ?: "")
                        .circleCrop()
                        .placeholder(R.color.thumb_bg)
                        .into(avatarView)
                    val subs = if (info.subscriberCount >= 0)
                        VideoAdapter.formatViews(info.subscriberCount) + " subscriber" else ""
                    findViewById<TextView>(R.id.tv_channel_subs).text = subs
                }

                // video dari tab "videos" channel
                val videosTab = info.tabs.firstOrNull { it.contentFilters.contains("videos") }
                if (videosTab != null) {
                    val ext = ServiceList.YouTube.getChannelTabExtractor(videosTab)
                        as ChannelTabExtractor
                    ext.fetchPage()
                    val page = ext.initialPage
                    if (page.items.isNotEmpty()) {
                        tabExtractor = ext
                        nextPage = page.nextPage
                        items = page.items
                    }
                }

                // fallback: feed RSS uploads (15 video terakhir)
                if (items == null) {
                    val feed = ServiceList.YouTube.getFeedExtractor(url)
                    if (feed != null) {
                        feed.fetchPage()
                        val feedItems = feed.initialPage.items
                        if (feedItems.isNotEmpty()) items = feedItems
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }

            if (items != null && items.isNotEmpty()) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    adapter.setItems(items)
                }
            } else {
                runOnUiThread { showError("Gagal memuat channel: ${error ?: "tidak ada video"}") }
            }
        }
    }

    private fun loadMore() {
        if (loadingMore) return
        val page = nextPage ?: return
        val ext = tabExtractor ?: return
        loadingMore = true
        executor.execute {
            var result: List<InfoItem>? = null
            try {
                val p = ext.getPage(page)
                nextPage = if (p.hasNextPage()) p.nextPage else null
                result = p.items
            } catch (_: Exception) {
            }
            runOnUiThread {
                loadingMore = false
                result?.let { if (it.isNotEmpty()) adapter.addItems(it) }
            }
        }
    }

    // ---- Local-only subscription ----

    private fun toggleSubscribe() {
        if (isBusySubscribing) return
        val url = channelUrl
        if (url.isNullOrBlank()) {
            android.widget.Toast.makeText(this, "Data channel belum siap", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        isBusySubscribing = true
        subscribeBtn.isEnabled = false
        val subscribed = SubscriptionStore.toggle(this, url)
        isBusySubscribing = false
        subscribeBtn.isEnabled = true
        refreshSubscribeUi()
        android.widget.Toast.makeText(
            this,
            if (subscribed) "Channel ditambahkan ke Langganan PortTube"
            else "Channel dihapus dari Langganan PortTube",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }

    private fun refreshSubscribeUi() {
        val url = channelUrl ?: return
        if (SubscriptionStore.contains(this, url)) {
            subscribeBtn.text = "✓ DISUBSCRIBE"
            subscribeBtn.setBackgroundResource(R.drawable.bg_btn_dark)
            subscribeBtn.setTextColor(getColor(R.color.text_primary))
        } else {
            subscribeBtn.text = "SUBSCRIBE"
            subscribeBtn.setBackgroundResource(R.drawable.bg_btn_red)
            subscribeBtn.setTextColor(getColor(android.R.color.white))
        }
    }

    private fun showError(message: String) {
        progress.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        errorView.text = message
    }

    companion object {
        const val EXTRA_URL = "extra_url"
    }
}
