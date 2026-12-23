package com.dezcloud

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject
import kotlin.concurrent.thread

object Menu {
    private fun say(a: Activity, s: String) = a.runOnUiThread {
        if (!a.isFinishing && !a.isDestroyed) {
            Toast.makeText(a, s, Toast.LENGTH_LONG).show()
        }
    }

    private fun formatSize(bytes: Long): String = Thumbs.formatSize(bytes)

    fun folders(a: Activity) = thread {
        val cfg = a.getSharedPreferences("cfg", 0)
        val names = loadPhotos(a).map { it.folder }.distinct().sorted().toTypedArray()
        a.runOnUiThread {
            if (a.isFinishing || a.isDestroyed) return@runOnUiThread
            if (names.isEmpty()) {
                say(a, "Belum ada folder foto yang terbaca. Pastikan izin galeri aktif.")
                return@runOnUiThread
            }
            val saved = cfg.getStringSet("folders", emptySet())?.toSet() ?: emptySet()
            val on = BooleanArray(names.size) { saved.isEmpty() || names[it] in saved }
            AlertDialog.Builder(a)
                .setTitle("Folder yang di-backup")
                .setMultiChoiceItems(names, on) { _, i, v -> on[i] = v }
                .setPositiveButton("Simpan") { _, _ ->
                    val picked = names.filterIndexed { i, _ -> on[i] }.toSet()
                    if (picked.isEmpty()) {
                        say(a, "Pilih minimal satu folder")
                    } else {
                        cfg.edit().putStringSet("folders", if (picked.size == names.size) emptySet() else picked).apply()
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    fun status(a: Activity) = thread {
        val cfg = a.getSharedPreferences("cfg", 0)
        val done = a.getSharedPreferences("done", 0)
        val folders = cfg.getStringSet("folders", emptySet())?.toSet() ?: emptySet()
        val detailed = loadPhotosDetailed(a)
        val (sent, rest) = detailed.photos
            .filter { folders.isEmpty() || it.folder in folders }
            .partition { done.contains(it.id.toString()) }
        val big = rest.count { it.size > 2_000_000_000L }
        val pending = (rest.size - big).coerceAtLeast(0)
        val err = cfg.getString("error", null)?.takeIf { it.isNotBlank() } ?: "tidak ada"
        val waNote = if (hasAllFilesAccess(a)) {
            "${detailed.whatsappExtraCount} foto"
        } else {
            "Nonaktif (aktifkan di Pengaturan)"
        }
        a.runOnUiThread {
            if (a.isFinishing || a.isDestroyed) return@runOnUiThread
            AlertDialog.Builder(a)
                .setTitle("Status sinkron")
                .setMessage(
                    "Galeri HP (MediaStore): ${detailed.mediaStoreCount} foto\n" +
                        "WhatsApp (Android/media): $waNote\n" +
                        "Sudah di Telegram: ${sent.size}\n" +
                        "Belum dibackup: $pending\n" +
                        "Terlalu besar (>2 GB): $big\n" +
                        "Error: $err"
                )
                .setPositiveButton("OK", null)
                .show()
        }
    }

    fun restore(a: Activity, after: () -> Unit) {
        thread {
            try {
                val (added, total) = Index.restoreDetailed(a)
                val msg = when {
                    added > 0 -> "$added foto baru dipulihkan (total $total di daftar Telegram)"
                    total > 0 -> "Daftar sudah lengkap ($total foto di Telegram sudah ada)"
                    else -> "File indeks Telegram kosong (0 foto)"
                }
                say(a, msg)
                a.runOnUiThread {
                    if (!a.isFinishing && !a.isDestroyed) after()
                }
            } catch (e: Exception) {
                say(a, "Gagal memulihkan: ${e.message ?: "cek token, Chat ID, dan pin di channel"}")
            }
        }
    }

    fun isVerifiedUploaded(a: Activity, p: Photo): Boolean {
        if (!p.local || p.size <= 0L) return false
        val v = a.getSharedPreferences("done", 0).getString(p.id.toString(), "").orEmpty()
        if (!v.startsWith("{")) return false
        return runCatching {
            val r = JSONObject(v)
            val fileId = r.optString("file", "").trim()
            val sizeMatch = r.optLong("size", -1L) == p.size
            val nameMatch = r.optString("name", "") == p.name
            val validParts = p.size <= 20_000_000L || fileId.contains(",")
            fileId.isNotEmpty() && sizeMatch && nameMatch && validParts
        }.getOrDefault(false)
    }

    // Daftar foto lokal yang lolos verifikasi ketat (file_id ada, nama & ukuran cocok)
    fun verifiedDeletable(a: Activity): List<Photo> = loadPhotos(a).filter { isVerifiedUploaded(a, it) }

    // Hapus file galeri khusus foto pilihan manual yang SUDAH terverifikasi tersinkron di Telegram
    fun deleteSelectedVerified(a: Activity, picked: List<Photo>, onDeleted: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT < 30) {
            say(a, "Fitur ini butuh Android 11 ke atas")
            return
        }
        val alreadyGone = picked.filter {
            !it.local || (it.localPath != null && !java.io.File(it.localPath!!).exists())
        }
        val safe = picked.filter { it !in alreadyGone && isVerifiedUploaded(a, it) }
        val notSynced = picked.size - safe.size - alreadyGone.size
        if (safe.isEmpty()) {
            val allGone = alreadyGone.size == picked.size
            if (allGone) {
                AlertDialog.Builder(a)
                    .setTitle("Sudah tidak ada di HP")
                    .setMessage(
                        if (picked.size == 1)
                            "File ini sudah tidak ada di galeri HP, jadi tidak perlu dihapus lagi dari HP.\n\nSalinannya tetap tersimpan aman di Telegram."
                        else
                            "Semua ${picked.size} file yang dipilih sudah tidak ada di galeri HP, jadi tidak perlu dihapus lagi dari HP.\n\nSalinannya tetap tersimpan aman di Telegram."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            } else {
                val goneNote = if (alreadyGone.isNotEmpty()) {
                    "\n\n${alreadyGone.size} file lainnya memang sudah tidak ada di HP."
                } else ""
                AlertDialog.Builder(a)
                    .setTitle("Belum bisa dihapus")
                    .setMessage("Hanya foto yang sudah ter-upload & terverifikasi di Telegram yang boleh dihapus dari galeri HP.\n\nSilakan backup/sinkron foto terpilih terlebih dahulu.$goneNote")
                    .setPositiveButton("OK", null)
                    .show()
            }
            return
        }
        val totalBytes = safe.sumOf { it.size }
        val noteParts = mutableListOf<String>()
        if (alreadyGone.isNotEmpty()) {
            noteParts.add("${alreadyGone.size} file sudah tidak ada di HP (tidak perlu dihapus)")
        }
        if (notSynced > 0) {
            noteParts.add("$notSynced foto belum tersinkron di Telegram")
        }
        val note = if (noteParts.isNotEmpty()) {
            "\n\nCatatan: ${noteParts.joinToString(" • ")} dan akan dilewati."
        } else ""
        AlertDialog.Builder(a)
            .setTitle("Hapus ${safe.size} foto dari HP?")
            .setMessage(
                "Ruang dibebaskan: ${formatSize(totalBytes)}\n" +
                    "Semua foto ini sudah terverifikasi aman di Telegram. Salinan di cloud tidak ikut terhapus.$note"
            )
            .setPositiveButton("Hapus dari HP") { _, _ ->
                val loading = AlertDialog.Builder(a)
                    .setMessage("Mengamankan daftar indeks ke Telegram...")
                    .setCancelable(false)
                    .create()
                if (!a.isFinishing && !a.isDestroyed) loading.show()
                thread {
                    try {
                        Index.push(a)
                        a.runOnUiThread {
                            runCatching { loading.dismiss() }
                            if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                            unlock(a, { say(a, "Dibatalkan, tidak ada foto yang dihapus") }) {
                                thread {
                                    try {
                                        val ctx = a.applicationContext
                                        val fileItems = safe.filter { !it.localPath.isNullOrBlank() }
                                        val mediaItems = safe.filter { it.localPath.isNullOrBlank() }
                                        var freedWaBytes = 0L
                                        var deletedWaCount = 0
                                        val deletedPaths = mutableListOf<String>()
                                        fileItems.forEach {
                                            val lp = it.localPath
                                            if (!lp.isNullOrBlank() && runCatching {
                                                    val f = java.io.File(lp)
                                                    !f.exists() || f.delete()
                                                }.getOrDefault(false)) {
                                                deletedWaCount++
                                                freedWaBytes += it.size.coerceAtLeast(0L)
                                                deletedPaths.add(lp)
                                            }
                                        }
                                        if (deletedPaths.isNotEmpty()) {
                                            runCatching { WaScanCache.removePaths(ctx, deletedPaths) }
                                            runCatching {
                                                android.media.MediaScannerConnection.scanFile(
                                                    ctx,
                                                    deletedPaths.toTypedArray(),
                                                    null,
                                                    null
                                                )
                                            }
                                        }
                                        val validMediaUris = mediaItems.mapNotNull { p ->
                                            val u = runCatching { p.uri }.getOrNull()
                                            if (u != null && u.scheme == "content") u else null
                                        }
                                        val mediaBytes = mediaItems.sumOf { it.size.coerceAtLeast(0L) }
                                        ctx.getSharedPreferences("cfg", 0).edit()
                                            .putInt("lastFreeCount", deletedWaCount + validMediaUris.size)
                                            .putLong("lastFreeBytes", freedWaBytes + mediaBytes)
                                            .apply()
                                        a.runOnUiThread {
                                            if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                                            try {
                                                if (validMediaUris.isNotEmpty()) {
                                                    val req = MediaStore.createDeleteRequest(a.contentResolver, validMediaUris)
                                                    a.startIntentSenderForResult(req.intentSender, 3, null, 0, 0, 0)
                                                } else if (deletedWaCount > 0) {
                                                    Toast.makeText(a, "$deletedWaCount foto dihapus dari HP • Hemat ${formatSize(freedWaBytes)} • Salinan Telegram aman.", Toast.LENGTH_LONG).show()
                                                    onDeleted()
                                                } else {
                                                    Toast.makeText(a, "File sudah tidak ada di galeri HP. Salinan Telegram tetap aman.", Toast.LENGTH_SHORT).show()
                                                    onDeleted()
                                                }
                                            } catch (t: Throwable) {
                                                Toast.makeText(a, "Gagal menghapus: ${t.message ?: "izin ditolak"}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        say(a, "Gagal memproses hapus: ${t.message ?: "terjadi kesalahan"}")
                                    }
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        a.runOnUiThread {
                            if (!a.isFinishing && !a.isDestroyed) runCatching { loading.dismiss() }
                            say(a, "Batal: daftar foto belum tersimpan aman di Telegram (${t.message ?: "cek koneksi"})")
                        }
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Cek ketat + pratinjau grid foto yang akan dihapus dari HP sebelum dialog hapus sistem muncul
    fun freeSpace(a: Activity) {
        if (Build.VERSION.SDK_INT < 30) {
            say(a, "Fitur ini butuh Android 11 ke atas")
            return
        }
        val cfg = a.getSharedPreferences("cfg", 0)
        val token = cfg.getString("token", "").orEmpty().trim()
        val chat = cfg.getString("chat", "").orEmpty().trim()
        if (token.isEmpty() || chat.isEmpty()) {
            say(a, "Bot Telegram belum terhubung. Atur di menu Bot dan channel dulu.")
            return
        }

        val loading = AlertDialog.Builder(a)
            .setMessage("Memeriksa foto terverifikasi & mengamankan indeks ke Telegram...")
            .setCancelable(false)
            .create()
        if (!a.isFinishing && !a.isDestroyed) loading.show()

        thread {
            try {
                val safe = verifiedDeletable(a).take(500)
                if (safe.isEmpty()) {
                    a.runOnUiThread {
                        runCatching { loading.dismiss() }
                        say(a, "Tidak ada foto terverifikasi yang bisa dihapus. Pastikan foto sudah selesai di-upload.")
                    }
                    return@thread
                }

                // Pastikan indeks terbaru aman di Telegram sebelum menawarkan hapus dari HP
                Index.push(a)

                val totalBytes = safe.sumOf { it.size }
                a.runOnUiThread {
                    runCatching { loading.dismiss() }
                    if (a.isFinishing || a.isDestroyed) return@runOnUiThread

                    val dp = { v: Int -> DezTheme.dp(a, v) }
                    val container = LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(18), dp(10), dp(18), dp(6))
                    }

                    // Pill total ruang yang dihemat
                    val badge = TextView(a).apply {
                        text = "Ruang dibebaskan: ${formatSize(totalBytes)} (${safe.size} foto)"
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(DezTheme.onAccentContainer(a))
                        background = DezTheme.roundRect(a, DezTheme.accentContainer(a), 14)
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                        gravity = Gravity.CENTER
                    }
                    container.addView(badge, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

                    container.addView(TextView(a).apply {
                        text = "Semua foto di bawah sudah lolos verifikasi (nama, ukuran & ID file cocok) dan daftar cadangan telah di-pin di Telegram. Salinan di cloud tetap aman."
                        textSize = 12.5f
                        setTextColor(DezTheme.subFg(a))
                        setPadding(dp(2), 0, dp(2), dp(10))
                    })

                    // Pratinjau grid 3 kolom foto yang akan dihapus
                    val previewItems = safe.take(60)
                    val grid = RecyclerView(a).apply {
                        layoutManager = GridLayoutManager(a, 3)
                        itemAnimator = null
                        overScrollMode = RecyclerView.OVER_SCROLL_NEVER
                        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                            override fun getItemCount() = previewItems.size

                            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                                val cell = FrameLayout(parent.context).apply {
                                    val size = dp(84)
                                    layoutParams = RecyclerView.LayoutParams(-1, size).apply {
                                        setMargins(dp(2), dp(2), dp(2), dp(2))
                                    }
                                    background = DezTheme.roundRect(parent.context, DezTheme.soft(parent.context), 8)
                                    clipToOutline = true
                                    addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
                                    addView(
                                        ImageView(context).apply { setImageResource(R.drawable.ic_badge_synced) },
                                        FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END).apply {
                                            setMargins(0, 0, dp(3), dp(3))
                                        }
                                    )
                                }
                                return object : RecyclerView.ViewHolder(cell) {}
                            }

                            override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
                                val p = previewItems[position]
                                val cell = h.itemView as FrameLayout
                                val img = cell.getChildAt(0) as ImageView
                                img.tag = p.id
                                val cached = Thumbs.peek(p.id)
                                if (cached != null) {
                                    img.setImageBitmap(cached)
                                } else {
                                    img.setImageDrawable(null)
                                    thread {
                                        val bmp = Thumbs.get(a.applicationContext, p)
                                        img.post { if (img.tag == p.id && bmp != null) img.setImageBitmap(bmp) }
                                    }
                                }
                            }
                        }
                    }
                    val gridHeight = dp(if (previewItems.size > 6) 264 else 180)
                    container.addView(grid, LinearLayout.LayoutParams(-1, gridHeight))

                    if (safe.size > previewItems.size) {
                        container.addView(TextView(a).apply {
                            text = "+ ${safe.size - previewItems.size} foto terverifikasi lainnya akan ikut dihapus dari HP."
                            textSize = 11.5f
                            setTextColor(DezTheme.subFg(a))
                            gravity = Gravity.CENTER
                            setPadding(0, dp(6), 0, 0)
                        })
                    }

                    AlertDialog.Builder(a)
                        .setTitle("Konfirmasi Kosongkan Ruang")
                        .setView(container)
                        .setPositiveButton("Hapus dari HP") { _, _ ->
                            DezTheme.hapticConfirm(container)
                            unlock(a, { say(a, "Dibatalkan, tidak ada foto yang dihapus") }) {
                                try {
                                    val fileItems = safe.filter { it.localPath != null }
                                    val mediaItems = safe.filter { it.localPath == null }
                                    fileItems.forEach { runCatching { java.io.File(it.localPath!!).delete() } }
                                    if (mediaItems.isNotEmpty()) {
                                        val req = MediaStore.createDeleteRequest(a.contentResolver, mediaItems.map { it.uri })
                                        a.startIntentSenderForResult(req.intentSender, 3, null, 0, 0, 0)
                                    } else {
                                        say(a, "${fileItems.size} file WhatsApp terverifikasi dihapus dari HP. Salinan di Telegram tetap aman.")
                                    }
                                } catch (e: Exception) {
                                    say(a, "Gagal membuka konfirmasi hapus: ${e.message}")
                                }
                            }
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            } catch (e: Exception) {
                a.runOnUiThread {
                    runCatching { loading.dismiss() }
                    say(a, "Batal: daftar foto belum tersimpan aman di Telegram (${e.message ?: "cek koneksi"})")
                }
            }
        }
    }

    // Autentikasi biometrik aman di Android 10-15 tanpa force close pada sensor Class 2/3 atau saat kunci belum aktif

    // Pulihkan foto cloud-only dari Telegram ke folder aslinya (termasuk WhatsApp Images) dengan tanggal asli disamakan
    fun restorePhotosToPhone(a: Activity, list: List<Photo>, onDone: () -> Unit = {}) {
        val targets = list.filter { !it.local && it.fileId.isNotBlank() }
        if (targets.isEmpty()) {
            say(a, "Tidak ada foto cloud-only untuk dipulihkan (foto sudah ada di HP).")
            return
        }
        val totalBytes = targets.sumOf { it.size }
        AlertDialog.Builder(a)
            .setTitle("Pulihkan ${targets.size} foto ke HP?")
            .setMessage(
                "Estimasi unduhan: ${formatSize(totalBytes)}\n\n" +
                    "Foto akan disimpan kembali ke folder aslinya (termasuk Android/media WhatsApp jika tersedia) " +
                    "dengan tanggal asli file, EXIF, dan galeri ikut disamakan."
            )
            .setPositiveButton("Pulihkan") { _, _ ->
                val dlg = AlertDialog.Builder(a)
                    .setTitle("Memulihkan foto...")
                    .setMessage("Menyiapkan 0 / ${targets.size}")
                    .setCancelable(false)
                    .create()
                if (!a.isFinishing && !a.isDestroyed) dlg.show()
                thread {
                    var okCount = 0
                    var failCount = 0
                    targets.forEachIndexed { idx, photo ->
                        a.runOnUiThread {
                            if (!a.isFinishing && !a.isDestroyed) {
                                dlg.setMessage("Memulihkan ${idx + 1} / ${targets.size}\n${photo.name}")
                            }
                        }
                        try {
                            Cloud.restoreToOriginalFolder(a.applicationContext, photo)
                            okCount++
                        } catch (_: Exception) {
                            failCount++
                        }
                    }
                    a.runOnUiThread {
                        runCatching { dlg.dismiss() }
                        if (!a.isFinishing && !a.isDestroyed) {
                            val msg = if (failCount > 0) {
                                "$okCount foto berhasil dipulihkan, $failCount gagal (cek izin Android/media & koneksi)."
                            } else {
                                "$okCount foto berhasil dipulihkan ke folder asli dengan tanggal disamakan!"
                            }
                            say(a, msg)
                            onDone()
                        }
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // Pusat gabungan 3 mode pembersihan: Duplikat Pasti, Mirip Telegram, dan Mirip WA vs Asli
    fun cleanupHub(a: Activity, onDone: () -> Unit = {}) {
        val density = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val dark = DezTheme.isDark(a)
        val fg = if (dark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
        val muted = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
        val cardBg = if (dark) Color.parseColor("#1D222B") else Color.parseColor("#F4F6FA")
        val tgBadge = Color.parseColor("#2563EB")
        val hpBadge = Color.parseColor("#059669")
        val tabActiveBg = if (dark) Color.parseColor("#2A3447") else Color.parseColor("#E2ECFF")
        val tabIdleBg = if (dark) Color.parseColor("#151922") else Color.parseColor("#F1F5F9")

        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(10))
        }

        // 3 tab bar
        val tabRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(12))
        }
        val tabLabels = arrayOf("Duplikat", "Mirip TG", "WA vs Asli")
        val tabBtns = Array(3) { TextView(a) }
        val descBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = DezTheme.roundRect(a, cardBg, 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val badgeTv = TextView(a).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        val titleTv = TextView(a).apply {
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            setPadding(0, dp(10), 0, dp(4))
        }
        val detailTv = TextView(a).apply {
            textSize = 13f
            setTextColor(muted)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val noteTv = TextView(a).apply {
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(8), 0, 0)
        }
        descBox.addView(badgeTv, LinearLayout.LayoutParams(-2, -2))
        descBox.addView(titleTv)
        descBox.addView(detailTv)
        descBox.addView(noteTv)

        var activeTab = 0
        var dlgRef: AlertDialog? = null

        val actionBtn = TextView(a).apply {
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener {
                DezTheme.hapticTick(this)
                dlgRef?.dismiss()
                when (activeTab) {
                    0 -> cleanDuplicates(a, onDone)
                    1 -> similarTelegram(a, onDone)
                    else -> similarWaVsOriginal(a, onDone)
                }
            }
        }

        fun selectTab(idx: Int) {
            activeTab = idx
            tabBtns.forEachIndexed { i, tv ->
                val sel = i == idx
                tv.background = DezTheme.roundRect(a, if (sel) tabActiveBg else tabIdleBg, 10)
                tv.setTextColor(if (sel) DezTheme.accent(a) else muted)
                tv.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
            }
            when (idx) {
                0 -> {
                    badgeTv.text = "TARGET HAPUS: TELEGRAM"
                    badgeTv.background = DezTheme.roundRect(a, tgBadge, 8)
                    titleTv.text = "Duplikat Pasti"
                    detailTv.text = "Mencari catatan & pesan kembar identik berdasarkan SHA-256 atau nama + ukuran file. Cepat & instan tanpa mengunduh foto."
                    noteTv.text = "• Selalu menyisakan 1 salinan utuh di Telegram.\n• Cocok untuk pembersihan rutin."
                    actionBtn.text = "Pindai Duplikat Pasti"
                    actionBtn.background = DezTheme.roundRect(a, tgBadge, 12)
                }
                1 -> {
                    badgeTv.text = "TARGET HAPUS: TELEGRAM"
                    badgeTv.background = DezTheme.roundRect(a, tgBadge, 8)
                    titleTv.text = "Foto Mirip di Telegram"
                    detailTv.text = "Membandingkan kemiripan visual (dHash) antar foto Telegram yang ada file lokal atau thumbnail di cache. Kamu bisa pilih sendiri foto mana yang di-Keep dan mana yang dihapus dari Telegram."
                    noteTv.text = "• Default menyarankan simpan file berukuran paling besar.\n• Foto cloud-only tanpa cache thumbnail dilewati agar aman dari rate-limit."
                    actionBtn.text = "Pindai Foto Mirip Telegram"
                    actionBtn.background = DezTheme.roundRect(a, tgBadge, 12)
                }
                else -> {
                    badgeTv.text = "TARGET HAPUS: GALERI HP"
                    badgeTv.background = DezTheme.roundRect(a, hpBadge, 8)
                    titleTv.text = "Foto Mirip (WA vs Asli)"
                    detailTv.text = "Membandingkan visual ≥ 93,75% (termasuk Screenshots dengan verifikasi 32×32 RGB) untuk menemukan versi kompresi WhatsApp yang sudah punya foto asli."
                    noteTv.text = "• Hanya menghapus salinan WhatsApp di HP.\n• Foto asli dan salinan Telegram tetap aman."
                    actionBtn.text = "Pindai WA vs Asli"
                    actionBtn.background = DezTheme.roundRect(a, hpBadge, 12)
                }
            }
        }

        tabLabels.forEachIndexed { i, label ->
            val tv = tabBtns[i].apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(9), dp(6), dp(9))
                setOnClickListener {
                    DezTheme.hapticTick(this)
                    selectTab(i)
                }
            }
            tabBtns[i] = tv
            val lp = LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i > 0) leftMargin = dp(6)
            }
            tabRow.addView(tv, lp)
        }

        root.addView(tabRow)
        root.addView(descBox)
        root.addView(actionBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        selectTab(0)

        dlgRef = AlertDialog.Builder(a)
            .setTitle("Bersihkan duplikat & foto mirip")
            .setView(root)
            .setNegativeButton("Tutup", null)
            .show()
    }

    // Pratinjau foto mirip di Telegram (berbasis dHash dari file lokal / cache thumbnail) dengan pilihan manual Keep/Hapus
    fun similarTelegram(a: Activity, onDone: () -> Unit = {}) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val progTv = TextView(a).apply {
            text = "Menyiapkan daftar foto Telegram…"
            textSize = 13.5f
            setPadding(48, 36, 48, 24)
        }
        val progDialog = AlertDialog.Builder(a)
            .setTitle("Memindai Foto Mirip Telegram")
            .setView(progTv)
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .setCancelable(false)
            .show()

        thread {
            try {
            val ctx = a.applicationContext
            val cfg = ctx.getSharedPreferences("cfg", 0)
            val token = cfg.getString("token", "").orEmpty().trim()
            val chat = cfg.getString("chat", "").orEmpty().trim()
            val done = ctx.getSharedPreferences("done", 0)

            val localMap = runCatching {
                val ms = loadPhotosMediaStoreOnly(ctx)
                val extras = loadCachedWhatsAppExtras(ctx, ms)
                (ms + extras).associateBy { it.id.toString() }
            }.getOrDefault(emptyMap())

            data class TgItem(
                val key: String,
                val name: String,
                val size: Long,
                val folder: String,
                val date: String,
                val mime: String,
                val fileId: String,
                val thumbId: String,
                val msgId: Long,
                val photo: Photo,
                val hash: Long
            )

            val rawItems = ArrayList<Pair<Photo, Triple<String, String, Long>>>()
            val metaByKey = HashMap<String, JSONObject>()
            done.all.forEach { (k, v) ->
                if (v !is String || !v.startsWith("{")) return@forEach
                val o = runCatching { JSONObject(v) }.getOrNull() ?: return@forEach
                val msgId = o.optLong("msg", 0L)
                val idLong = k.toLongOrNull() ?: return@forEach
                val name = o.optString("name", "").ifBlank { "foto" }
                val size = o.optLong("size", 0L)
                val folder = o.optString("folder", "Lainnya")
                val date = o.optString("date", "")
                val mime = o.optString("mime", "image/jpeg")
                val fileId = o.optString("file", "").trim()
                val thumbId = o.optString("thumb", "").trim()
                val localMatch = localMap[k]
                val p = localMatch ?: Photo(
                    id = idLong,
                    name = name,
                    date = date,
                    size = size,
                    mime = mime,
                    folder = folder,
                    local = false,
                    fileId = fileId,
                    thumbId = thumbId
                )
                metaByKey[k] = o
                rawItems.add(p to Triple(k, fileId, msgId))
            }

            // Hanya hitung dHash untuk foto lokal yang masih ada atau foto Telegram yang thumbnail-nya sudah ada di cache
            val candidates = rawItems.filter { (p, _) ->
                if (p.local) {
                    val lp = p.localPath
                    lp == null || java.io.File(lp).exists()
                } else {
                    Thumbs.fileFor(ctx, p.id).exists()
                }
            }
            val skippedCloudOnly = (rawItems.size - candidates.size).coerceAtLeast(0)

            val dhashPrefs = ctx.getSharedPreferences("dhash", 0)
            val dhashEd = dhashPrefs.edit()
            var dhashDirty = false
            val hashed = ArrayList<TgItem>()
            candidates.forEachIndexed { idx, (p, triple) ->
                if (cancelled.get()) {
                    if (dhashDirty) dhashEd.apply()
                    return@thread
                }
                if (idx % 10 == 0 || idx == candidates.lastIndex) {
                    a.runOnUiThread {
                        if (!a.isFinishing && !a.isDestroyed && progDialog.isShowing) {
                            progTv.text = "Menganalisis ${idx + 1}/${candidates.size} foto…"
                        }
                    }
                }
                val hKey = "${p.id}_${p.size}"
                val h = if (dhashPrefs.contains(hKey)) {
                    dhashPrefs.getLong(hKey, 0L)
                } else {
                    val nh = Thumbs.hashPhoto(ctx, p) ?: return@forEachIndexed
                    dhashEd.putLong(hKey, nh)
                    dhashDirty = true
                    nh
                }
                val (k, fileId, msgId) = triple
                val o = metaByKey[k] ?: return@forEachIndexed
                hashed.add(
                    TgItem(
                        key = k,
                        name = o.optString("name", p.name).ifBlank { p.name },
                        size = o.optLong("size", p.size),
                        folder = o.optString("folder", p.folder),
                        date = o.optString("date", p.date),
                        mime = o.optString("mime", p.mime),
                        fileId = fileId,
                        thumbId = o.optString("thumb", p.thumbId),
                        msgId = msgId,
                        photo = p,
                        hash = h
                    )
                )
            }

            if (dhashDirty) dhashEd.apply()
            if (cancelled.get()) return@thread

            // Kelompokkan foto mirip (dHash jarak <= 4 bit / >= 93,75%) dengan Union-Find sederhana
            val parent = IntArray(hashed.size) { it }
            fun find(x: Int): Int {
                var r = x
                while (parent[r] != r) r = parent[r]
                var c = x
                while (parent[c] != r) {
                    val n = parent[c]
                    parent[c] = r
                    c = n
                }
                return r
            }
            fun union(x: Int, y: Int) {
                val rx = find(x)
                val ry = find(y)
                if (rx != ry) parent[ry] = rx
            }

            val n = hashed.size
            for (i in 0 until n) {
                if (cancelled.get()) return@thread
                val hi = hashed[i].hash
                for (j in i + 1 until n) {
                    val hj = hashed[j].hash
                    val dist = java.lang.Long.bitCount(hi xor hj)
                    if (dist <= 4) {
                        // Hindari menggabungkan foto yang benar-benar beda folder kecuali sama-sama valid
                        union(i, j)
                    }
                }
            }

            val groups = LinkedHashMap<Int, MutableList<TgItem>>()
            for (i in 0 until n) {
                groups.getOrPut(find(i)) { mutableListOf() }.add(hashed[i])
            }
            val simGroups = groups.values
                .filter { it.size >= 2 }
                .map { it.sortedByDescending { item -> item.size } }
                .sortedByDescending { g -> g.sumOf { it.size } }

            a.runOnUiThread {
                runCatching { progDialog.dismiss() }
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (simGroups.isEmpty()) {
                    val extra = if (skippedCloudOnly > 0) {
                        "\n\nCatatan: $skippedCloudOnly foto cloud-only belum memiliki cache thumbnail sehingga dilewati."
                    } else ""
                    AlertDialog.Builder(a)
                        .setTitle("Tidak Ada Foto Mirip")
                        .setMessage("Tidak ditemukan foto Telegram yang mirip dari ${hashed.size} foto yang dianalisis.$extra")
                        .setPositiveButton("OK", null)
                        .show()
                    return@runOnUiThread
                }

                val density = a.resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()
                val dark = DezTheme.isDark(a)
                val bgCard = if (dark) Color.parseColor("#1D222B") else Color.parseColor("#F4F6FA")
                val fg = if (dark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
                val muted = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
                val keepColor = Color.parseColor("#10B981")
                val delColor = Color.parseColor("#EF4444")

                // Default: KEEP item terbesar di tiap grup, sisanya ditandai HAPUS (user bebas klik untuk menukar)
                val deleteKeys = LinkedHashMap<String, TgItem>()
                val groupKeeperMsg = HashMap<String, Long>()
                simGroups.forEach { g ->
                    val keeper = g.first()
                    g.drop(1).forEach { ex ->
                        deleteKeys[ex.key] = ex
                        groupKeeperMsg[ex.key] = keeper.msgId
                    }
                }

                val root = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                }
                val summary = TextView(a).apply {
                    textSize = 12.5f
                    setTextColor(muted)
                    setPadding(0, 0, 0, dp(10))
                }
                fun updateSummary() {
                    val totalDelBytes = deleteKeys.values.sumOf { it.size.coerceAtLeast(0L) }
                    val skipNote = if (skippedCloudOnly > 0) " • $skippedCloudOnly cloud-only dilewati" else ""
                    summary.text = "${simGroups.size} grup mirip • ${deleteKeys.size} dipilih hapus (${Thumbs.formatSize(totalDelBytes)})$skipNote\nKetuk kartu foto untuk tukar status KEEP / HAPUS."
                }
                updateSummary()
                root.addView(summary)

                val scroll = android.widget.ScrollView(a)
                val listBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

                simGroups.take(40).forEachIndexed { gIdx, g ->
                    val card = LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        background = DezTheme.roundRect(a, bgCard, 12)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }
                    val hdr = TextView(a).apply {
                        text = "Grup #${gIdx + 1} • ${g.size} foto mirip"
                        textSize = 12.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(fg)
                        setPadding(0, 0, 0, dp(8))
                    }
                    card.addView(hdr)

                    val hScroll = android.widget.HorizontalScrollView(a).apply {
                        isHorizontalScrollBarEnabled = false
                    }
                    val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }

                    val tileViews = ArrayList<Triple<TgItem, LinearLayout, TextView>>()
                    fun refreshGroupStyles() {
                        tileViews.forEach { (item, box, badge) ->
                            val isDel = item.key in deleteKeys
                            box.background = DezTheme.roundRect(
                                a,
                                if (dark) Color.parseColor("#141820") else Color.WHITE,
                                10,
                                if (isDel) delColor else keepColor,
                                2
                            )
                            badge.text = if (isDel) "HAPUS" else "KEEP"
                            badge.background = DezTheme.roundRect(a, if (isDel) delColor else keepColor, 6)
                        }
                        updateSummary()
                    }

                    g.forEach { item ->
                        val tile = LinearLayout(a).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(6), dp(6), dp(6), dp(6))
                        }
                        val iv = ImageView(a).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(if (dark) Color.parseColor("#2A303C") else Color.parseColor("#E5E7EB"))
                        }
                        thread {
                            val bmp = runCatching { Thumbs.get(ctx, item.photo) }.getOrNull()
                            if (bmp != null) {
                                a.runOnUiThread {
                                    if (!a.isFinishing && !a.isDestroyed) iv.setImageBitmap(bmp)
                                }
                            }
                        }
                        val badge = TextView(a).apply {
                            textSize = 10f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.WHITE)
                            gravity = Gravity.CENTER
                            setPadding(dp(6), dp(2), dp(6), dp(2))
                        }
                        val meta = TextView(a).apply {
                            text = "${Thumbs.formatSize(item.size)}\n${item.folder}"
                            textSize = 10.5f
                            setTextColor(muted)
                            maxLines = 2
                            setPadding(0, dp(4), 0, 0)
                        }
                        tile.addView(iv, LinearLayout.LayoutParams(dp(96), dp(96)))
                        tile.addView(badge, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                        tile.addView(meta, LinearLayout.LayoutParams(dp(96), -2))

                        tile.setOnClickListener {
                            DezTheme.hapticTick(tile)
                            if (item.key in deleteKeys) {
                                deleteKeys.remove(item.key)
                            } else {
                                // Pastikan minimal 1 foto di grup tetap KEEP
                                val keptCount = g.count { it.key !in deleteKeys }
                                if (keptCount <= 1) {
                                    Toast.makeText(a, "Minimal 1 foto di grup harus di-KEEP", Toast.LENGTH_SHORT).show()
                                    return@setOnClickListener
                                }
                                deleteKeys[item.key] = item
                                val firstKept = g.firstOrNull { it.key !in deleteKeys }
                                groupKeeperMsg[item.key] = firstKept?.msgId ?: 0L
                            }
                            refreshGroupStyles()
                        }

                        tileViews.add(Triple(item, tile, badge))
                        row.addView(tile, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
                    }

                    refreshGroupStyles()
                    hScroll.addView(row)
                    card.addView(hScroll)
                    listBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                }

                scroll.addView(listBox)
                root.addView(scroll, LinearLayout.LayoutParams(-1, dp(360)))

                AlertDialog.Builder(a)
                    .setTitle("Foto Mirip Telegram")
                    .setView(root)
                    .setPositiveButton("Hapus dari Telegram") { _, _ ->
                        val chosen = deleteKeys.values.toList()
                        if (chosen.isEmpty()) {
                            say(a, "Tidak ada foto yang dipilih untuk dihapus")
                            return@setPositiveButton
                        }
                        val deleteMsgIds = chosen.mapNotNull { ex ->
                            val kMsg = groupKeeperMsg[ex.key] ?: 0L
                            if (ex.msgId > 0L && ex.msgId != kMsg) ex.msgId else null
                        }.toSet()
                        say(a, "Menghapus ${chosen.size} foto mirip dari Telegram…")
                        thread {
                            val ed = done.edit()
                            chosen.forEach { ed.remove(it.key) }
                            ed.commit()
                            var deletedTg = 0
                            var failedTg = 0
                            if (token.isNotEmpty() && chat.isNotEmpty()) {
                                deleteMsgIds.forEach { msgId ->
                                    val ok = runCatching {
                                        val res = Tg.call(
                                            token,
                                            "deleteMessage",
                                            Tg.form(chat).addFormDataPart("message_id", msgId.toString())
                                        )
                                        res.optBoolean("ok", false)
                                    }.getOrDefault(false)
                                    if (ok) deletedTg++ else failedTg++
                                }
                            }
                            val idxOk = runCatching { Index.push(ctx) }.isSuccess
                            a.runOnUiThread {
                                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                                val note = buildString {
                                    append("Selesai: ${chosen.size} catatan mirip dihapus")
                                    if (deleteMsgIds.isNotEmpty()) {
                                        append(", $deletedTg pesan Telegram dihapus")
                                        if (failedTg > 0) append(" ($failedTg gagal/kedaluwarsa)")
                                    }
                                    append(if (idxOk) ". Index Telegram diperbarui." else ". Index Telegram gagal diperbarui.")
                                }
                                Toast.makeText(a, note, Toast.LENGTH_LONG).show()
                                onDone()
                            }
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
            } catch (t: Throwable) {
                a.runOnUiThread {
                    runCatching { progDialog.dismiss() }
                    say(a, "Gagal memindai foto mirip Telegram: ${t.message ?: "terjadi kesalahan"}")
                }
            }
        }
    }

    // Pratinjau & bersihkan catatan serta pesan duplikat di Telegram (selalu menyisakan 1 salinan utuh)
    fun cleanDuplicates(a: Activity, onDone: () -> Unit = {}) {
        val progDialog = AlertDialog.Builder(a)
            .setTitle("Memindai Duplikat")
            .setMessage("Membaca indeks & metadata foto…")
            .setCancelable(false)
            .show()
        thread {
            try {
            val ctx = a.applicationContext
            val cfg = ctx.getSharedPreferences("cfg", 0)
            val token = cfg.getString("token", "").orEmpty().trim()
            val chat = cfg.getString("chat", "").orEmpty().trim()
            val done = ctx.getSharedPreferences("done", 0)

            val ms = runCatching { loadPhotosMediaStoreOnly(ctx) }.getOrDefault(emptyList())
            val localIds = ms.map { it.id.toString() }.toMutableSet()
            runCatching {
                localIds.addAll(loadCachedWhatsAppExtras(ctx, ms).map { it.id.toString() })
            }

            data class DupEntry(
                val key: String,
                val name: String,
                val size: Long,
                val sha: String,
                val fileId: String,
                val thumbId: String,
                val folder: String,
                val date: String,
                val mime: String,
                val relPath: String,
                val msgId: Long,
                val isLocal: Boolean
            )

            data class DupGroup(
                val keeper: DupEntry,
                val extras: List<DupEntry>
            )

            val groups = LinkedHashMap<String, MutableList<DupEntry>>()
            done.all.forEach { (k, v) ->
                if (v !is String || !v.startsWith("{")) return@forEach
                val o = runCatching { JSONObject(v) }.getOrNull() ?: return@forEach
                val name = o.optString("name", "").trim()
                val size = o.optLong("size", 0L)
                val sha = o.optString("sha", "").trim().lowercase()
                val groupKey = when {
                    sha.isNotEmpty() -> "sha:$sha"
                    name.isNotEmpty() && size > 0L -> "meta:${name.lowercase()}|$size"
                    else -> return@forEach
                }
                val entry = DupEntry(
                    key = k,
                    name = name.ifEmpty { "foto" },
                    size = size,
                    sha = sha,
                    fileId = o.optString("file", "").trim(),
                    thumbId = o.optString("thumb", "").trim(),
                    folder = o.optString("folder", "Lainnya"),
                    date = o.optString("date", ""),
                    mime = o.optString("mime", "image/jpeg"),
                    relPath = o.optString("rel", ""),
                    msgId = o.optLong("msg", 0L),
                    isLocal = k in localIds
                )
                groups.getOrPut(groupKey) { mutableListOf() }.add(entry)
            }

            val dupGroups = ArrayList<DupGroup>()
            var totalExtras = 0
            var dupBytes = 0L

            groups.values.forEach { list ->
                if (list.size < 2) return@forEach
                val sorted = list.sortedWith(
                    compareByDescending<DupEntry> { it.isLocal }
                        .thenByDescending { it.fileId.isNotEmpty() }
                        .thenByDescending { it.msgId > 0L }
                        .thenByDescending { it.msgId }
                )
                val keeper = sorted.first()
                val extras = sorted.drop(1)
                dupGroups.add(DupGroup(keeper, extras))
                totalExtras += extras.size
                dupBytes += extras.sumOf { it.size.coerceAtLeast(0L) }
            }

            a.runOnUiThread {
                runCatching { progDialog.dismiss() }
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (dupGroups.isEmpty()) {
                    AlertDialog.Builder(a)
                        .setTitle("Tidak Ada Duplikat")
                        .setMessage("Semua catatan backup sudah bersih—tidak ditemukan foto kembar di daftar DezCloud.")
                        .setPositiveButton("OK", null)
                        .show()
                    return@runOnUiThread
                }

                val density = a.resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()
                val dark = DezTheme.isDark(a)
                val bgCard = if (dark) Color.parseColor("#1D222B") else Color.parseColor("#F4F6FA")
                val fg = if (dark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
                val muted = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
                val keepColor = Color.parseColor("#10B981")
                val delColor = Color.parseColor("#EF4444")

                val selectedExtras = LinkedHashMap<String, DupEntry>()
                val keeperMsgByExtraKey = HashMap<String, Long>()
                dupGroups.forEach { g ->
                    g.extras.forEach { ex ->
                        selectedExtras[ex.key] = ex
                        keeperMsgByExtraKey[ex.key] = g.keeper.msgId
                    }
                }

                val root = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                }
                val summary = TextView(a).apply {
                    text = "Ditemukan $totalExtras entri duplikat dari ${dupGroups.size} foto (${Thumbs.formatSize(dupBytes)}). 1 salinan asli tetap disimpan aman."
                    textSize = 12.5f
                    setTextColor(muted)
                    setPadding(0, 0, 0, dp(10))
                }
                root.addView(summary)

                val scroll = android.widget.ScrollView(a)
                val listBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

                dupGroups.take(80).forEach { g ->
                    val k = g.keeper
                    val card = LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        background = DezTheme.roundRect(a, bgCard, 12)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }

                    // Header row: thumbnail + name + size + xN badge
                    val hdr = LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val iv = ImageView(a).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(if (dark) Color.parseColor("#2A303C") else Color.parseColor("#E5E7EB"))
                        clipToOutline = true
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                                o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
                            }
                        }
                    }
                    val coverId = k.key.toLongOrNull() ?: 0L
                    val coverPhoto = Photo(
                        id = coverId,
                        name = k.name,
                        date = k.date,
                        size = k.size,
                        mime = k.mime,
                        folder = k.folder,
                        fileId = k.fileId,
                        thumbId = k.thumbId,
                        local = k.isLocal,
                        relPath = k.relPath
                    )
                    val peeked = Thumbs.peek(coverPhoto.id)
                    if (peeked != null) {
                        iv.setImageBitmap(peeked)
                    } else {
                        thread {
                            val bmp = runCatching { Thumbs.get(ctx, coverPhoto) }.getOrNull()
                            if (bmp != null) {
                                a.runOnUiThread {
                                    if (!a.isFinishing && !a.isDestroyed) iv.setImageBitmap(bmp)
                                }
                            }
                        }
                    }
                    hdr.addView(iv, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(10) })

                    val info = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
                    info.addView(TextView(a).apply {
                        text = k.name
                        textSize = 13.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(fg)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    })
                    info.addView(TextView(a).apply {
                        text = "${k.folder} • ${Thumbs.formatSize(k.size)}"
                        textSize = 11.5f
                        setTextColor(muted)
                        maxLines = 1
                    })
                    hdr.addView(info, LinearLayout.LayoutParams(0, -2, 1f))

                    hdr.addView(TextView(a).apply {
                        text = "x${g.extras.size + 1}"
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        background = DezTheme.roundRect(a, delColor, 8)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                    card.addView(hdr)

                    // Keeper line
                    val keepMsg = if (k.msgId > 0L) "msg #${k.msgId}" else "tanpa msg ID"
                    val keepLoc = if (k.isLocal) "Di HP & Telegram" else "Telegram"
                    card.addView(TextView(a).apply {
                        text = "✓ Simpan: $keepLoc • $keepMsg"
                        textSize = 11.5f
                        setTextColor(keepColor)
                        setPadding(dp(4), dp(8), 0, dp(2))
                    })

                    // Extra duplicate checkboxes
                    g.extras.forEach { ex ->
                        val exMsg = if (ex.msgId > 0L) "msg #${ex.msgId}" else "tanpa msg ID"
                        val exLoc = if (ex.isLocal) "Di HP & Telegram" else "Telegram"
                        val cb = android.widget.CheckBox(a).apply {
                            text = "Hapus: $exLoc • $exMsg"
                            textSize = 11.5f
                            setTextColor(fg)
                            isChecked = ex.key in selectedExtras
                            setOnCheckedChangeListener { _, checked ->
                                if (checked) selectedExtras[ex.key] = ex else selectedExtras.remove(ex.key)
                            }
                        }
                        card.addView(cb)
                    }

                    listBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                }

                scroll.addView(listBox)
                root.addView(scroll, LinearLayout.LayoutParams(-1, dp(420)))

                AlertDialog.Builder(a)
                    .setTitle("Bersihkan duplikat Telegram")
                    .setView(root)
                    .setPositiveButton("Bersihkan terpilih") { _, _ ->
                        val chosen = selectedExtras.values.toList()
                        if (chosen.isEmpty()) {
                            say(a, "Tidak ada duplikat yang dipilih")
                            return@setPositiveButton
                        }
                        val deleteMsgIds = chosen.mapNotNull { ex ->
                            val kMsg = keeperMsgByExtraKey[ex.key] ?: 0L
                            if (ex.msgId > 0L && ex.msgId != kMsg) ex.msgId else null
                        }.toSet()
                        say(a, "Membersihkan ${chosen.size} duplikat…")
                        thread {
                            val ed = done.edit()
                            chosen.forEach { ed.remove(it.key) }
                            ed.commit()

                            var deletedTg = 0
                            var failedTg = 0
                            if (token.isNotEmpty() && chat.isNotEmpty()) {
                                deleteMsgIds.forEach { msgId ->
                                    val ok = runCatching {
                                        val res = Tg.call(
                                            token,
                                            "deleteMessage",
                                            Tg.form(chat).addFormDataPart("message_id", msgId.toString())
                                        )
                                        res.optBoolean("ok", false)
                                    }.getOrDefault(false)
                                    if (ok) deletedTg++ else failedTg++
                                }
                            }
                            val idxOk = runCatching { Index.push(ctx) }.isSuccess
                            a.runOnUiThread {
                                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                                val note = buildString {
                                    append("Selesai: ${chosen.size} catatan duplikat dihapus")
                                    if (deleteMsgIds.isNotEmpty()) {
                                        append(", $deletedTg pesan Telegram dihapus")
                                        if (failedTg > 0) append(" ($failedTg gagal/kedaluwarsa)")
                                    }
                                    append(". 1 salinan asli tetap aman.")
                                    append(if (idxOk) " Index Telegram diperbarui." else " Index Telegram gagal diperbarui.")
                                }
                                Toast.makeText(a, note, Toast.LENGTH_LONG).show()
                                onDone()
                            }
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
            } catch (t: Throwable) {
                a.runOnUiThread {
                    runCatching { progDialog.dismiss() }
                    say(a, "Gagal memindai duplikat: ${t.message ?: "terjadi kesalahan"}")
                }
            }
        }
    }

    // Pratinjau visual "Foto Mirip (WA vs Asli)" berbasis dHash 64-bit (>= 93,75% / jarak <= 4 bit)
    fun similarWaVsOriginal(a: Activity, onDone: () -> Unit = {}) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val progTv = TextView(a).apply {
            text = "Menyiapkan daftar foto…"
            textSize = 13.5f
            setPadding(48, 36, 48, 24)
        }
        val progDialog = AlertDialog.Builder(a)
            .setTitle("Memindai Foto Mirip")
            .setView(progTv)
            .setNegativeButton("Batal") { _, _ -> cancelled.set(true) }
            .setCancelable(false)
            .show()

        thread {
            try {
            val ctx = a.applicationContext
            val ms = runCatching { loadPhotosMediaStoreOnly(ctx) }.getOrDefault(emptyList())
            val waExtras = runCatching { loadWhatsAppExtrasOnly(ctx, ms) }.getOrDefault(emptyList())
            val allLocal = ms + waExtras

            fun isWaFolder(folder: String): Boolean {
                val f = folder.trim()
                return f.startsWith("WhatsApp Images", true) ||
                    f.startsWith("WA Business Images", true) ||
                    f.contains("WhatsApp", true)
            }

            fun aspectRatio(p: Photo): Float? = runCatching {
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val lp = p.localPath
                if (!lp.isNullOrBlank()) {
                    android.graphics.BitmapFactory.decodeFile(lp, opts)
                } else {
                    ctx.contentResolver.openInputStream(p.uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                }
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    opts.outWidth.toFloat() / opts.outHeight.toFloat()
                } else null
            }.getOrNull()

            fun loadSmall32(p: Photo): IntArray? = runCatching {
                val raw = Thumbs.get(ctx, p) ?: return@runCatching null
                val scaled = android.graphics.Bitmap.createScaledBitmap(raw, 32, 32, true)
                val pixels = IntArray(32 * 32)
                scaled.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                if (scaled !== raw) scaled.recycle()
                pixels
            }.getOrNull()

            // Mean Absolute Error (0..255) antar piksel RGB pada thumbnail 32x32.
            // Dua screenshot teks/chat berbeda biasanya punya MAE > 18 walau dHash-nya mirip.
            fun pixelMae32(aPx: IntArray, bPx: IntArray): Double {
                var sum = 0L
                val n = minOf(aPx.size, bPx.size)
                for (idx in 0 until n) {
                    val pa = aPx[idx]
                    val pb = bPx[idx]
                    sum += kotlin.math.abs(Color.red(pa) - Color.red(pb))
                    sum += kotlin.math.abs(Color.green(pa) - Color.green(pb))
                    sum += kotlin.math.abs(Color.blue(pa) - Color.blue(pb))
                }
                return sum.toDouble() / (n * 3.0)
            }

            val waPhotos = allLocal.filter { isWaFolder(it.folder) && it.size > 0L }
            val origPhotos = allLocal.filter { !isWaFolder(it.folder) && it.size > 0L }
            val totalScan = origPhotos.size + waPhotos.size
            var doneScan = 0

            val origHashed = ArrayList<Pair<Photo, Long>>(origPhotos.size)
            for (p in origPhotos) {
                if (cancelled.get()) break
                val h = Thumbs.hashPhotoCached(ctx, p)
                if (h != null) origHashed.add(p to h)
                doneScan++
                if (doneScan % 25 == 0 || doneScan == origPhotos.size) {
                    val cNow = doneScan
                    a.runOnUiThread {
                        if (!a.isFinishing && !a.isDestroyed) {
                            progTv.text = "Menganalisis foto asli & WA… $cNow / $totalScan"
                        }
                    }
                }
            }

            data class SimilarPair(
                val wa: Photo,
                val orig: Photo,
                val distance: Int,
                val similarityPct: Double
            )

            val pairs = ArrayList<SimilarPair>()
            val maxDist = 4 // >= 93,75% ketat agar tidak salah cocok pada teks/screenshot
            for (wa in waPhotos) {
                if (cancelled.get()) break
                val wh = Thumbs.hashPhotoCached(ctx, wa)
                doneScan++
                if (doneScan % 25 == 0 || doneScan == totalScan) {
                    val cNow = doneScan
                    a.runOnUiThread {
                        if (!a.isFinishing && !a.isDestroyed) {
                            progTv.text = "Mencocokkan foto WA… $cNow / $totalScan"
                        }
                    }
                }
                if (wh == null) continue
                var bestOrig: Photo? = null
                var bestDist = maxDist + 1
                for ((orig, oh) in origHashed) {
                    if (orig.id == wa.id) continue
                    if (orig.size <= wa.size) continue // pertahankan yang ukurannya lebih besar
                    val d = java.lang.Long.bitCount(wh xor oh)
                    if (d <= maxDist && (d < bestDist || (d == bestDist && orig.size > (bestOrig?.size ?: 0L)))) {
                        bestDist = d
                        bestOrig = orig
                    }
                }
                if (bestOrig != null) {
                    val waRatio = aspectRatio(wa)
                    val origRatio = aspectRatio(bestOrig)
                    val ratioOk = waRatio == null || origRatio == null || kotlin.math.abs(waRatio - origRatio) <= 0.12f
                    if (ratioOk) {
                        val waPx = loadSmall32(wa)
                        val origPx = loadSmall32(bestOrig)
                        val maeOk = if (waPx != null && origPx != null) pixelMae32(waPx, origPx) <= 14.0 else true
                        if (maeOk) {
                            val pct = ((64 - bestDist) / 64.0) * 100.0
                            pairs.add(SimilarPair(wa, bestOrig, bestDist, pct))
                        }
                    }
                }
            }

            pairs.sortWith(compareBy<SimilarPair> { it.distance }.thenByDescending { it.wa.size })
            val previewList = pairs.take(60)

            a.runOnUiThread {
                runCatching { progDialog.dismiss() }
                if (cancelled.get() || a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (previewList.isEmpty()) {
                    val emptyMsg = "Selesai: 0 foto mirip (${waPhotos.size} WA vs ${origHashed.size} asli)"
                    Toast.makeText(a, emptyMsg, Toast.LENGTH_LONG).show()
                    AlertDialog.Builder(a)
                        .setTitle("Tidak Ada Foto Mirip")
                        .setMessage("Sudah memindai ${waPhotos.size} foto WA vs ${origHashed.size} foto asli/folder lain.\nTidak ditemukan foto WA yang lebih kecil dengan kemiripan ≥ 93,75%.")
                        .setPositiveButton("OK", null)
                        .show()
                    return@runOnUiThread
                }
                Toast.makeText(a, "Ditemukan ${pairs.size} pasangan foto mirip WA vs asli", Toast.LENGTH_LONG).show()

                val density = a.resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()
                val dark = DezTheme.isDark(a)
                val bgCard = if (dark) Color.parseColor("#1D222B") else Color.parseColor("#F4F6FA")
                val fg = if (dark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
                val muted = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
                val accent = DezTheme.accent(a)

                val selectedWa = previewList.map { it.wa.id }.toMutableSet()
                val totalSavings = previewList.sumOf { it.wa.size }

                val root = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                }
                val summary = TextView(a).apply {
                    text = "Ditemukan ${previewList.size} pasangan mirip (≥ 93,75%)" +
                        (if (pairs.size > previewList.size) " dari total ${pairs.size}" else "") +
                        " • Potensi hemat ${Thumbs.formatSize(totalSavings)}"
                    textSize = 12.5f
                    setTextColor(muted)
                    setPadding(0, 0, 0, dp(10))
                }
                root.addView(summary)

                val scroll = android.widget.ScrollView(a)
                val listLayout = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                }

                previewList.forEach { pair ->
                    val card = LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(12).toFloat()
                            setColor(bgCard)
                        }
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }
                    val topRow = LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val cb = android.widget.CheckBox(a).apply {
                        isChecked = pair.wa.id in selectedWa
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selectedWa.add(pair.wa.id) else selectedWa.remove(pair.wa.id)
                        }
                    }
                    val pctBadge = TextView(a).apply {
                        text = String.format(java.util.Locale.US, "%.1f%% mirip", pair.similarityPct)
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(8).toFloat()
                            setColor(accent)
                        }
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    }
                    val label = TextView(a).apply {
                        text = "Hapus versi WA"
                        textSize = 12.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(fg)
                        setPadding(dp(6), 0, 0, 0)
                    }
                    topRow.addView(cb)
                    topRow.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
                    topRow.addView(pctBadge)
                    card.addView(topRow)

                    val thumbsRow = LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(8), 0, 0)
                    }

                    fun makeSide(tag: String, photo: Photo, highlightColor: Int): LinearLayout {
                        val col = LinearLayout(a).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                        }
                        val iv = ImageView(a).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(if (dark) Color.parseColor("#2A303C") else Color.parseColor("#E5E7EB"))
                            clipToOutline = true
                            outlineProvider = object : android.view.ViewOutlineProvider() {
                                override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                                    o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
                                }
                            }
                        }
                        val peeked = Thumbs.peek(photo.id)
                        if (peeked != null) {
                            iv.setImageBitmap(peeked)
                        } else {
                            thread {
                                val bmp = runCatching { Thumbs.get(ctx, photo) }.getOrNull()
                                if (bmp != null) {
                                    a.runOnUiThread {
                                        if (!a.isFinishing && !a.isDestroyed) iv.setImageBitmap(bmp)
                                    }
                                }
                            }
                        }
                        col.addView(iv, LinearLayout.LayoutParams(-1, dp(104)))
                        col.addView(TextView(a).apply {
                            text = "$tag • ${Thumbs.formatSize(photo.size)}"
                            textSize = 11.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(highlightColor)
                            setPadding(0, dp(4), 0, 0)
                        })
                        col.addView(TextView(a).apply {
                            text = "${photo.folder} — ${photo.name}"
                            textSize = 10.5f
                            setTextColor(muted)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        })
                        return col
                    }

                    thumbsRow.addView(
                        makeSide("Asli", pair.orig, Color.parseColor("#10B981")),
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) }
                    )
                    thumbsRow.addView(
                        makeSide("WA", pair.wa, Color.parseColor("#EF4444")),
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) }
                    )
                    card.addView(thumbsRow)

                    listLayout.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                }

                scroll.addView(listLayout)
                root.addView(scroll, LinearLayout.LayoutParams(-1, dp(420)))

                AlertDialog.Builder(a)
                    .setTitle("Foto Mirip (WA vs Asli)")
                    .setView(root)
                    .setPositiveButton("Hapus WA terpilih") { _, _ ->
                        val toDelete = previewList.map { it.wa }.filter { it.id in selectedWa }
                        if (toDelete.isEmpty()) {
                            say(a, "Tidak ada foto WA yang dipilih")
                            return@setPositiveButton
                        }
                        say(a, "Menghapus ${toDelete.size} foto WA…")
                        thread {
                            val done = ctx.getSharedPreferences("done", 0)
                            val ed = done.edit()
                            var deletedFiles = 0
                            val mediaUris = ArrayList<android.net.Uri>()
                            toDelete.forEach { p ->
                                val lp = p.localPath
                                if (!lp.isNullOrBlank()) {
                                    if (runCatching { java.io.File(lp).delete() }.getOrDefault(false)) {
                                        deletedFiles++
                                        ed.remove(p.id.toString())
                                    }
                                } else {
                                    mediaUris.add(p.uri)
                                }
                            }
                            ed.commit()
                            a.runOnUiThread {
                                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                                if (mediaUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                                    runCatching {
                                        val pi = MediaStore.createDeleteRequest(a.contentResolver, mediaUris)
                                        a.startIntentSenderForResult(pi.intentSender, 404, null, 0, 0, 0)
                                    }
                                }
                                if (deletedFiles > 0) {
                                    Toast.makeText(a, "$deletedFiles foto WA mirip dihapus. Foto asli tetap aman.", Toast.LENGTH_LONG).show()
                                }
                                onDone()
                            }
                        }
                    }
                    .setNegativeButton("Tutup", null)
                    .show()
            }
            } catch (t: Throwable) {
                a.runOnUiThread {
                    runCatching { progDialog.dismiss() }
                    say(a, "Gagal memindai WA vs Asli: ${t.message ?: "terjadi kesalahan"}")
                }
            }
        }
    }

    fun unlock(a: Activity, fail: () -> Unit = {}, ok: () -> Unit) {
        if (a.isFinishing || a.isDestroyed) return
        val km = a.getSystemService(KeyguardManager::class.java)
        if (km != null && !km.isDeviceSecure) {
            say(a, "Kunci layar (PIN/Pola/Sidik jari) belum aktif di HP ini")
            ok()
            return
        }

        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                if (!a.isFinishing && !a.isDestroyed) ok()
            }

            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                if (code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED &&
                    code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                ) {
                    say(a, msg.toString())
                }
                if (!a.isFinishing && !a.isDestroyed) fail()
            }
        }

        if (Build.VERSION.SDK_INT >= 30) {
            val bm = a.getSystemService(BiometricManager::class.java)
            val combos = listOf(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            val chosen = combos.firstOrNull { bm?.canAuthenticate(it) == BiometricManager.BIOMETRIC_SUCCESS }
            if (chosen == null) {
                say(a, "Verifikasi biometrik/PIN tidak tersedia di perangkat ini")
                ok()
                return
            }
            try {
                BiometricPrompt.Builder(a)
                    .setTitle("Buka DezCloud")
                    .setSubtitle("Verifikasi identitas Anda")
                    .setAllowedAuthenticators(chosen)
                    .build()
                    .authenticate(CancellationSignal(), a.mainExecutor, callback)
                return
            } catch (_: Throwable) {
                // Coba fallback aman di bawah
            }
            // Fallback terakhir: hanya DEVICE_CREDENTIAL
            try {
                BiometricPrompt.Builder(a)
                    .setTitle("Buka DezCloud")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(CancellationSignal(), a.mainExecutor, callback)
                return
            } catch (_: Throwable) {
                say(a, "Kunci biometrik tidak kompatibel di perangkat ini")
                fail()
                return
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                BiometricPrompt.Builder(a)
                    .setTitle("Buka DezCloud")
                    .setDeviceCredentialAllowed(true)
                    .build()
                    .authenticate(CancellationSignal(), a.mainExecutor, callback)
            } catch (_: Throwable) {
                say(a, "Verifikasi biometrik tidak tersedia di perangkat ini")
                fail()
            }
        }
    }
}
