package com.kerenpandi.porttube

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.LinearLayout
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.ui.PlayerView
import androidx.media3.common.Player
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.kiosk.KioskExtractor
import org.schabi.newpipe.extractor.search.SearchInfo
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }


    private val LIVE_QUERIES = listOf("live gaming indonesia", "live game sekarang", "esports indonesia live", "mobile legends live")
    @Volatile private var liveMode = false
    @Volatile private var subscriptionsMode = false
    @Volatile private var liveFeedGeneration = 0
    private val liveNextPages = LinkedHashMap<String, Page>()

    private lateinit var adapter: VideoAdapter
    private lateinit var rv: RecyclerView
    private lateinit var progress: View
    private lateinit var errorView: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private val suggestionExecutor = Executors.newSingleThreadExecutor()
    private val suggestionHandler = Handler(Looper.getMainLooper())
    @Volatile private var suggestionRequestId = 0
    private lateinit var searchInput: EditText
    private lateinit var suggestionsContainer: LinearLayout
    private lateinit var channelBar: RecyclerView
    private val channelBarAdapter = ChannelBarAdapter { entry ->
        startActivity(
            Intent(this, ChannelActivity::class.java)
                .putExtra(ChannelActivity.EXTRA_URL, entry.url)
        )
    }
    // state feed aktif (kiosk atau pencarian)
    private var kioskExtractor: KioskExtractor<InfoItem>? = null
    private var searchQuery: String? = null
    private var nextPage: Page? = null
    @Volatile private var loadingMore = false
    private var refreshRecommendationsOnResume = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main_mobile)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4104)
        }

        rv = findViewById(R.id.rv)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.tv_error)

        adapter = VideoAdapter(desktopMode = true) { item ->
            if (item is PlaylistInfoItem) {
                // playlist belum didukung, abaikan
            } else if (item is ChannelInfoItem) {
                val intent = Intent(this, ChannelActivity::class.java)
                intent.putExtra(ChannelActivity.EXTRA_URL, item.url)
                startActivity(intent)
            } else if (item is StreamInfoItem) {
                refreshRecommendationsOnResume = true
                val intent = Intent(this, PlayerActivity::class.java)
                intent.putExtra(PlayerActivity.EXTRA_URL, item.url)
                intent.putExtra(PlayerActivity.EXTRA_TITLE, item.name)
                startActivity(intent)
            }
        }
        val narrowScreen = resources.displayMetrics.widthPixels / resources.displayMetrics.density < 600
        rv.post {
            val contentWidthDp = (rv.width / resources.displayMetrics.density).toInt()
            val minColumnWidth = if (narrowScreen) 200 else 260
            val columns = (contentWidthDp / minColumnWidth).coerceIn(1, 5)
            val gridManager = GridLayoutManager(this, columns)
            gridManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isChannelHeader(position)) columns else 1
            }
            rv.layoutManager = gridManager
        }
        rv.adapter = adapter
        rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(recyclerView: RecyclerView, e: android.view.MotionEvent): Boolean {
                hideSuggestions()
                return false
            }
        })

        // infinite scroll: muat halaman berikutnya saat mendekati bawah daftar
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val last = lm.findLastVisibleItemPosition()
                if (last >= adapter.itemCount - 6) loadMore()
            }
        })

        val btnHistory = findViewById<TextView>(R.id.btn_history)
        val btnFavorites = findViewById<TextView>(R.id.btn_favorites)
        btnHistory.setOnClickListener { showWatchHistory() }
        btnFavorites.setOnClickListener { showFavorites() }
        findViewById<TextView>(R.id.btn_ui_scale).setOnClickListener { showScaleDialog() }
        findViewById<TextView>(R.id.btn_settings).setOnClickListener { showSettings() }

        channelBar = findViewById(R.id.channel_bar)
        channelBar.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        channelBar.adapter = channelBarAdapter

        searchInput = findViewById(R.id.search_input)
        suggestionsContainer = findViewById(R.id.search_suggestions)
        suggestionsContainer.post {
            suggestionsContainer.translationX = searchInput.left.toFloat()
            val lp = suggestionsContainer.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.width = searchInput.width
            lp.topMargin = searchInput.bottom + dp(4)
            suggestionsContainer.layoutParams = lp
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                scheduleSuggestions(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        findViewById<TextView>(R.id.btn_search).setOnClickListener { checkNotificationsNow() }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideSuggestions()
                doSearch(searchInput.text.toString().trim())
                true
            } else {
                false
            }
        }

        val tabRecommended = findViewById<TextView>(R.id.tab_recommended)
        val tabMusic = findViewById<TextView>(R.id.tab_music)
        val tabSubs = findViewById<TextView>(R.id.tab_subs)
        val tabGaming = findViewById<TextView>(R.id.tab_gaming)
        val tabLive = findViewById<TextView>(R.id.tab_live)
        val chips = listOf(tabMusic, tabGaming)
        val bottomItems = listOf(tabRecommended, tabLive, tabSubs, btnHistory, btnFavorites)
        tabRecommended.setOnClickListener { markBottom(bottomItems, tabRecommended); loadRecommendedFeed() }
        tabLive.setOnClickListener { markBottom(bottomItems, tabLive); loadLiveFeed() }
        tabSubs.setOnClickListener { markBottom(bottomItems, tabSubs); loadSubscriptions() }
        tabMusic.setOnClickListener { markActive(chips, tabMusic); setFeed("trending_music", "musik terbaru") }
        tabGaming.setOnClickListener { markActive(chips, tabGaming); setFeed("trending_gaming", "gaming terbaru") }

        markActive(chips, null)
        markBottom(bottomItems, tabRecommended)
        loadRecommendedFeed()
    }


    override fun onResume() {
        super.onResume()
        if (refreshRecommendationsOnResume) {
            refreshRecommendationsOnResume = false
            loadRecommendedFeed()
        }
        val prefs = getSharedPreferences("porttube_player", MODE_PRIVATE)
        val container = findViewById<View>(R.id.mini_player_container)
        val miniView = findViewById<PlayerView>(R.id.mini_player_view)
        val visible = prefs.getBoolean("mini_player_visible", false)
        val activePlayer = PlayerHolder.current()
        if (visible && activePlayer != null &&
            activePlayer.playbackState != Player.STATE_IDLE &&
            activePlayer.playbackState != Player.STATE_ENDED
        ) {
            container.visibility = View.VISIBLE
            miniView.player = activePlayer
            findViewById<TextView>(R.id.mini_player_title).text =
                prefs.getString("video_title", "Sedang diputar")
            findViewById<TextView>(R.id.mini_player_expand).setOnClickListener {
                val url = prefs.getString("video_url", null) ?: return@setOnClickListener
                val title = prefs.getString("video_title", "")
                prefs.edit().putBoolean("mini_player_visible", false).apply()
                miniView.player = null
                container.visibility = View.GONE
                updateContentPaddings()
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                })
            }
            findViewById<TextView>(R.id.mini_player_close).setOnClickListener {
                prefs.edit().putBoolean("mini_player_visible", false).apply()
                miniView.player = null
                activePlayer.stop()
                PlaybackService.stop(this)
                container.visibility = View.GONE
                updateContentPaddings()
            }
        } else {
            container.visibility = View.GONE
            miniView.player = null
            if (visible) prefs.edit().putBoolean("mini_player_visible", false).apply()
        }
        updateContentPaddings()
    }



    private fun showWatchHistory() {
        refreshRecommendationsOnResume = true
        startActivity(Intent(this, HistoryActivity::class.java))
    }

    private fun showFavorites() {
        startActivity(Intent(this, FavoritesActivity::class.java))
    }

    private fun showSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun checkNotificationsNow() {
        val prefs = getSharedPreferences("porttube_subscription_notifications", MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", true) && !prefs.getBoolean("trending_enabled", true)) {
            android.widget.Toast.makeText(this, "Semua notifikasi mati. Aktifkan di Pengaturan.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val wm = androidx.work.WorkManager.getInstance(this)
        val constraints = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
            .build()
        wm.enqueueUniqueWork(
            "porttube_check_now",
            androidx.work.ExistingWorkPolicy.REPLACE,
            androidx.work.OneTimeWorkRequestBuilder<SubscriptionNotificationWorker>()
                .setConstraints(constraints)
                .build()
        )
        if (prefs.getBoolean("trending_enabled", true)) {
            wm.enqueueUniqueWork(
                "porttube_check_trending_now",
                androidx.work.ExistingWorkPolicy.REPLACE,
                androidx.work.OneTimeWorkRequestBuilder<SubscriptionNotificationWorker>()
                    .setConstraints(constraints)
                    .setInputData(
                        androidx.work.Data.Builder()
                            .putString(SubscriptionNotificationWorker.MODE, SubscriptionNotificationWorker.MODE_TRENDING)
                            .build()
                    )
                    .build()
            )
        }
        android.widget.Toast.makeText(this, "Memeriksa video baru dari langganan & trending…", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun hideChannelBar() {
        if (::channelBar.isInitialized) channelBar.visibility = View.GONE
        updateContentPaddings()
    }

    private fun updateContentPaddings() {
        if (!::rv.isInitialized) return
        val miniVisible = findViewById<View>(R.id.mini_player_container).visibility == View.VISIBLE
        val top = resources.getDimensionPixelSize(R.dimen.content_top_padding) +
            if (::channelBar.isInitialized && channelBar.visibility == View.VISIBLE)
                resources.getDimensionPixelSize(R.dimen.channel_bar_height) else 0
        val bottom = resources.getDimensionPixelSize(R.dimen.content_bottom_padding) +
            if (miniVisible) resources.getDimensionPixelSize(R.dimen.mini_player_height) else 0
        rv.setPadding(rv.paddingLeft, top, rv.paddingRight, bottom)
    }

    private fun showChannelBar(entries: List<SubscribedChannel>) {
        if (!::channelBar.isInitialized) return
        if (entries.isEmpty()) {
            channelBar.visibility = View.GONE
        } else {
            channelBarAdapter.setItems(entries)
            channelBar.visibility = View.VISIBLE
        }
        updateContentPaddings()
    }

    private fun loadRecommendedFeed() {
        setLoading(true)
        liveMode = false
        subscriptionsMode = false
        hideChannelBar()
        executor.execute {
            val merged = LinkedHashMap<String, InfoItem>()
            val recommendationScores = HashMap<String, Double>()
            val watchedUrls = HashSet<String>()
            var trendExtractor: KioskExtractor<InfoItem>? = null
            var trendNextPage: Page? = null
            var error: String? = null

            // Build a broader local recommendation mix from several recent
            // watches instead of relying on only the newest video's related list.
            val recentHistory = try { WatchHistory.get(this).take(4) } catch (_: Exception) { emptyList() }
            recentHistory.forEach { watchedUrls.add(it.url) }
            for (entry in recentHistory) {
                try {
                    val info = org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(
                        ServiceList.YouTube, entry.url
                    )
                    val historyWeight = 6.0 - (recentHistory.indexOf(entry) * 0.8)
                    info.relatedItems
                        .filter { it is StreamInfoItem && !watchedUrls.contains(it.url) }
                        .forEach { item ->
                            merged.putIfAbsent(item.url, item)
                            recommendationScores[item.url] = (recommendationScores[item.url] ?: 0.0) + historyWeight
                        }
                } catch (e: Exception) {
                    AppErrorLog.record(this@MainActivity, "Rekomendasi", e.message ?: e.toString(), e)
                    error = e.message ?: error
                }
            }

            // Do not depend on YouTube's unstable Trending kiosk parser.
            // Recommendations remain based on related videos from watch history;
            // the regular search fallback below fills an empty result set.

            // Rekomendasi personal dibatasi jumlahnya supaya tidak jadi gema
            // (kalau nonton musik, beranda jadi musik semua; sering musik luar).
            val music = Regex("musik|lagu|song|music|lyrics|lirik|karaoke|official mv|\\bmv\\b|vevo|remix", RegexOption.IGNORE_CASE)
            val personal = merged.values
                .sortedByDescending { recommendationScores[it.url] ?: 0.0 }
                .filter { !music.containsMatchIn(it.name) }
                .take(12)

            // Konten Indonesia untuk keberagaman beranda: trending lokal + live gaming lokal.
            val localTrending = LinkedHashMap<String, InfoItem>()
            try {
                val qh = ServiceList.YouTube.searchQHFactory.fromQuery("trending indonesia hari ini")
                SearchInfo.getInfo(ServiceList.YouTube, qh).relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .filter { !watchedUrls.contains(it.url) && !music.containsMatchIn(it.name) }
                    .forEach { localTrending.putIfAbsent(it.url, it) }
            } catch (e: Exception) {
                AppErrorLog.record(this@MainActivity, "Trending lokal", e.message ?: e.toString(), e)
            }
            try {
                val qh = ServiceList.YouTube.searchQHFactory.fromQuery("live gaming indonesia")
                SearchInfo.getInfo(ServiceList.YouTube, qh).relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .filter { it.streamType == StreamType.LIVE_STREAM && !watchedUrls.contains(it.url) }
                    .take(4)
                    .forEach { localTrending.putIfAbsent(it.url, it) }
            } catch (e: Exception) {
                AppErrorLog.record(this@MainActivity, "Live gaming lokal", e.message ?: e.toString(), e)
            }

            // Selang-seling personal vs lokal, maksimal 3 video per channel
            // agar satu channel musik tidak membanjiri beranda.
            fun uploaderOf(item: InfoItem) = (item as? StreamInfoItem)?.uploaderName ?: item.name
            val perUploader = HashMap<String, Int>()
            val mixed = ArrayList<InfoItem>()
            val personalQueue = ArrayDeque(personal)
            val localQueue = ArrayDeque(localTrending.values)
            while (personalQueue.isNotEmpty() || localQueue.isNotEmpty()) {
                for (queue in listOf(personalQueue, localQueue)) {
                    while (queue.isNotEmpty()) {
                        val candidate = queue.removeFirst()
                        val count = perUploader[uploaderOf(candidate)] ?: 0
                        if (count >= 3) continue
                        perUploader[uploaderOf(candidate)] = count + 1
                        mixed.add(candidate)
                        break
                    }
                }
            }

            val rankedItems = mixed
            kioskExtractor = trendExtractor
            searchQuery = null
            nextPage = trendNextPage

            // Show candidates immediately. Do not leave the home screen spinning
            // while dozens of videos are checked one-by-one in the background.
            if (rankedItems.isNotEmpty()) {
                runOnUiThread { showItems(rankedItems) }
            }

            var items = PlayableVideoFilter.filter(
                this@MainActivity, rankedItems, "Filter rekomendasi"
            )

            // Trending can break when YouTube changes its kiosk tabs. If there is
            // no history-based result either, use ordinary search as a safe feed.
            if (items.isEmpty()) {
                try {
                    val qh = ServiceList.YouTube.searchQHFactory.fromQuery("trending indonesia hari ini")
                    val searchInfo = SearchInfo.getInfo(ServiceList.YouTube, qh)
                    searchQuery = "trending indonesia hari ini"
                    kioskExtractor = null
                    nextPage = searchInfo.nextPage
                    val fallbackItems = searchInfo.relatedItems
                    runOnUiThread { showItems(fallbackItems) }
                    items = PlayableVideoFilter.filter(
                        this@MainActivity, fallbackItems, "Filter fallback rekomendasi"
                    )
                } catch (e: Exception) {
                    error = e.message ?: error
                }
            }

            if (items.isNotEmpty()) {
                runOnUiThread { showItems(items) }
            } else if (rankedItems.isEmpty()) {
                runOnUiThread {
                    showError("Belum ada video rekomendasi. Coba cari video atau periksa koneksi. " + (error ?: ""))
                }
            }
        }
    }
    private fun showScaleDialog() {
        val labels = UiScale.OPTIONS.map { "$it%" }.toTypedArray()
        val current = getSharedPreferences("porttube_ui", MODE_PRIVATE).getInt("ui_scale", 100)
        val checked = UiScale.OPTIONS.indexOf(current).coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Skala tampilan (DPI UI)")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                getSharedPreferences("porttube_ui", MODE_PRIVATE).edit()
                    .putInt("ui_scale", UiScale.OPTIONS[which]).apply()
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton("Tutup", null)
            .let { GlassBlur.show(it) }
    }

    private fun liveItems(items: List<InfoItem>): List<StreamInfoItem> =
        items.filterIsInstance<StreamInfoItem>()
            .filter { it.streamType == StreamType.LIVE_STREAM }

    private fun loadLiveFeed() {
        setLoading(true)
        liveMode = true
        subscriptionsMode = false
        hideChannelBar()
        liveFeedGeneration++
        val generation = liveFeedGeneration
        liveNextPages.clear()
        executor.execute {
            val merged = LinkedHashMap<String, InfoItem>()
            var error: String? = null
            for (query in LIVE_QUERIES) {
                try {
                    val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                    val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
                    info.nextPage?.let {
                        if (generation == liveFeedGeneration) liveNextPages[query] = it
                    }
                    liveItems(info.relatedItems).forEach { item ->
                        merged.putIfAbsent(item.url, item)
                    }
                    if (merged.isNotEmpty()) {
                        val gaming = Regex("gaming|game|esports|mobile legends|pubg|free fire|valorant|dota|genshin|minecraft|roblox|ff ", RegexOption.IGNORE_CASE)
                        val snapshot = merged.values.partition {
                            gaming.containsMatchIn(it.name)
                        }.let { (g, rest) ->
                            g.sortedByDescending { (it as? StreamInfoItem)?.viewCount ?: -1L } +
                                rest.sortedByDescending { (it as? StreamInfoItem)?.viewCount ?: -1L }
                        }
                        runOnUiThread { showItems(snapshot) }
                    }
                } catch (e: Exception) {
                    AppErrorLog.record(this@MainActivity, "Feed live", e.message ?: e.toString(), e)
                    error = e.message ?: error
                }
            }
            kioskExtractor = null
            searchQuery = null
            nextPage = null
            if (merged.isEmpty()) {
                runOnUiThread {
                    showError("Tidak ada live stream yang sedang tayang. ${error ?: ""}")
                }
            }
        }
    }

    private fun loadMoreLive() {
        if (liveNextPages.isEmpty()) return
        loadingMore = true
        val generation = liveFeedGeneration
        executor.execute {
            val pages = LinkedHashMap(liveNextPages)
            val freshPages = LinkedHashMap<String, Page>()
            val newItems = LinkedHashMap<String, InfoItem>()
            for ((query, page) in pages) {
                try {
                    val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                    val result = SearchInfo.getMoreItems(ServiceList.YouTube, qh, page)
                    liveItems(result.items).forEach { item -> newItems.putIfAbsent(item.url, item) }
                    if (result.hasNextPage() && result.nextPage != null) {
                        freshPages[query] = result.nextPage!!
                    }
                } catch (e: Exception) {
                    AppErrorLog.record(this@MainActivity, "Muat live berikutnya", e.message ?: e.toString(), e)
                }
            }
            runOnUiThread {
                loadingMore = false
                if (generation == liveFeedGeneration) {
                    liveNextPages.clear()
                    liveNextPages.putAll(freshPages)
                }
                if (newItems.isNotEmpty()) {
                    adapter.addItems(newItems.values.sortedByDescending {
                        (it as? StreamInfoItem)?.viewCount ?: -1L
                    })
                }
            }
        }
    }

    private fun startRecommendationSearchFallback() {
        loadingMore = true
        executor.execute {
            try {
                val qh = ServiceList.YouTube.searchQHFactory.fromQuery("video populer terbaru")
                val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
                liveMode = false
                subscriptionsMode = false
                kioskExtractor = null
                searchQuery = "video populer terbaru"
                nextPage = info.nextPage
                val items = info.relatedItems
                runOnUiThread { adapter.addItems(items) }
            } catch (e: Exception) {
                AppErrorLog.record(this@MainActivity, "Muat video berikutnya", e.message ?: e.toString(), e)
            }
            runOnUiThread { loadingMore = false }
        }
    }

    private fun markActive(tabs: List<TextView>, active: TextView?) {
        for (t in tabs) {
            if (t == active) {
                t.setBackgroundResource(R.drawable.bg_chip_active)
                t.setTextColor(getColor(R.color.bg))
            } else {
                t.setBackgroundResource(R.drawable.bg_chip)
                t.setTextColor(getColor(R.color.text_primary))
            }
        }
    }

    private fun markBottom(items: List<TextView>, active: TextView) {
        for (t in items) {
            t.setTextColor(getColor(if (t == active) R.color.text_primary else R.color.text_secondary))
        }
    }


    private fun scheduleSuggestions(rawQuery: String) {
        suggestionHandler.removeCallbacksAndMessages(null)
        val requestId = ++suggestionRequestId
        val query = rawQuery.trim()
        if (query.length < 2) {
            suggestionsContainer.visibility = View.GONE
            suggestionsContainer.removeAllViews()
            return
        }

        suggestionHandler.postDelayed({
            suggestionExecutor.execute {
                try {
                    val suggestions = ServiceList.YouTube.getSuggestionExtractor()
                        .suggestionList(query)
                        .asSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(query, ignoreCase = true) }
                        .distinct()
                        .take(6)
                        .toList()

                    runOnUiThread {
                        if (requestId != suggestionRequestId ||
                            searchInput.text.toString().trim() != query
                        ) return@runOnUiThread
                        showSuggestions(suggestions)
                    }
                } catch (e: Exception) {
                    AppErrorLog.record(this@MainActivity, "Saran pencarian", e.message ?: e.toString(), e)
                    runOnUiThread {
                        if (requestId == suggestionRequestId) {
                            suggestionsContainer.visibility = View.GONE
                            suggestionsContainer.removeAllViews()
                        }
                    }
                }
            }
        }, 350L)
    }

    private fun showSuggestions(suggestions: List<String>) {
        suggestionsContainer.removeAllViews()
        if (suggestions.isEmpty()) {
            suggestionsContainer.visibility = View.GONE
            return
        }

        suggestions.forEachIndexed { index, suggestion ->
            val row = TextView(this).apply {
                text = "⌕   $suggestion"
                textSize = 14f
                setTextColor(getColor(R.color.text_primary))
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(14), 0)
                minHeight = dp(44)
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                val selectableBackground = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)
                background = androidx.core.content.ContextCompat.getDrawable(
                    this@MainActivity, selectableBackground.resourceId
                )
                setOnClickListener {
                    searchInput.setText(suggestion)
                    hideSuggestions()
                    searchInput.setSelection(searchInput.text.length)
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
                    doSearch(suggestion)
                }
            }
            suggestionsContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
            ))
            if (index < suggestions.lastIndex) {
                val divider = View(this).apply {
                    setBackgroundColor(0xFF333333.toInt())
                }
                suggestionsContainer.addView(divider, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                ))
            }
        }
        suggestionsContainer.visibility = View.VISIBLE
        suggestionsContainer.bringToFront()
        GlassBlur.blurView(rv, 20f)
    }

    private fun hideSuggestions() {
        suggestionRequestId++
        suggestionHandler.removeCallbacksAndMessages(null)
        if (::suggestionsContainer.isInitialized) {
            suggestionsContainer.visibility = View.GONE
            suggestionsContainer.removeAllViews()
        }
        GlassBlur.clearView(rv)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        suggestionHandler.removeCallbacksAndMessages(null)
        suggestionExecutor.shutdownNow()
        executor.shutdown()
        super.onDestroy()
    }

    private fun doSearch(query: String) {
        if (query.isEmpty()) return
        setLoading(true)
        liveMode = false
        subscriptionsMode = false
        hideChannelBar()
        executor.execute {
            var error: String? = null
            try {
                val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
                kioskExtractor = null
                searchQuery = query
                nextPage = info.nextPage
                // Surface channel matches first so channel searches are immediately discoverable.
                // Pertahankan urutan relevansi YouTube apa adanya
                val playableItems = PlayableVideoFilter.filter(this@MainActivity, info.relatedItems, "Filter pencarian")
                runOnUiThread { showItems(playableItems) }
            } catch (e: Exception) {
                AppErrorLog.record(this@MainActivity, "Pencarian", e.message ?: e.toString(), e)
                error = e.message ?: e.toString()
            }
            error?.let { runOnUiThread { showError("Gagal mencari: $it") } }
        }
    }

    private fun setFeed(kioskId: String, fallbackQuery: String) {
        setLoading(true)
        liveMode = false
        subscriptionsMode = false
        hideChannelBar()
        executor.execute {
            var items: List<InfoItem>? = null
            var error: String? = null

            // 1. Use kiosk only for categories whose parser is still available.
            // YouTube removed/changed the Trending "Now"/"Videos" tab expected by
            // NewPipe Extractor, so Trending goes straight to normal search.
            if (kioskId != "Trending") {
                try {
                    val ext = fetchKioskExtractor(kioskId)
                    ext.fetchPage()
                    val page = ext.initialPage
                    if (page.items.isNotEmpty()) {
                        kioskExtractor = ext
                        searchQuery = null
                        nextPage = page.nextPage
                        items = page.items
                    }
                } catch (e: Exception) {
                    AppErrorLog.record(this@MainActivity, "Feed", e.message ?: e.toString(), e)
                    error = e.message
                }
            }

            // 2. fallback ke pencarian kalau kiosk gagal/kosong
            if (items.isNullOrEmpty()) {
                kioskExtractor = null
                try {
                    val qh = ServiceList.YouTube.searchQHFactory.fromQuery(fallbackQuery)
                    val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
                    searchQuery = fallbackQuery
                    nextPage = info.nextPage
                    items = info.relatedItems
                    error = null
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                }
            }

            var playableItems = items?.let {
                PlayableVideoFilter.filter(this@MainActivity, it, "Filter feed")
            }.orEmpty()

            // If the kiosk supplied only unavailable videos, try a normal YouTube search.
            if (playableItems.isEmpty() && kioskExtractor != null) {
                kioskExtractor = null
                try {
                    val qh = ServiceList.YouTube.searchQHFactory.fromQuery(fallbackQuery)
                    val searchInfo = SearchInfo.getInfo(ServiceList.YouTube, qh)
                    searchQuery = fallbackQuery
                    nextPage = searchInfo.nextPage
                    playableItems = PlayableVideoFilter.filter(
                        this@MainActivity, searchInfo.relatedItems, "Filter fallback feed"
                    )
                } catch (e: Exception) {
                    error = e.message ?: error
                }
            }

            if (playableItems.isNotEmpty()) {
                runOnUiThread { showItems(playableItems) }
            } else {
                runOnUiThread { showError("Tidak ada video yang lolos pemeriksaan pemutaran. ${error ?: ""}") }
            }
        }
    }

    private fun loadSubscriptions() {
        setLoading(true)
        liveMode = false
        subscriptionsMode = true
        val channels = SubscriptionStore.getAll(this)
        executor.execute {
            val barEntries = ArrayList<SubscribedChannel>()
            val mergedVideos = LinkedHashMap<String, StreamInfoItem>()
            var error: String? = null
            if (channels.isEmpty()) {
                error = "Belum ada channel yang disubscribe.\nBuka video → tap nama channel → SUBSCRIBE"
            } else {
                for (url in channels) {
                    try {
                        var name = "Channel"
                        var avatar = ""
                        // Logo channel asli dari ChannelInfo
                        try {
                            val info = ChannelInfo.getInfo(ServiceList.YouTube, url)
                            name = info.name
                            avatar = info.avatars.maxByOrNull { it.height }?.url ?: ""
                        } catch (_: Exception) {
                            // fallback ke nama dari feed di bawah
                        }
                        var channelVideos: List<StreamInfoItem> = emptyList()
                        val feed = ServiceList.YouTube.getFeedExtractor(url)
                        if (feed != null) {
                            feed.fetchPage()
                            channelVideos = feed.initialPage.items
                                .filterIsInstance<StreamInfoItem>()
                            channelVideos.forEach { item -> mergedVideos.putIfAbsent(item.url, item) }
                        }
                        if (avatar.isEmpty()) {
                            avatar = channelVideos.firstOrNull()?.uploaderAvatars
                                ?.maxByOrNull { it.height }?.url ?: ""
                        }
                        if (name == "Channel") {
                            name = channelVideos.firstOrNull()?.uploaderName ?: name
                        }
                        barEntries.add(SubscribedChannel(name, avatar, url))
                    } catch (_: Exception) {
                        // satu channel gagal, lanjut yang lain
                    }
                }
                if (mergedVideos.isEmpty() && barEntries.isEmpty()) {
                    error = "Gagal memuat video dari channel langganan"
                }
            }
            kioskExtractor = null
            searchQuery = null
            nextPage = null
            if (mergedVideos.isNotEmpty() || barEntries.isNotEmpty()) {
                // Terbaru dulu seperti halaman langganan YouTube
                val sorted = mergedVideos.values.sortedByDescending { item ->
                    try {
                        item.uploadDate?.offsetDateTime()?.toEpochSecond() ?: Long.MIN_VALUE
                    } catch (_: Exception) {
                        Long.MIN_VALUE
                    }
                }
                runOnUiThread {
                    showChannelBar(barEntries)
                    if (sorted.isNotEmpty()) showItems(sorted) else showError("Belum ada video dari channel langganan")
                }
            } else {
                runOnUiThread { showError(error ?: "Tidak ada video") }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun fetchKioskExtractor(kioskId: String): KioskExtractor<InfoItem> {
        val kioskList = ServiceList.YouTube.getKioskList()
        return kioskList.getExtractorById(kioskId, null) as KioskExtractor<InfoItem>
    }

    private fun loadMore() {
        if (loadingMore) return
        if (liveMode) {
            loadMoreLive()
            return
        }
        val page = nextPage ?: run {
            if (searchQuery == null && kioskExtractor == null && !subscriptionsMode) {
                startRecommendationSearchFallback()
            }
            return
        }
        loadingMore = true
        executor.execute {
            var result: ListExtractor.InfoItemsPage<InfoItem>? = null
            try {
                val ext = kioskExtractor
                if (ext != null) {
                    result = ext.getPage(page)
                } else {
                    val query = searchQuery
                    if (query != null) {
                        val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query)
                        result = SearchInfo.getMoreItems(ServiceList.YouTube, qh, page)
                    }
                }
            } catch (e: Exception) {
                AppErrorLog.record(this@MainActivity, "Muat halaman berikutnya", e.message ?: e.toString(), e)
            }
            val playableItems = result?.let {
                PlayableVideoFilter.filter(this@MainActivity, it.items, "Filter halaman berikutnya")
            }.orEmpty()
            runOnUiThread {
                loadingMore = false
                result?.let { nextPage = if (it.hasNextPage()) it.nextPage else null }
                if (playableItems.isNotEmpty()) adapter.addItems(playableItems)
            }
        }
    }

    private fun showItems(items: List<InfoItem>, groupedByChannel: Boolean = false) {
        if (items.isEmpty()) {
            showError("Tidak ada video yang ditemukan")
            return
        }
        errorView.visibility = View.GONE
        progress.visibility = View.GONE
        adapter.setItems(items, groupedByChannel)
    }

    private fun setLoading(loading: Boolean) {
        errorView.visibility = View.GONE
        progress.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun showError(message: String) {
        progress.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        errorView.text = message
    }
}
