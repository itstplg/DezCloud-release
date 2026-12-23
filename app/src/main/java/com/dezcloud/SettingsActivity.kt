package com.dezcloud

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    private val cfg by lazy { getSharedPreferences("cfg", 0) }
    private lateinit var page: LinearLayout
    private var card: LinearLayout? = null
    private var leftAt = 0L
    private var summaryCard: LinearLayout? = null

    private fun dp(v: Int) = DezTheme.dp(this, v)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        actionBar?.apply {
            title = "Pengaturan"
            setDisplayHomeAsUpEnabled(true)
        }
        window.statusBarColor = DezTheme.bg(this)
        window.navigationBarColor = DezTheme.bg(this)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(DezTheme.surface(this@SettingsActivity))
            addView(page)
        })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3) {
            if (resultCode == RESULT_OK) {
                val lfCnt = cfg.getInt("lastFreeCount", 0)
                val lfBytes = cfg.getLong("lastFreeBytes", 0L)
                val lfMsg = if (lfCnt > 0) "$lfCnt foto dihapus dari HP • Hemat ${Thumbs.formatSize(lfBytes)} • Salinan Telegram aman."
                else "Foto berhasil dihapus dari HP. Salinan di Telegram tetap aman."
                Toast.makeText(this, lfMsg, Toast.LENGTH_LONG).show()
                draw()
            } else {
                Toast.makeText(this, "Dibatalkan, tidak ada foto yang dihapus.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { draw() }.onFailure {
            Toast.makeText(this, "Gagal memuat Setelan: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onStop() {
        super.onStop()
        leftAt = System.currentTimeMillis()
    }

    override fun onRestart() {
        super.onRestart()
        if (cfg.getBoolean("lock", false) && System.currentTimeMillis() - leftAt > 60_000) {
            finish()
        }
    }

    private fun reschedule() {
        val net = if (cfg.getBoolean("wifi", true)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val req = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(net)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("auto", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    private fun section(name: String) {
        page.addView(TextView(this).apply {
            text = name
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(DezTheme.accent(this@SettingsActivity))
            setPadding(dp(8), dp(20), 0, dp(8))
        })
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DezTheme.roundRect(this@SettingsActivity, DezTheme.bg(this@SettingsActivity), 16)
        }
        page.addView(card)
    }

    private fun row(title: String, sub: String, checked: Boolean? = null, click: () -> Unit) {
        val line = LinearLayout(this).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                if (checked != null) DezTheme.hapticTick(this)
                click()
            }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(DezTheme.fg(this@SettingsActivity))
        })
        texts.addView(TextView(this).apply {
            text = sub
            textSize = 13f
            setTextColor(DezTheme.subFg(this@SettingsActivity))
        })
        line.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (checked != null) {
            line.addView(Switch(this).apply {
                isChecked = checked
                isClickable = false
                isFocusable = false
            })
        }
        card?.addView(line)
    }

    private fun addCloudSummary() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DezTheme.roundRect(this@SettingsActivity, DezTheme.bg(this@SettingsActivity), 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "Ringkasan Cloud"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(DezTheme.fg(this@SettingsActivity))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val savePill = TextView(this).apply {
            text = "Menghitung\u2026"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(DezTheme.onAccentContainer(this@SettingsActivity))
            background = DezTheme.roundRect(this@SettingsActivity, DezTheme.accentContainer(this@SettingsActivity), 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        titleRow.addView(savePill)
        box.addView(titleRow)

        val barWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = DezTheme.roundRect(this@SettingsActivity, DezTheme.soft(this@SettingsActivity), 6)
            clipToOutline = true
        }
        val segSynced = View(this).apply { setBackgroundColor(DezTheme.accent(this@SettingsActivity)) }
        val segCloudOnly = View(this).apply { setBackgroundColor(DezTheme.cloudOnlyColor(this@SettingsActivity)) }
        val segPending = View(this).apply { setBackgroundColor(DezTheme.warm(this@SettingsActivity)) }
        barWrap.addView(segSynced, LinearLayout.LayoutParams(0, dp(10), 1f))
        barWrap.addView(segCloudOnly, LinearLayout.LayoutParams(0, dp(10), 0f))
        barWrap.addView(segPending, LinearLayout.LayoutParams(0, dp(10), 0f))
        box.addView(barWrap, LinearLayout.LayoutParams(-1, dp(10)).apply {
            topMargin = dp(12)
            bottomMargin = dp(10)
        })

        val legend = TextView(this).apply {
            text = "Memuat statistik foto HP & Telegram\u2026"
            textSize = 12.5f
            setTextColor(DezTheme.subFg(this@SettingsActivity))
        }
        box.addView(legend)

        fun bindStats(st: Cloud.SummaryStats) {
            val sum = (st.both + st.cloudOnly + st.pending).coerceAtLeast(1)
            val totalLocal = st.both + st.pending
            val totalCloud = st.both + st.cloudOnly
            (segSynced.layoutParams as LinearLayout.LayoutParams).weight = st.both.toFloat() / sum
            (segCloudOnly.layoutParams as LinearLayout.LayoutParams).weight = st.cloudOnly.toFloat() / sum
            (segPending.layoutParams as LinearLayout.LayoutParams).weight = st.pending.toFloat() / sum
            segSynced.requestLayout()
            segCloudOnly.requestLayout()
            segPending.requestLayout()
            savePill.text = if (st.freeableBytes > 0L) {
                "Hemat ${Thumbs.formatSize(st.freeableBytes)}"
            } else {
                "HP rapi"
            }
            legend.text = "Di HP: $totalLocal foto  \u2022  Di Telegram: $totalCloud foto  \u2022  Belum backup: ${st.pending}"
            box.setOnClickListener(
                if (st.freeableBytes > 0L) android.view.View.OnClickListener {
                    DezTheme.hapticTick(box)
                    Menu.freeSpace(this@SettingsActivity)
                } else null
            )
        }

        summaryCard = box
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        val cached = Cloud.cachedStats
        if (cached != null) bindStats(cached)
        if (cached == null || System.currentTimeMillis() - cached.updatedAt > 15_000L) {
            thread {
                runCatching {
                    val all = Cloud.loadAll(applicationContext)
                    val done = applicationContext.getSharedPreferences("done", 0).all.keys.toSet()
                    Cloud.updateStats(all, done)
                    val fresh = Cloud.cachedStats ?: return@runCatching
                    runOnUiThread {
                        if (isFinishing || isDestroyed || summaryCard !== box) return@runOnUiThread
                        bindStats(fresh)
                    }
                }
            }
        }
    }

    private fun draw() {
        page.removeAllViews()
        addCloudSummary()

        val wifi = cfg.getBoolean("wifi", true)
        val lock = cfg.getBoolean("lock", false)
        val days = cfg.getInt("days", 0)

        section("TELEGRAM")
        row("Bot dan channel", cfg.getString("status", "Belum terhubung").orEmpty()) { telegram() }

        section("BACKUP")
        row("Hanya lewat WiFi", "Hemat kuota seluler", wifi) {
            cfg.edit().putBoolean("wifi", !wifi).apply()
            reschedule()
            draw()
        }
        val allFilesOk = hasAllFilesAccess(this)
        row(
            "Akses folder WhatsApp (Android/media)",
            if (allFilesOk) "Aktif • WhatsApp Images & Sent ikut terbaca"
            else "Ketuk untuk mengaktifkan akses Android/media"
        ) {
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }.onFailure {
                    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                }
            } else {
                Toast.makeText(this, "Sudah aktif otomatis di Android 10 ke bawah", Toast.LENGTH_SHORT).show()
            }
        }
        row("Folder backup", "Pilih folder yang dikirim") { Menu.folders(this) }
        row("Status sinkron", "Terkirim, belum, dan error") { Menu.status(this) }
        row("Pulihkan daftar foto", "Setelah ganti HP, clear data, atau instal ulang") { Menu.restore(this) { draw() } }
        row("Pulihkan file ke HP", "Simpan kembali foto cloud dengan tanggal asli sama") {
            thread {
                val all = runCatching { Cloud.loadAll(applicationContext) }.getOrDefault(emptyList())
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Menu.restorePhotosToPhone(this@SettingsActivity, all) { draw() }
                    }
                }
            }
        }

        section("PENYIMPANAN")
        row("Hapus cache sekarang", "Menghitung ukuran cache… File di Telegram tetap aman") {
            AlertDialog.Builder(this)
                .setMessage("Hapus cache? Foto di HP dan Telegram tidak dihapus.")
                .setPositiveButton("Hapus") { _, _ ->
                    Thumbs.clear(this)
                    getSharedPreferences("hash", 0).edit().clear().apply()
                    draw()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        val cacheRowView = card?.getChildAt((card?.childCount ?: 1) - 1) as? LinearLayout
        val cacheSubTv = (cacheRowView?.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? TextView
        if (cacheSubTv != null) {
            thread {
                val szText = runCatching { Thumbs.formatSize(Thumbs.size(applicationContext)) }.getOrDefault("—")
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && cacheSubTv.isAttachedToWindow) {
                        cacheSubTv.text = "$szText. File di Telegram tetap aman"
                    }
                }
            }
        }
        val values = intArrayOf(0, 3, 7, 30)
        val names = arrayOf("Mati", "3 hari", "7 hari", "1 bulan")
        row("Hapus cache otomatis", names[values.indexOf(days).coerceAtLeast(0)]) {
            AlertDialog.Builder(this)
                .setSingleChoiceItems(names, values.indexOf(days).coerceAtLeast(0)) { d, i ->
                    cfg.edit().putInt("days", values[i]).apply()
                    Thumbs.autoClean(this)
                    d.dismiss()
                    draw()
                }
                .show()
        }
        row("Kosongkan ruang HP", "Pratinjau & hapus foto yang sudah terverifikasi") { Menu.freeSpace(this) }
        row("Bersihkan duplikat & foto mirip", "Duplikat pasti, mirip Telegram & WA vs Asli") { Menu.cleanupHub(this) { draw() } }

        section("KEAMANAN")
        row("Kunci sidik jari", "Minta verifikasi saat membuka aplikasi", lock) {
            Menu.unlock(this, {}) {
                cfg.edit().putBoolean("lock", !lock).apply()
                draw()
            }
        }

        section("APLIKASI")
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrDefault("0.0.1")
        row("Cek update", "DezCloud versi $version") { Updater.check(this, true) }
    }

    private fun telegram() {
        fun input(h: String, key: String, type: Int) = EditText(this).apply {
            hint = h
            inputType = type
            setText(cfg.getString(key, ""))
        }
        val token = input("Token bot", "token", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val chat = input("Chat ID (-100...)", "chat", InputType.TYPE_CLASS_TEXT)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(token)
            addView(chat)
        }
        AlertDialog.Builder(this)
            .setTitle("Hubungkan Telegram")
            .setView(box)
            .setPositiveButton("Simpan & tes") { _, _ ->
                connect(token.text.toString().trim(), chat.text.toString().trim())
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun connect(token: String, chat: String) {
        if (token.isEmpty() || chat.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Data belum lengkap")
                .setMessage("Token bot dan Chat ID wajib diisi.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        cfg.edit().putString("token", token).putString("chat", chat).putString("status", "Mengetes koneksi...").apply()
        draw()
        thread {
            var ok = false
            val message = try {
                val me = Tg.call(token, "getMe", Tg.form(chat)).getJSONObject("result")
                Tg.call(token, "sendMessage", Tg.form(chat).addFormDataPart("text", "DezCloud terhubung"))
                val member = Tg.call(
                    token,
                    "getChatMember",
                    Tg.form(chat).addFormDataPart("user_id", me.getLong("id").toString())
                ).getJSONObject("result")
                ok = true
                val canPin = member.optBoolean("can_edit_messages") || member.optBoolean("can_pin_messages")
                "Terhubung ke @${me.getString("username")}" +
                    if (canPin) "" else ". Peringatan: aktifkan izin Pin/Edit messages agar daftar foto bisa di-pin"
            } catch (e: Exception) {
                "Gagal terhubung: ${e.message ?: "cek token, Chat ID, izin bot, dan internet"}"
            }
            cfg.edit().putString("status", message).putBoolean("syncReq", ok).apply()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                draw()
                AlertDialog.Builder(this)
                    .setTitle(if (ok) "\u2705 Berhasil" else "\u274C Gagal")
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }
}
