package com.kerenpandi.porttube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class ErrorLogActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(UiScale.apply(newBase))
    }

    private lateinit var logView: TextView
    private lateinit var countView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(Color.rgb(18, 18, 18))
        }
        val title = TextView(this).apply {
            text = "Log Error PortTube"
            textSize = 21f
            setTextColor(Color.WHITE)
        }
        countView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, 6, 0, 12)
        }
        root.addView(title)
        root.addView(countView)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copyButton = Button(this).apply {
            text = "Salin"
            setOnClickListener { copyLogs() }
        }
        val clearButton = Button(this).apply {
            text = "Bersihkan"
            setOnClickListener { confirmClear() }
        }
        val refreshButton = Button(this).apply {
            text = "Muat ulang"
            setOnClickListener { refreshLogs() }
        }
        actions.addView(copyButton, LinearParams())
        actions.addView(clearButton, LinearParams())
        actions.addView(refreshButton, LinearParams())
        root.addView(actions)

        val scroll = ScrollView(this)
        logView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(220, 220, 220))
            setTextIsSelectable(true)
            setPadding(10, 12, 10, 12)
            text = "Belum ada error yang tercatat."
        }
        scroll.addView(logView, ViewGroup.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshLogs()
    }

    private fun LinearParams() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun refreshLogs() {
        val content = AppErrorLog.read(this)
        logView.text = content.ifBlank { "Belum ada error yang tercatat." }
        val entries = if (content.isBlank()) 0 else Regex("(?m)^\\[\\d{4}-").findAll(content).count()
        countView.text = "$entries catatan • penyimpanan dibatasi agar tidak membesar"
    }

    private fun copyLogs() {
        val content = AppErrorLog.read(this)
        if (content.isBlank()) {
            Toast.makeText(this, "Belum ada log untuk disalin", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PortTube error logs", content))
        Toast.makeText(this, "Log berhasil disalin", Toast.LENGTH_SHORT).show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Bersihkan log?")
            .setMessage("Semua catatan error yang tersimpan akan dihapus.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Bersihkan") { _, _ ->
                AppErrorLog.clear(this)
                refreshLogs()
                Toast.makeText(this, "Log dibersihkan", Toast.LENGTH_SHORT).show()
            }
            .let { GlassBlur.show(it) }
    }
}
