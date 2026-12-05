package com.kerenpandi.porttube

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class FavoritesActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var favoriteAdapter: FavoriteAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_favorites)

        list = findViewById(R.id.fav_list)
        empty = findViewById(R.id.fav_empty)
        favoriteAdapter = FavoriteAdapter(
            emptyList(),
            onClick = { entry ->
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, entry.url)
                    putExtra(PlayerActivity.EXTRA_TITLE, entry.title)
                })
            },
            onDelete = { entry ->
                FavoriteStore.remove(this, entry.videoId)
                refreshFavorites()
                Toast.makeText(this, "Dihapus dari Favorit", Toast.LENGTH_SHORT).show()
            }
        )
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = favoriteAdapter

        findViewById<View>(R.id.fav_back).setOnClickListener { finish() }
        findViewById<View>(R.id.fav_clear).setOnClickListener {
            if (FavoriteStore.getAll(this).isEmpty()) return@setOnClickListener
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Hapus semua favorit?")
                .setMessage("Semua video yang disimpan di Favorit akan dihapus.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus") { _, _ ->
                    FavoriteStore.clear(this)
                    refreshFavorites()
                    Toast.makeText(this, "Favorit dihapus", Toast.LENGTH_SHORT).show()
                }.let { GlassBlur.show(it) }
        }
        refreshFavorites()
    }

    override fun onResume() {
        super.onResume()
        refreshFavorites()
    }

    private fun refreshFavorites() {
        val entries = FavoriteStore.getAll(this)
        favoriteAdapter.submitEntries(entries)
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }
}
