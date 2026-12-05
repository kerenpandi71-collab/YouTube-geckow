package com.kerenpandi.porttube

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class HistoryActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var historyAdapter: WatchHistoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_watch_history)

        list = findViewById(R.id.history_list)
        empty = findViewById(R.id.history_empty)
        historyAdapter = WatchHistoryAdapter(emptyList()) { entry ->
            val resume = if (entry.durationMs > 0L &&
                entry.positionMs >= entry.durationMs * 95L / 100L
            ) 0L else entry.positionMs
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_URL, entry.url)
                putExtra(PlayerActivity.EXTRA_TITLE, entry.title)
                putExtra(PlayerActivity.EXTRA_RESUME_POSITION, resume)
            })
        }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = historyAdapter

        findViewById<View>(R.id.history_back).setOnClickListener { finish() }
        findViewById<View>(R.id.history_clear).setOnClickListener {
            if (WatchHistory.get(this).isEmpty()) return@setOnClickListener
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Hapus riwayat tontonan?")
                .setMessage("Semua riwayat dan posisi terakhir video akan dihapus.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus") { _, _ ->
                    WatchHistory.clear(this)
                    refreshHistory()
                    Toast.makeText(this, "Riwayat dihapus", Toast.LENGTH_SHORT).show()
                }.let { GlassBlur.show(it) }
        }
        refreshHistory()
    }

    override fun onResume() {
        super.onResume()
        refreshHistory()
    }

    private fun refreshHistory() {
        val entries = WatchHistory.get(this)
        historyAdapter.submitEntries(entries)
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }
}
