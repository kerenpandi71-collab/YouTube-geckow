package com.kerenpandi.porttube

import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsExtractor
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import java.util.concurrent.Executors

/** Read-only public comments through NewPipe Extractor. Posting requires an account and is intentionally omitted. */
class CommentsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private lateinit var adapter: CommentAdapter
    private lateinit var rv: RecyclerView
    private lateinit var progress: View
    private lateinit var errorView: TextView
    private var commentsExtractor: CommentsExtractor? = null
    private var nextPage: Page? = null
    @Volatile private var loadingMore = false
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_comments)
        rv = findViewById(R.id.rv_comments)
        progress = findViewById(R.id.progress_comments)
        errorView = findViewById(R.id.tv_error_comments)
        adapter = CommentAdapter()
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 4) loadMore()
            }
        })
        findViewById<TextView>(R.id.btn_back).setOnClickListener { finish() }
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrEmpty()) { finish(); return }
        load(url)
    }

    @Suppress("UNCHECKED_CAST")
    private fun load(videoUrl: String) {
        progress.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        executor.execute {
            try {
                val linkHandler = ServiceList.YouTube.commentsLHFactory.fromUrl(videoUrl)
                val ext = ServiceList.YouTube.getCommentsExtractor(linkHandler) as CommentsExtractor
                ext.fetchPage()
                val page = ext.initialPage
                commentsExtractor = ext
                nextPage = page.nextPage
                runOnUiThread {
                    progress.visibility = View.GONE
                    if (page.items.isEmpty()) showError("Belum ada komentar")
                    else adapter.setItems(page.items)
                }
            } catch (e: Exception) {
                runOnUiThread { showError("Gagal memuat komentar: ${e.message ?: e}") }
            }
        }
    }

    private fun loadMore() {
        if (loadingMore) return
        val page = nextPage ?: return
        loadingMore = true
        executor.execute {
            var result: ListExtractor.InfoItemsPage<CommentsInfoItem>? = null
            try {
                result = commentsExtractor?.getPage(page)
            } catch (e: Exception) {
                AppErrorLog.record(this@CommentsActivity, "Muat komentar", e.message ?: e.toString(), e)
                nextPage = null
            }
            runOnUiThread {
                loadingMore = false
                result?.let {
                    nextPage = if (it.hasNextPage()) it.nextPage else null
                    adapter.addItems(it.items)
                }
            }
        }
    }

    private fun showError(message: String) {
        progress.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        errorView.text = message
    }

    companion object { const val EXTRA_URL = "extra_url" }
}
