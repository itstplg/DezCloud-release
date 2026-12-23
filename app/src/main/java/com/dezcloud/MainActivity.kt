package com.dezcloud

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.animation.ValueAnimator
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.app.NotificationManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private enum class Tab { PHOTOS, CLOUD, ALBUMS }
    private enum class QuickFilter { ALL, UNSYNCED, LOCAL_ONLY, CLOUD_ONLY }

    private data class AlbumCard(
        val title: String,
        val subtitle: String,
        val count: Int,
        val cover: Photo?,
        val isCustomAlbum: Boolean,
        val folderKey: String? = null,
        val albumKey: String? = null
    )

    private var currentTab = Tab.PHOTOS
    private var quickFilter = QuickFilter.ALL
    private var groupCloudByFolder = false
    private var sortBySize = false
    private var locationFilterLabel: String? = null
    private var locationFilterIds: Set<Long>? = null
    private var all = listOf<Photo>()
    private var doneIds = emptySet<String>()
    private var doneMetaKeys = emptySet<String>()
    private var rows = listOf<Any>() // String = header tanggal, Photo = foto
    private var rowIndexById = emptyMap<Long, Int>()
    private var isFastScrolling = false
    private val payloadUploadProgress = "UPLOAD_PROGRESS"
    private var albumCards = listOf<Any>() // String = section header, AlbumCard = kartu album/folder

    private var folder: String? = null
    private var album: String? = null
    private var period: String? = null
    private var similar: Set<Long>? = null
    private var selectionMode = false
    private val selected = linkedSetOf<Long>()
    private var unlockedAt = 0L
    private var isUnlocking = false

    private val pool = Executors.newFixedThreadPool(2)
    private val localThumbPool = Executors.newFixedThreadPool(4)
    private val cloudThumbPool = Executors.newFixedThreadPool(2)

    // UI references
    private lateinit var normalTopBar: LinearLayout
    private lateinit var selTopBar: LinearLayout
    private lateinit var selTitle: TextView
    private lateinit var selSub: TextView
    private lateinit var selAllBtn: TextView
    private lateinit var topTitle: TextView
    private lateinit var searchWrap: LinearLayout
    private lateinit var search: EditText
    private lateinit var banner: LinearLayout
    private lateinit var bannerIcon: ImageView
    private lateinit var bannerText: TextView
    private lateinit var bannerAction: TextView
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var chips: LinearLayout
    private lateinit var photoGrid: RecyclerView
    private lateinit var albumGrid: RecyclerView
    private var isInitialLoading = true
    private var isReloading = false
    private var reloadQueued = false
    private var skeletonAnim: ValueAnimator? = null
    private lateinit var skeletonView: LinearLayout
    private lateinit var emptyContainer: LinearLayout
    private lateinit var emptyIcon: ImageView
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var emptyBtn: TextView
    private lateinit var cloudSummaryCard: LinearLayout
    private lateinit var csSavePill: TextView
    private lateinit var csSegSynced: View
    private lateinit var csSegCloudOnly: View
    private lateinit var csSegPending: View
    private lateinit var csLegend: TextView
    private lateinit var scrollDatePill: TextView
    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastSyncState = "idle"
    private var uploadingId = -1L
    private var uploadingPct = -1
    private var lastSyncDone = -1
    private val hideDateBubble = Runnable {
        if (::scrollDatePill.isInitialized) {
            scrollDatePill.animate().alpha(0f).setDuration(250).withEndAction {
                scrollDatePill.visibility = View.GONE
            }.start()
        }
    }
    private var syncReceiverRegistered = false
    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isFinishing || isDestroyed) return
            val state = intent.getStringExtra("state").orEmpty()
            val curId = if (state == "running") intent.getLongExtra("currentId", -1L) else -1L
            val uploadedId = intent.getLongExtra("uploadedId", -1L)
            val pct = if (state == "running") intent.getIntExtra("progressPct", -1) else -1
            val prevId = uploadingId
            uploadingId = curId
            uploadingPct = pct
            val refreshIds = mutableSetOf<Long>()
            if (prevId != -1L) refreshIds.add(prevId)
            if (curId != -1L) refreshIds.add(curId)
            if (uploadedId != -1L) {
                doneIds = doneIds + uploadedId.toString()
                val upPhoto = all.firstOrNull { it.id == uploadedId }
                if (upPhoto != null && upPhoto.size > 0L) {
                    doneMetaKeys = doneMetaKeys + "${upPhoto.name}|${upPhoto.size}".lowercase()
                }
                refreshIds.add(uploadedId)
            }
            if (state != "running") {
                val synced = applicationContext.getSharedPreferences("done", 0).all.keys.toSet()
                (synced - doneIds).mapNotNull { it.toLongOrNull() }.forEach { refreshIds.add(it) }
                doneIds = synced
                pool.execute {
                    val m = runCatching { computeDoneMetaKeys() }.getOrNull() ?: return@execute
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) doneMetaKeys = m
                    }
                }
            }
            val onlyProgress = uploadedId == -1L && state == "running" && curId == prevId
            refreshIds.forEach { tid ->
                val idx = rowIndexById[tid] ?: return@forEach
                if (idx in rows.indices) {
                    if (onlyProgress && tid == curId) {
                        photoAdapter.notifyItemChanged(idx, payloadUploadProgress)
                    } else {
                        photoAdapter.notifyItemChanged(idx)
                    }
                }
            }
            lastSyncState = state
            updateBanner()
            if (selectionMode) updateSelectionUi()
        }
    }

    private val syncPoll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val cfg = getSharedPreferences("cfg", 0)
            val state = cfg.getString("syncState", "idle").orEmpty()
            val curId = if (state == "running") cfg.getLong("syncCurrentId", -1L) else -1L
            val curPct = if (state == "running") cfg.getInt("syncProgressPct", -1) else -1
            val curDone = cfg.getInt("syncDone", 0)
            val prevId = uploadingId
            val prevPct = uploadingPct
            val prevDone = lastSyncDone
            val prevState = lastSyncState
            val prevDoneSnapshot = doneIds
            pool.execute {
                val synced = runCatching {
                    applicationContext.getSharedPreferences("done", 0).all.keys.toSet()
                }.getOrDefault(prevDoneSnapshot)
                val newlyDone = synced - prevDoneSnapshot
                val needMeta = newlyDone.isNotEmpty() || (prevState == "running" && state != "running")
                val metaKeys = if (needMeta) runCatching { computeDoneMetaKeys() }.getOrNull() else null
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val changed = newlyDone.isNotEmpty() || synced.size != prevDoneSnapshot.size ||
                        curId != prevId || curPct != prevPct || curDone != prevDone ||
                        (prevState == "running" && state != "running")
                    if (changed) {
                        uploadingId = curId
                        uploadingPct = curPct
                        lastSyncDone = curDone
                        doneIds = synced
                        if (metaKeys != null) doneMetaKeys = metaKeys
                        val onlyProgress = newlyDone.isEmpty() && state == "running" && curId == prevId
                        val toRefresh = mutableSetOf<Long>()
                        if (prevId != -1L) toRefresh.add(prevId)
                        if (curId != -1L) toRefresh.add(curId)
                        newlyDone.mapNotNull { it.toLongOrNull() }.forEach { toRefresh.add(it) }
                        toRefresh.forEach { tid ->
                            val idx = rowIndexById[tid] ?: return@forEach
                            if (idx in rows.indices) {
                                if (onlyProgress && tid == curId) {
                                    photoAdapter.notifyItemChanged(idx, payloadUploadProgress)
                                } else {
                                    photoAdapter.notifyItemChanged(idx)
                                }
                            }
                        }
                        if (selectionMode) updateSelectionUi()
                    }
                    updateBanner()
                    lastSyncState = state
                }
            }
            uiHandler.postDelayed(this, if (state == "running") 3000L else 5000L)
        }
    }
    private lateinit var normalBottomNav: LinearLayout
    private lateinit var selBottomBar: LinearLayout
    private lateinit var selSyncLabel: TextView
    private lateinit var navTabs: List<Triple<Tab, LinearLayout, Pair<View, Pair<ImageView, TextView>>>>

    // Theme colors (Material You di Android 12+, fallback biru-oranye DezCloud di Android 10–11)
    private val dark get() = DezTheme.isDark(this)
    private val bg get() = DezTheme.bg(this)
    private val surface get() = DezTheme.surface(this)
    private val navBg get() = DezTheme.navBg(this)
    private val fg get() = DezTheme.fg(this)
    private val subFg get() = DezTheme.subFg(this)
    private val soft get() = DezTheme.soft(this)
    private val divider get() = DezTheme.divider(this)
    private val blue get() = DezTheme.accent(this)
    private val blueLight get() = DezTheme.accentContainer(this)
    private val blueText get() = DezTheme.onAccentContainer(this)
    private val greenSoft get() = if (dark) Color.rgb(23, 52, 36) else Color.rgb(230, 244, 234)
    private val greenText get() = if (dark) Color.rgb(129, 201, 149) else Color.rgb(19, 115, 51)
    private val amberSoft get() = if (dark) Color.rgb(58, 43, 18) else Color.rgb(254, 243, 224)
    private val amberText get() = if (dark) Color.rgb(255, 193, 94) else Color.rgb(183, 99, 0)
    private val redSoft get() = if (dark) Color.rgb(66, 26, 26) else Color.rgb(252, 232, 230)
    private val redText get() = if (dark) Color.rgb(242, 139, 130) else Color.rgb(197, 34, 31)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun roundRect(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != 0 && strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
    }

    private fun isSynced(p: Photo): Boolean {
        if (p.id.toString() in doneIds) return true
        if (p.size > 0L && "${p.name}|${p.size}".lowercase() in doneMetaKeys) return true
        return false
    }

    private fun computeDoneMetaKeys(): Set<String> {
        val prefs = applicationContext.getSharedPreferences("done", 0)
        val keys = mutableSetOf<String>()
        for (v in prefs.all.values) {
            if (v is String && v.startsWith("{")) {
                runCatching {
                    val obj = org.json.JSONObject(v)
                    val n = obj.optString("name").trim()
                    val s = obj.optLong("size", 0L)
                    if (n.isNotEmpty() && s > 0L) keys.add("$n|$s".lowercase())
                }
            }
        }
        return keys
    }

    private fun formatDateHeader(isoDate: String): String {
        if (isoDate.length < 10) return isoDate
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)
        val calY = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val yesterday = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(calY.time)
        if (isoDate == today) return "Hari ini"
        if (isoDate == yesterday) return "Kemarin"
        return runCatching {
            val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDate) ?: return isoDate
            SimpleDateFormat("EEEE, d MMM yyyy", Locale("id", "ID")).format(d)
        }.getOrDefault(isoDate)
    }

    private fun currentVisiblePhotos(): List<Photo> = rows.filterIsInstance<Photo>()

    private fun enterSelection(initialId: Long? = null) {
        selectionMode = true
        if (initialId != null) selected.add(initialId)
        updateSelectionUi()
        photoAdapter.notifyDataSetChanged()
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        updateSelectionUi()
        photoAdapter.notifyDataSetChanged()
    }

    private fun toggleSelect(id: Long) {
        if (!selectionMode) selectionMode = true
        if (!selected.remove(id)) selected.add(id)
        if (selected.isEmpty()) selectionMode = false
        updateSelectionUi()
        photoAdapter.notifyDataSetChanged()
    }

    private fun updateSelectionUi() {
        if (selectionMode) {
            normalTopBar.visibility = View.GONE
            selTopBar.visibility = View.VISIBLE
            normalBottomNav.visibility = View.GONE
            selBottomBar.visibility = View.VISIBLE

            val picked = all.filter { it.id in selected }
            val unsyncedCount = picked.count { !isSynced(it) && it.local }
            val pickedBytes = picked.sumOf { it.size.coerceAtLeast(0L) }
            selTitle.text = "${picked.size} dipilih • ${Thumbs.formatSize(pickedBytes)}"
            selSub.text = if (unsyncedCount > 0) "$unsyncedCount belum di-backup" else "Semua sudah di Telegram"
            selSyncLabel.text = if (unsyncedCount > 0) "Sinkron ($unsyncedCount)" else "Sinkron"
            val visible = currentVisiblePhotos()
            selAllBtn.text = if (visible.isNotEmpty() && visible.all { it.id in selected }) "Batal semua" else "Pilih semua"
        } else {
            normalTopBar.visibility = View.VISIBLE
            selTopBar.visibility = View.GONE
            normalBottomNav.visibility = View.VISIBLE
            selBottomBar.visibility = View.GONE
        }
    }

    private val photoAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder> = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(i: Int) = if (rows.getOrNull(i) is String) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = if (type == 0) {
                LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(14), dp(14), dp(6))
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    addView(TextView(context).apply {
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(fg)
                        setSingleLine(true)
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
                    addView(TextView(context).apply {
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(blue)
                        setSingleLine(true)
                        background = roundRect(if (dark) Color.rgb(34, 42, 56) else Color.rgb(232, 240, 254), 12)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                    }, LinearLayout.LayoutParams(-2, -2))
                }
            } else {
                val cellSize = if (parent.width > 0) parent.width / 3 else resources.displayMetrics.widthPixels / 3
                FrameLayout(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, cellSize)
                    setPadding(dp(1), dp(1), dp(1), dp(1))
                    // 0: thumbnail image
                    addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
                    // 1: selection border overlay
                    addView(View(context), -1, -1)
                    // 2: dual colored status badges (bottom-right): [Galeri Oranye] [Awan Biru]
                    addView(
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(ImageView(context).apply {
                                setImageResource(R.drawable.ic_badge_local)
                            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(2) })
                            addView(ImageView(context).apply {
                                setImageResource(R.drawable.ic_badge_synced)
                            }, LinearLayout.LayoutParams(dp(20), dp(20)))
                        },
                        FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                            setMargins(0, 0, dp(4), dp(4))
                        }
                    )
                    // 3: selection check circle (top-left)
                    addView(
                        ImageView(context).apply {
                            setImageResource(R.drawable.ic_check_circle)
                        },
                        FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START).apply {
                            setMargins(dp(5), dp(5), 0, 0)
                        }
                    )
                    // 4: animated upload overlay (dim + rotating spinner + live percentage)
                    addView(
                        FrameLayout(context).apply {
                            setBackgroundColor(Color.argb(145, 10, 20, 40))
                            visibility = View.GONE
                            addView(
                                LinearLayout(context).apply {
                                    orientation = LinearLayout.VERTICAL
                                    gravity = Gravity.CENTER
                                    addView(
                                        ProgressBar(context).apply {
                                            isIndeterminate = true
                                            indeterminateTintList = ColorStateList.valueOf(Color.rgb(66, 165, 245))
                                        },
                                        LinearLayout.LayoutParams(dp(30), dp(30))
                                    )
                                    addView(
                                        TextView(context).apply {
                                            textSize = 11f
                                            setTypeface(null, Typeface.BOLD)
                                            setTextColor(Color.WHITE)
                                            gravity = Gravity.CENTER
                                            setPadding(0, dp(3), 0, 0)
                                        },
                                        LinearLayout.LayoutParams(-2, -2)
                                    )
                                },
                                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
                            )
                        },
                        FrameLayout.LayoutParams(-1, -1)
                    )
                }
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == payloadUploadProgress }) {
                val p = rows.getOrNull(i) as? Photo ?: return
                val box = h.itemView as FrameLayout
                val uploadOverlay = box.getChildAt(4) as FrameLayout
                val isUploadingThis = p.id == uploadingId && p.local
                uploadOverlay.visibility = if (isUploadingThis) View.VISIBLE else View.GONE
                if (isUploadingThis) {
                    val inner = uploadOverlay.getChildAt(0) as LinearLayout
                    val pctTv = inner.getChildAt(1) as TextView
                    pctTv.text = if (uploadingPct in 0..100) "$uploadingPct%" else "..."
                }
                return
            }
            onBindViewHolder(h, i)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val row = rows.getOrNull(i) ?: return
            if (row is String) {
                val hdr = h.itemView as LinearLayout
                val titleTv = hdr.getChildAt(0) as TextView
                val pickBtn = hdr.getChildAt(1) as TextView
                titleTv.text = row
                val sectionIds = ArrayList<Long>()
                var k = i + 1
                while (k < rows.size) {
                    val item = rows[k]
                    if (item is Photo) sectionIds.add(item.id) else break
                    k++
                }
                val allPicked = sectionIds.isNotEmpty() && sectionIds.all { it in selected }
                pickBtn.text = if (allPicked) "Batal" else "Pilih"
                pickBtn.visibility = if (sectionIds.isNotEmpty()) View.VISIBLE else View.GONE
                pickBtn.setOnClickListener {
                    DezTheme.hapticTick(pickBtn)
                    if (!selectionMode) selectionMode = true
                    if (allPicked) {
                        selected.removeAll(sectionIds.toSet())
                        if (selected.isEmpty()) selectionMode = false
                    } else {
                        selected.addAll(sectionIds)
                    }
                    updateSelectionUi()
                    notifyDataSetChanged()
                }
                return
            }
            val p = row as Photo
            val box = h.itemView as FrameLayout
            val img = box.getChildAt(0) as ImageView
            val border = box.getChildAt(1)
            val badgeRow = box.getChildAt(2) as LinearLayout
            val localBadge = badgeRow.getChildAt(0) as ImageView
            val cloudBadge = badgeRow.getChildAt(1) as ImageView
            val check = box.getChildAt(3) as ImageView
            val uploadOverlay = box.getChildAt(4) as FrameLayout
            val isUploadingThis = p.id == uploadingId && p.local
            uploadOverlay.visibility = if (isUploadingThis) View.VISIBLE else View.GONE
            if (isUploadingThis) {
                val inner = uploadOverlay.getChildAt(0) as LinearLayout
                val pctTv = inner.getChildAt(1) as TextView
                pctTv.text = if (uploadingPct in 0..100) "$uploadingPct%" else "..."
            }

            img.tag = p.id
            val cachedBmp = Thumbs.peek(p.id)
            if (cachedBmp != null) {
                img.setImageBitmap(cachedBmp)
            } else {
                img.setImageDrawable(null)
                img.setBackgroundColor(if (dark) Color.rgb(36, 38, 44) else Color.rgb(232, 234, 237))
                if (!isFastScrolling) {
                    val exec = if (p.local) localThumbPool else cloudThumbPool
                    exec.execute {
                        val bmp = Thumbs.get(applicationContext, p)
                        img.post { if (img.tag == p.id && bmp != null) img.setImageBitmap(bmp) }
                    }
                }
            }

            val synced = isSynced(p)
            localBadge.visibility = if (p.local) View.VISIBLE else View.GONE
            cloudBadge.visibility = if (synced) View.VISIBLE else View.GONE

            val isPicked = p.id in selected
            if (isPicked) {
                img.alpha = 0.7f
                border.background = roundRect(Color.TRANSPARENT, 6, blue, 3)
                check.visibility = View.VISIBLE
            } else {
                img.alpha = 1f
                border.background = if (selectionMode) roundRect(Color.argb(30, 0, 0, 0), 0, Color.argb(90, 255, 255, 255), 1) else null
                check.visibility = View.GONE
            }

            box.setOnClickListener {
                if (selectionMode) {
                    DezTheme.hapticTick(box)
                    toggleSelect(p.id)
                } else {
                    val photos = currentVisiblePhotos()
                    val pos = photos.indexOf(p)
                    if (pos >= 0) {
                        Preview.show(
                            this@MainActivity,
                            photos,
                            pos,
                            doneIds,
                            onRequestBackup = { target -> scheduleManualBackup(listOf(target)) },
                            onRestored = { reload() },
                            doneMetaKeys = doneMetaKeys
                        )
                    }
                }
            }
            box.setOnLongClickListener {
                DezTheme.hapticLong(box)
                toggleSelect(p.id)
                true
            }
        }
    }

    private val albumAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = albumCards.size
        override fun getItemViewType(i: Int) = if (albumCards.getOrNull(i) is String) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = if (type == 0) {
                TextView(parent.context).apply {
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(blueText)
                    setPadding(dp(16), dp(18), dp(16), dp(8))
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                }
            } else {
                LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(12))
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    val coverFrame = FrameLayout(context).apply {
                        val h = ((resources.displayMetrics.widthPixels - dp(48)) / 2 * 0.85f).toInt()
                        layoutParams = LinearLayout.LayoutParams(-1, h)
                        background = roundRect(soft, 14)
                        clipToOutline = true
                        addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
                    }
                    addView(coverFrame)
                    addView(TextView(context).apply {
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(fg)
                        setSingleLine(true)
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(2), dp(6), dp(2), 0)
                    })
                    addView(TextView(context).apply {
                        textSize = 12f
                        setTextColor(subFg)
                        setSingleLine(true)
                        setPadding(dp(2), dp(1), dp(2), 0)
                    })
                }
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val item = albumCards.getOrNull(i) ?: return
            if (item is String) {
                (h.itemView as TextView).text = item
                return
            }
            val card = item as AlbumCard
            val root = h.itemView as LinearLayout
            val coverFrame = root.getChildAt(0) as FrameLayout
            val img = coverFrame.getChildAt(0) as ImageView
            val title = root.getChildAt(1) as TextView
            val sub = root.getChildAt(2) as TextView

            title.text = card.title
            sub.text = card.subtitle
            img.tag = card.cover?.id
            val cover = card.cover
            val cachedCover = if (cover != null) Thumbs.peek(cover.id) else null
            if (cachedCover != null) {
                img.setImageBitmap(cachedCover)
            } else {
                img.setImageDrawable(null)
                img.setBackgroundColor(soft)
                cover?.let { p ->
                    val exec = if (p.local) localThumbPool else cloudThumbPool
                    exec.execute {
                        val bmp = Thumbs.get(applicationContext, p)
                        img.post { if (img.tag == p.id && bmp != null) img.setImageBitmap(bmp) }
                    }
                }
            }

            root.setOnClickListener {
                folder = card.folderKey
                album = card.albumKey
                quickFilter = QuickFilter.ALL
                similar = null
                switchTab(Tab.PHOTOS)
            }
            root.setOnLongClickListener {
                if (card.isCustomAlbum && card.albumKey != null && card.albumKey != Albums.FAV) {
                    Albums.delete(this@MainActivity, card.albumKey) {
                        album = null
                        rebuildViews()
                    }
                    true
                } else false
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        actionBar?.hide()
        window.statusBarColor = bg
        window.navigationBarColor = navBg
        if (!dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        // === TOP BAR (NORMAL) ===
        normalTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(10), dp(6))
        }
        val brandIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_badge_synced)
        }
        topTitle = TextView(this).apply {
            text = "DezCloud"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            setPadding(dp(8), 0, 0, 0)
        }
        fun topIconBtn(iconRes: Int, tint: Int, desc: String, onClick: () -> Unit): ImageView = ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(tint)
            contentDescription = desc
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = roundRect(soft, 20)
            setOnClickListener { DezTheme.hapticTick(this); onClick() }
        }
        normalTopBar.addView(brandIcon, LinearLayout.LayoutParams(dp(28), dp(28)))
        normalTopBar.addView(topTitle, LinearLayout.LayoutParams(0, -2, 1f))
        normalTopBar.addView(
            topIconBtn(R.drawable.ic_image_search, fg, "Cari gambar mirip") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 2)
            },
            LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(8) }
        )
        normalTopBar.addView(
            topIconBtn(R.drawable.ic_select, fg, "Pilih foto") { enterSelection() },
            LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(8) }
        )
        normalTopBar.addView(
            topIconBtn(R.drawable.ic_backup_up, Color.WHITE, "Sinkron sekarang") {
                syncNow()
                Toast.makeText(this, "Sinkronisasi dimulai...", Toast.LENGTH_SHORT).show()
            }.apply { background = roundRect(blue, 20) },
            LinearLayout.LayoutParams(dp(38), dp(38))
        )
        root.addView(normalTopBar)

        // === TOP BAR (SELECTION MODE) ===
        selTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(blueLight)
            setPadding(dp(10), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        val cancelSelIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(blueText)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { exitSelection() }
        }
        val selTextBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, dp(8), 0)
        }
        selTitle = TextView(this).apply {
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(blueText)
        }
        selSub = TextView(this).apply {
            textSize = 12f
            setTextColor(fg)
        }
        selTextBox.addView(selTitle)
        selTextBox.addView(selSub)
        selAllBtn = TextView(this).apply {
            text = "Pilih semua"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(blueText)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundRect(bg, 16)
            setOnClickListener {
                val visible = currentVisiblePhotos()
                if (visible.isNotEmpty() && visible.all { it.id in selected }) {
                    visible.forEach { selected.remove(it.id) }
                } else {
                    visible.forEach { selected.add(it.id) }
                }
                updateSelectionUi()
                photoAdapter.notifyDataSetChanged()
            }
        }
        selTopBar.addView(cancelSelIcon, LinearLayout.LayoutParams(dp(40), dp(40)))
        selTopBar.addView(selTextBox, LinearLayout.LayoutParams(0, -2, 1f))
        selTopBar.addView(selAllBtn, LinearLayout.LayoutParams(-2, -2))
        root.addView(selTopBar)

        // === SEARCH BAR ===
        searchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(soft, 24)
            setPadding(dp(14), dp(2), dp(14), dp(2))
        }
        searchWrap.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = ColorStateList.valueOf(subFg)
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
        search = EditText(this).apply {
            hint = "Cari nama file, folder, atau tanggal..."
            setSingleLine()
            background = null
            textSize = 14f
            setTextColor(fg)
            setHintTextColor(subFg)
            setPadding(0, dp(10), 0, dp(10))
        }
        search.setOnEditorActionListener { v, _, _ ->
            val term = v.text?.toString().orEmpty().trim()
            if (term.length >= 2) SmartExplore.addHistory(this@MainActivity, term)
            false
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        searchWrap.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(searchWrap, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), dp(4), dp(14), dp(6))
        })

        // === BACKUP STATUS BANNER ===
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(amberSoft, 14)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        bannerIcon = ImageView(this)
        bannerText = TextView(this).apply {
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(8), 0, dp(8), 0)
        }
        bannerAction = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundRect(blue, 14)
            setTextColor(Color.WHITE)
            setOnClickListener {
                syncNow()
                Toast.makeText(this@MainActivity, "Sinkronisasi dimulai", Toast.LENGTH_SHORT).show()
            }
        }
        banner.setOnClickListener {
            DezTheme.hapticTick(banner)
            QueueSheet.show(
                this,
                all,
                doneIds,
                onPauseOrResume = { isRunning ->
                    if (isRunning) pauseSync() else syncNow()
                },
                onClearQueue = {
                    getSharedPreferences("cfg", 0).edit()
                        .putBoolean("paused", true)
                        .putBoolean("manualOnly", false)
                        .putStringSet("manual", emptySet())
                        .putString("priority", "")
                        .putLong("syncCurrentId", -1L)
                        .putString("syncState", "idle")
                        .apply()
                    WorkManager.getInstance(this).cancelUniqueWork("now")
                    getSystemService(NotificationManager::class.java)?.cancel(1)
                    uploadingId = -1L
                    updateBanner()
                    Toast.makeText(this, "Antrean upload dikosongkan", Toast.LENGTH_SHORT).show()
                },
                onQueueChanged = { updateBanner() }
            )
        }
        banner.addView(bannerIcon, LinearLayout.LayoutParams(dp(22), dp(22)))
        banner.addView(bannerText, LinearLayout.LayoutParams(0, -2, 1f))
        banner.addView(bannerAction, LinearLayout.LayoutParams(-2, -2))
        root.addView(banner, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), dp(2), dp(14), dp(6))
        })

        // === CLOUD SUMMARY BAR (TAMPIL DI TAB CLOUD) ===
        cloudSummaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundRect(surface, 14, divider, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        val csTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        csTitleRow.addView(TextView(this).apply {
            text = "Ringkasan Cloud"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        csSavePill = TextView(this).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(blueText)
            background = roundRect(blueLight, 12)
            setPadding(dp(9), dp(3), dp(9), dp(3))
        }
        csTitleRow.addView(csSavePill)
        cloudSummaryCard.addView(csTitleRow)
        val csBarWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundRect(soft, 5)
            clipToOutline = true
        }
        csSegSynced = View(this).apply { setBackgroundColor(blue) }
        csSegCloudOnly = View(this).apply { setBackgroundColor(DezTheme.cloudOnlyColor(this@MainActivity)) }
        csSegPending = View(this).apply { setBackgroundColor(DezTheme.warm(this@MainActivity)) }
        csBarWrap.addView(csSegSynced, LinearLayout.LayoutParams(0, dp(8), 1f))
        csBarWrap.addView(csSegCloudOnly, LinearLayout.LayoutParams(0, dp(8), 0f))
        csBarWrap.addView(csSegPending, LinearLayout.LayoutParams(0, dp(8), 0f))
        cloudSummaryCard.addView(csBarWrap, LinearLayout.LayoutParams(-1, dp(8)).apply {
            topMargin = dp(8)
            bottomMargin = dp(7)
        })
        csLegend = TextView(this).apply {
            textSize = 11.5f
            setTextColor(subFg)
        }
        cloudSummaryCard.addView(csLegend)
        root.addView(cloudSummaryCard, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(14), 0, dp(14), dp(6))
        })

        // === FILTER CHIPS ===
        chips = LinearLayout(this).apply { setPadding(dp(8), dp(2), dp(8), dp(4)) }
        chipsScroll = HorizontalScrollView(this).apply {
            addView(chips)
            isHorizontalScrollBarEnabled = false
        }
        root.addView(chipsScroll)

        // === CONTENT STAGE ===
        val photoLm = GridLayoutManager(this, 3)
        photoLm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(i: Int) = if (rows.getOrNull(i) is String) 3 else 1
        }
        photoGrid = RecyclerView(this).apply {
            layoutManager = photoLm
            adapter = photoAdapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(12))
        }

        val albumLm = GridLayoutManager(this, 2)
        albumLm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(i: Int) = if (albumCards.getOrNull(i) is String) 2 else 1
        }
        albumGrid = RecyclerView(this).apply {
            layoutManager = albumLm
            adapter = albumAdapter
            visibility = View.GONE
            setPadding(dp(8), 0, dp(8), dp(12))
            clipToPadding = false
        }

        // Skeleton shimmer grid saat memuat pertama kali
        skeletonView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(8))
            visibility = View.VISIBLE
            val cellH = (resources.displayMetrics.widthPixels - dp(32)) / 3
            repeat(5) {
                if (it == 0) {
                    addView(View(context).apply {
                        background = roundRect(soft, 8)
                    }, LinearLayout.LayoutParams(dp(120), dp(16)).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(10))
                    })
                }
                val rowLine = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                repeat(3) {
                    rowLine.addView(View(context).apply {
                        background = roundRect(soft, 6)
                    }, LinearLayout.LayoutParams(0, cellH, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    })
                }
                addView(rowLine)
            }
        }
        skeletonAnim = ValueAnimator.ofFloat(0.40f, 0.92f).apply {
            duration = 850L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                skeletonView.alpha = anim.animatedValue as Float
            }
            start()
        }

        // Empty state informatif dengan ikon & tombol aksi
        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }
        emptyIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_badge_synced)
            alpha = 0.85f
        }
        emptyTitle = TextView(this).apply {
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(6))
        }
        emptySub = TextView(this).apply {
            textSize = 13.5f
            setTextColor(subFg)
            gravity = Gravity.CENTER
        }
        emptyBtn = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(DezTheme.onAccent(this@MainActivity))
            background = roundRect(blue, 20)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            visibility = View.GONE
        }
        emptyContainer.addView(emptyIcon, LinearLayout.LayoutParams(dp(56), dp(56)))
        emptyContainer.addView(emptyTitle)
        emptyContainer.addView(emptySub)
        emptyContainer.addView(emptyBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })

        scrollDatePill = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.62f).toInt()
            background = roundRect(Color.argb(215, 28, 30, 34), 18)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            elevation = dp(4).toFloat()
            visibility = View.GONE
            alpha = 0f
        }
        photoGrid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                    isFastScrolling = true
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    val wasFlinging = isFastScrolling
                    isFastScrolling = false
                    uiHandler.removeCallbacks(hideDateBubble)
                    uiHandler.postDelayed(hideDateBubble, 1100)
                    if (wasFlinging) {
                        val first = photoLm.findFirstVisibleItemPosition()
                        val last = photoLm.findLastVisibleItemPosition()
                        if (first != RecyclerView.NO_POSITION && last >= first) {
                            photoAdapter.notifyItemRangeChanged(first, last - first + 1)
                        }
                    }
                }
            }

            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0 || rows.isEmpty()) return
                val first = photoLm.findFirstVisibleItemPosition()
                if (first == RecyclerView.NO_POSITION) return
                var dateText: String? = null
                for (idx in first until minOf(rows.size, first + 10)) {
                    val item = rows[idx]
                    if (item is Photo) {
                        val iso = item.date.take(10)
                        dateText = runCatching {
                            val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso)
                            if (d != null) SimpleDateFormat("EEEE, d MMM yyyy", Locale("id", "ID")).format(d) else iso
                        }.getOrDefault(iso)
                        break
                    } else if (item is String) {
                        dateText = item
                        break
                    }
                }
                if (dateText != null && rv.computeVerticalScrollOffset() > dp(20)) {
                    val range = (rv.computeVerticalScrollRange() - rv.computeVerticalScrollExtent())
                    if (range > rv.height / 4) {
                        scrollDatePill.text = dateText
                        scrollDatePill.translationY = 0f
                        if (scrollDatePill.visibility != View.VISIBLE) {
                            scrollDatePill.visibility = View.VISIBLE
                            scrollDatePill.animate().alpha(1f).setDuration(120).start()
                        }
                        uiHandler.removeCallbacks(hideDateBubble)
                        uiHandler.postDelayed(hideDateBubble, 850)
                    }
                }
            }
        })

        val stage = FrameLayout(this).apply {
            addView(photoGrid, FrameLayout.LayoutParams(-1, -1))
            addView(albumGrid, FrameLayout.LayoutParams(-1, -1))
            addView(skeletonView, FrameLayout.LayoutParams(-1, -1))
            addView(emptyContainer, FrameLayout.LayoutParams(-1, -1))
            addView(scrollDatePill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = dp(46)
                rightMargin = dp(10)
            })
        }
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        // Divider hairline above bottom nav
        root.addView(View(this).apply { setBackgroundColor(divider) }, LinearLayout.LayoutParams(-1, dp(1)))

        // === BOTTOM NAVIGATION BAR (MATERIAL 3 STYLE) ===
        normalBottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(navBg)
            setPadding(dp(6), dp(8), dp(6), dp(10))
        }

        fun buildNavTab(tab: Tab?, iconRes: Int, label: String, onClick: () -> Unit): Triple<Tab?, LinearLayout, Pair<View, Pair<ImageView, TextView>>> {
            val pill = FrameLayout(this).apply {
                background = roundRect(Color.TRANSPARENT, 16)
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(subFg)
            }
            pill.addView(icon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            val tv = TextView(this).apply {
                text = label
                textSize = 11.5f
                setTextColor(subFg)
                gravity = Gravity.CENTER
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(pill, LinearLayout.LayoutParams(dp(56), dp(30)))
                addView(tv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
                setOnClickListener { onClick() }
            }
            normalBottomNav.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            return Triple(tab, col, pill to (icon to tv))
        }

        val tPhotos = buildNavTab(Tab.PHOTOS, R.drawable.ic_nav_photos, "Foto") { switchTab(Tab.PHOTOS) }
        val tCloud = buildNavTab(Tab.CLOUD, R.drawable.ic_nav_cloud, "Cloud") { switchTab(Tab.CLOUD) }
        val tAlbums = buildNavTab(Tab.ALBUMS, R.drawable.ic_nav_albums, "Album") { switchTab(Tab.ALBUMS) }
        buildNavTab(null, R.drawable.ic_nav_settings, "Setelan") {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        navTabs = listOf(
            Triple(Tab.PHOTOS, tPhotos.second, tPhotos.third),
            Triple(Tab.CLOUD, tCloud.second, tCloud.third),
            Triple(Tab.ALBUMS, tAlbums.second, tAlbums.third)
        )
        root.addView(normalBottomNav)

        // === SELECTION ACTION BAR (BOTTOM) ===
        selBottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(surface)
            setPadding(dp(8), dp(8), dp(8), dp(10))
            visibility = View.GONE
        }
        fun buildSelAction(iconRes: Int, label: String, accent: Boolean = false, onClick: () -> Unit): TextView {
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (accent) blueText else fg)
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, if (accent) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (accent) blueText else fg)
                gravity = Gravity.CENTER
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = if (accent) roundRect(blueLight, 14) else null
                addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
                addView(tv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
                setOnClickListener { onClick() }
            }
            selBottomBar.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            return tv
        }
        selSyncLabel = buildSelAction(R.drawable.ic_backup_up, "Sinkron", accent = true) {
            val picked = all.filter { it.id in selected }
            val unsynced = picked.filter { !isSynced(it) && it.local }
            if (unsynced.isEmpty()) {
                Toast.makeText(this, "Semua foto terpilih sudah tersinkron di Telegram", Toast.LENGTH_SHORT).show()
            } else {
                scheduleManualBackup(unsynced)
            }
            exitSelection()
        }
        buildSelAction(R.drawable.ic_nav_albums, "Album") {
            val picked = all.filter { it.id in selected }
            if (picked.isNotEmpty()) Albums.add(this, picked) { rebuildViews() }
            exitSelection()
        }
        buildSelAction(R.drawable.ic_share, "Bagikan") {
            val picked = all.filter { it.id in selected }
            if (picked.isNotEmpty()) Preview.share(this, picked)
            exitSelection()
        }
        buildSelAction(R.drawable.ic_nav_cloud, "Pulihkan") {
            val picked = all.filter { it.id in selected }
            if (picked.isNotEmpty()) Menu.restorePhotosToPhone(this, picked) { reload() }
            exitSelection()
        }
        buildSelAction(R.drawable.ic_badge_synced, "Hapus HP") {
            val picked = all.filter { it.id in selected }
            if (picked.isNotEmpty()) Menu.deleteSelectedVerified(this, picked) { reload() }
            exitSelection()
        }
        buildSelAction(R.drawable.ic_close, "Batal") { exitSelection() }
        root.addView(selBottomBar)

        setContentView(root)
        updateNavHighlight()

        pool.execute { Thumbs.autoClean(applicationContext); CleanReceiver.cleanOldApks(applicationContext, 3_600_000L) }
        Updater.check(this, false)

        val perms = buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
            add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        requestPermissions(perms.toTypedArray(), 1)
        reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        skeletonAnim?.cancel()
        pool.shutdownNow()
        localThumbPool.shutdownNow()
        cloudThumbPool.shutdownNow()
    }

    override fun onBackPressed() {
        when {
            selectionMode -> exitSelection()
            folder != null || album != null || similar != null || period != null || locationFilterIds != null -> {
                folder = null; album = null; similar = null; period = null; quickFilter = QuickFilter.ALL
                rebuildViews()
            }
            currentTab != Tab.PHOTOS -> switchTab(Tab.PHOTOS)
            else -> super.onBackPressed()
        }
    }

    private fun switchTab(tab: Tab) {
        DezTheme.hapticTick(normalBottomNav)
        if (selectionMode) exitSelection()
        currentTab = tab
        if (tab == Tab.CLOUD) {
            quickFilter = QuickFilter.ALL
            folder = null
            album = null
        }
        updateNavHighlight()
        rebuildViews()
    }

    private fun updateNavHighlight() {
        navTabs.forEach { (tab, _, views) ->
            val active = tab == currentTab
            val (pill, iconTv) = views
            val (icon, tv) = iconTv
            pill.background = roundRect(if (active) blueLight else Color.TRANSPARENT, 16)
            icon.imageTintList = ColorStateList.valueOf(if (active) blueText else subFg)
            tv.setTextColor(if (active) blueText else subFg)
            tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        }
        topTitle.text = when (currentTab) {
            Tab.PHOTOS -> "DezCloud"
            Tab.CLOUD -> "Cloud Telegram"
            Tab.ALBUMS -> "Album & Folder"
        }
        val showGalleryControls = currentTab != Tab.ALBUMS
        searchWrap.visibility = if (showGalleryControls) View.VISIBLE else View.GONE
        chipsScroll.visibility = if (showGalleryControls) View.VISIBLE else View.GONE
        banner.visibility = if (currentTab == Tab.PHOTOS || currentTab == Tab.CLOUD) View.VISIBLE else View.GONE
        cloudSummaryCard.visibility = if (currentTab == Tab.CLOUD && !isInitialLoading) View.VISIBLE else View.GONE
        photoGrid.visibility = if (showGalleryControls) View.VISIBLE else View.GONE
        albumGrid.visibility = if (currentTab == Tab.ALBUMS) View.VISIBLE else View.GONE
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        reload()
        schedule()
    }

    override fun onResume() {
        super.onResume()
        reload()
        schedule()
        val cfg = getSharedPreferences("cfg", 0)
        if (cfg.getBoolean("syncReq", false)) {
            cfg.edit().remove("syncReq").apply()
            syncNow()
        }
        if (!syncReceiverRegistered) {
            val filter = IntentFilter(SyncWorker.ACTION_SYNC_UPDATE)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(syncReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(syncReceiver, filter)
            }
            syncReceiverRegistered = true
        }
        uiHandler.removeCallbacks(syncPoll)
        uiHandler.postDelayed(syncPoll, 800)
    }

    override fun onPause() {
        super.onPause()
        if (syncReceiverRegistered) {
            runCatching { unregisterReceiver(syncReceiver) }
            syncReceiverRegistered = false
        }
        uiHandler.removeCallbacks(syncPoll)
        uiHandler.removeCallbacks(hideDateBubble)
    }

    private fun promptUnlock() {
        if (isUnlocking || isFinishing || isDestroyed) return
        val content = findViewById<View>(android.R.id.content) ?: return
        isUnlocking = true
        content.visibility = View.INVISIBLE
        content.post {
            if (isFinishing || isDestroyed) {
                isUnlocking = false
                return@post
            }
            Menu.unlock(
                this,
                fail = {
                    isUnlocking = false
                    if (!isFinishing && !isDestroyed) {
                        AlertDialog.Builder(this)
                            .setTitle("DezCloud terkunci")
                            .setMessage("Verifikasi diperlukan untuk membuka aplikasi.")
                            .setCancelable(false)
                            .setPositiveButton("Buka kunci") { _, _ -> promptUnlock() }
                            .setNegativeButton("Keluar") { _, _ -> finish() }
                            .show()
                    }
                },
                ok = {
                    isUnlocking = false
                    unlockedAt = System.currentTimeMillis()
                    content.visibility = View.VISIBLE
                }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        if (getSharedPreferences("cfg", 0).getBoolean("lock", false) && System.currentTimeMillis() - unlockedAt > 60_000) {
            promptUnlock()
        } else {
            findViewById<View>(android.R.id.content)?.visibility = View.VISIBLE
        }
    }

    override fun onStop() {
        super.onStop()
        if (findViewById<View>(android.R.id.content).visibility == View.VISIBLE) {
            unlockedAt = System.currentTimeMillis()
        }
    }

    private fun reload() {
        if (isReloading) {
            reloadQueued = true
            return
        }
        isReloading = true
        reloadQueued = false
        pool.execute {
            // Fase 1: Muat MediaStore + cache disk WhatsApp secara instan (tanpa delay/pop-in saat buka aplikasi)
            val mediaOnly = try {
                loadPhotosMediaStoreOnly(applicationContext)
            } catch (_: Throwable) {
                emptyList()
            }
            val cachedWa = try {
                loadCachedWhatsAppExtras(applicationContext, mediaOnly)
            } catch (_: Throwable) {
                emptyList()
            }
            val initialLocal = mediaOnly + cachedWa
            val fastLoaded = try {
                Cloud.loadAllWithLocal(applicationContext, initialLocal)
            } catch (_: Throwable) {
                emptyList()
            }
            val synced = try {
                applicationContext.getSharedPreferences("done", 0).all.keys.toSet()
            } catch (_: Throwable) {
                emptySet()
            }
            val metaKeys = try { computeDoneMetaKeys() } catch (_: Throwable) { emptySet() }
            Cloud.updateStats(fastLoaded, synced)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    all = fastLoaded
                    doneIds = synced
                    doneMetaKeys = metaKeys
                    if (isInitialLoading) {
                        isInitialLoading = false
                        skeletonAnim?.cancel()
                        skeletonView.visibility = View.GONE
                    }
                    rebuildViews()
                    if (currentTab != Tab.ALBUMS) {
                        photoGrid.visibility = View.VISIBLE
                        photoGrid.requestLayout()
                    }
                }
            }

            // Fase 2: Periksa perubahan folder WhatsApp di belakang layar (instan bila lastModified folder tidak berubah)
            val waExtras = if (hasAllFilesAccess(applicationContext)) {
                try {
                    loadWhatsAppExtrasOnly(applicationContext, mediaOnly)
                } catch (_: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val waChanged = waExtras.map { it.id }.toSet() != cachedWa.map { it.id }.toSet()
            if (waChanged) {
                val fullLocal = mediaOnly + waExtras
                val merged = try {
                    Cloud.loadAllWithLocal(applicationContext, fullLocal)
                } catch (_: Throwable) {
                    (mediaOnly + waExtras).sortedByDescending { it.date }
                }
                val latestSynced = try {
                    applicationContext.getSharedPreferences("done", 0).all.keys.toSet()
                } catch (_: Throwable) {
                    synced
                }
                val latestMeta = try { computeDoneMetaKeys() } catch (_: Throwable) { metaKeys }
                Cloud.updateStats(merged, latestSynced)
                runOnUiThread {
                    isReloading = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    all = merged
                    doneIds = latestSynced
                    doneMetaKeys = latestMeta
                    rebuildViews()
                    if (reloadQueued) {
                        reloadQueued = false
                        reload()
                    }
                }
            } else {
                runOnUiThread {
                    isReloading = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (reloadQueued) {
                        reloadQueued = false
                        reload()
                    }
                }
            }
        }
    }

    private fun rebuildViews() {
        updateBanner()
        drawChips()
        if (currentTab == Tab.ALBUMS) {
            buildAlbumCards()
        } else {
            filter()
        }
    }

    private fun updateCloudSummary() {
        var both = 0
        var cloudOnly = 0
        var pending = 0
        var freeable = 0L
        for (p in all) {
            val s = isSynced(p)
            if (p.local && s) { both++; freeable += p.size }
            else if (!p.local && s) cloudOnly++
            else if (p.local) pending++
        }
        val totalCloud = both + cloudOnly
        val totalLocal = both + pending
        val sum = (both + cloudOnly + pending).coerceAtLeast(1)

        (csSegSynced.layoutParams as LinearLayout.LayoutParams).weight = both.toFloat() / sum
        (csSegCloudOnly.layoutParams as LinearLayout.LayoutParams).weight = cloudOnly.toFloat() / sum
        (csSegPending.layoutParams as LinearLayout.LayoutParams).weight = pending.toFloat() / sum
        csSegSynced.requestLayout()
        csSegCloudOnly.requestLayout()
        csSegPending.requestLayout()

        csSavePill.text = if (freeable > 0L) "Hemat ${Thumbs.formatSize(freeable)}" else "HP rapi"
        csLegend.text = "HP: $totalLocal  •  Telegram: $totalCloud  •  Belum backup: $pending"
        cloudSummaryCard.setOnClickListener(
            if (freeable > 0L) View.OnClickListener {
                DezTheme.hapticTick(cloudSummaryCard)
                Menu.freeSpace(this)
            } else null
        )
        cloudSummaryCard.visibility = if (currentTab == Tab.CLOUD && !isInitialLoading) View.VISIBLE else View.GONE
    }

    private fun updateBanner() {
        updateCloudSummary()
        val cfg = getSharedPreferences("cfg", 0)
        val syncState = cfg.getString("syncState", "idle").orEmpty()
        val syncErr = cfg.getString("error", null)?.takeIf { it.isNotBlank() }

        // Tampilkan progres sinkron live atau panel error langsung di atas galeri
        if (syncState == "running") {
            val done = cfg.getInt("syncDone", 0)
            val total = cfg.getInt("syncTotal", 0).coerceAtLeast(1)
            val pct = ((done * 100) / total).coerceIn(0, 100)
            val name = cfg.getString("syncName", "").orEmpty()
            banner.background = roundRect(blueLight, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_synced)
            bannerText.setTextColor(blueText)
            val speedBps = cfg.getLong("syncSpeedBps", 0L)
            val spdStr = if (speedBps >= 1_048_576L) String.format("%.1f MB/dtk", speedBps / 1_048_576.0) else if (speedBps >= 1024L) "${speedBps / 1024} KB/dtk" else ""
            val labelParts = listOfNotNull(
                "Mengupload $done/$total ($pct%)",
                spdStr.takeIf { it.isNotBlank() },
                name.takeIf { it.isNotBlank() }
            )
            bannerText.text = labelParts.joinToString(" • ")
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = "Jeda"
            bannerAction.setOnClickListener { DezTheme.hapticConfirm(bannerAction); pauseSync() }
            return
        }
        if (cfg.getBoolean("paused", false) || syncState == "paused") {
            banner.background = roundRect(soft, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_local)
            bannerText.setTextColor(fg)
            bannerText.text = "Sinkron dijeda. Tekan Lanjutkan untuk meneruskan."
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = "Lanjutkan"
            bannerAction.setOnClickListener {
                DezTheme.hapticConfirm(bannerAction)
                syncNow()
                Toast.makeText(this, "Melanjutkan sinkronisasi...", Toast.LENGTH_SHORT).show()
                updateBanner()
            }
            return
        }
        if (syncErr != null) {
            banner.background = roundRect(redSoft, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_local)
            bannerText.setTextColor(redText)
            bannerText.text = "Gagal sinkron: $syncErr"
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = "Coba lagi"
            bannerAction.setOnClickListener {
                cfg.edit().remove("error").putString("syncState", "idle").apply()
                syncNow()
                Toast.makeText(this, "Mencoba sinkron ulang...", Toast.LENGTH_SHORT).show()
                updateBanner()
            }
            return
        }

        var bothAll = 0
        var pendingAll = 0
        var cloudOnlyAll = 0
        for (p in all) {
            val s = isSynced(p)
            if (p.local && s) bothAll++
            else if (!p.local && s) cloudOnlyAll++
            else if (p.local) pendingAll++
        }
        val syncedAll = bothAll + cloudOnlyAll

        if (currentTab == Tab.CLOUD) {
            banner.background = roundRect(blueLight, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_synced)
            bannerText.setTextColor(blueText)
            bannerText.text = "Total $syncedAll di Telegram: $bothAll juga di HP, $cloudOnlyAll sudah dihapus dari HP"
            bannerAction.visibility = View.GONE
            return
        }

        val token = getSharedPreferences("cfg", 0).getString("token", "").orEmpty()
        if (token.isBlank()) {
            banner.background = roundRect(amberSoft, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_local)
            bannerText.setTextColor(amberText)
            bannerText.text = "Hubungkan bot Telegram agar backup berjalan"
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = "Atur"
            bannerAction.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        } else if (pendingAll > 0) {
            banner.background = roundRect(amberSoft, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_local)
            bannerText.setTextColor(amberText)
            bannerText.text = "$pendingAll belum dibackup • $syncedAll sudah di Telegram"
            bannerAction.visibility = View.VISIBLE
            bannerAction.text = "Sinkron"
            bannerAction.setOnClickListener {
                DezTheme.hapticConfirm(bannerAction)
                syncNow()
                Toast.makeText(this, "Memulai backup $pendingAll foto...", Toast.LENGTH_SHORT).show()
            }
        } else {
            banner.background = roundRect(greenSoft, 14)
            bannerIcon.setImageResource(R.drawable.ic_badge_synced)
            bannerText.setTextColor(greenText)
            bannerText.text = "Semua foto aman di Telegram ($syncedAll file)"
            bannerAction.visibility = View.GONE
        }
    }

    private fun drawChips() {
        chips.removeAllViews()
        fun addChip(text: String, active: Boolean, iconRes: Int? = null, onClick: () -> Unit, onLong: (() -> Boolean)? = null) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = roundRect(if (active) blue else soft, 20)
                if (iconRes != null) {
                    addView(ImageView(this@MainActivity).apply {
                        setImageResource(iconRes)
                    }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(5) })
                }
                addView(TextView(this@MainActivity).apply {
                    this.text = text
                    textSize = 12.5f
                    setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (active) Color.WHITE else fg)
                })
                setOnClickListener { onClick() }
                if (onLong != null) setOnLongClickListener { onLong() }
            }
            chips.addView(row, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(4), dp(3), dp(2), dp(3)) })
        }

        addChip("Jelajahi", locationFilterIds != null, onClick = {
            DezTheme.hapticTick(chips)
            SmartExplore.showExploreSheet(
                this@MainActivity,
                all,
                onSearchHistory = { term ->
                    search.setText(term)
                    search.setSelection(term.length)
                    SmartExplore.addHistory(this@MainActivity, term)
                    rebuildViews()
                },
                onPickLocation = { label, ids ->
                    locationFilterLabel = label
                    locationFilterIds = ids
                    folder = null
                    album = null
                    similar = null
                    rebuildViews()
                },
                onPickFolder = { chosen ->
                    folder = chosen
                    locationFilterLabel = null
                    locationFilterIds = null
                    album = null
                    similar = null
                    rebuildViews()
                }
            )
        })
        addChip(period?.let { labelPeriod(it) } ?: "Tanggal", period != null, onClick = { pickPeriod() })
        addChip(
            if (sortBySize) "Urut: Terbesar" else "Urut: Terbaru",
            sortBySize,
            onClick = {
                DezTheme.hapticTick(chips)
                sortBySize = !sortBySize
                rebuildViews()
            }
        )
        if (currentTab == Tab.CLOUD || quickFilter == QuickFilter.CLOUD_ONLY) {
            addChip(
                folder ?: "Folder",
                folder != null,
                onClick = { pickFolder() }
            )
            addChip(
                if (groupCloudByFolder) "Grup: Folder" else "Grup: Tanggal",
                groupCloudByFolder,
                onClick = {
                    DezTheme.hapticTick(chips)
                    groupCloudByFolder = !groupCloudByFolder
                    rebuildViews()
                }
            )
        }

        val allCount = all.size
        val unsyncedCount = all.count { it.local && !isSynced(it) }
        val bothCount = all.count { isSynced(it) && it.local }
        val cloudOnlyCount = all.count { isSynced(it) && !it.local }
        val syncedTotal = bothCount + cloudOnlyCount
        if (currentTab == Tab.CLOUD) {
            addChip("Semua ($syncedTotal)", quickFilter == QuickFilter.ALL && folder == null && album == null, onClick = {
                quickFilter = QuickFilter.ALL; folder = null; album = null; similar = null; rebuildViews()
            })
            addChip("Di HP & Telegram ($bothCount)", quickFilter == QuickFilter.LOCAL_ONLY, R.drawable.ic_badge_synced, onClick = {
                quickFilter = QuickFilter.LOCAL_ONLY; folder = null; album = null; rebuildViews()
            })
            addChip("Tinggal di Telegram ($cloudOnlyCount)", quickFilter == QuickFilter.CLOUD_ONLY, R.drawable.ic_badge_cloud_only, onClick = {
                quickFilter = QuickFilter.CLOUD_ONLY; folder = null; album = null; rebuildViews()
            })
        } else {
            addChip("Semua ($allCount)", folder == null && album == null && quickFilter == QuickFilter.ALL && similar == null, onClick = {
                folder = null; album = null; quickFilter = QuickFilter.ALL; similar = null; rebuildViews()
            })
            addChip("Belum Backup ($unsyncedCount)", quickFilter == QuickFilter.UNSYNCED, R.drawable.ic_badge_local, onClick = {
                quickFilter = QuickFilter.UNSYNCED; folder = null; album = null; rebuildViews()
            })
            addChip("Sudah Backup ($bothCount)", quickFilter == QuickFilter.LOCAL_ONLY, R.drawable.ic_badge_synced, onClick = {
                quickFilter = QuickFilter.LOCAL_ONLY; folder = null; album = null; rebuildViews()
            })
            addChip("Tinggal di Telegram ($cloudOnlyCount)", quickFilter == QuickFilter.CLOUD_ONLY, R.drawable.ic_badge_cloud_only, onClick = {
                quickFilter = QuickFilter.CLOUD_ONLY; folder = null; album = null; rebuildViews()
            })
        }

        if (folder != null) {
            addChip("Folder: $folder \u2715", true, onClick = { folder = null; rebuildViews() })
        }
        if (album != null) {
            addChip("Album: $album \u2715", true, onClick = { album = null; rebuildViews() })
        }
        if (similar != null) {
            addChip("Foto mirip (${similar?.size ?: 0}) \u2715", true, onClick = { similar = null; rebuildViews() })
        }
        if (locationFilterLabel != null && locationFilterIds != null) {
            addChip("Lokasi: $locationFilterLabel \u2715", true, onClick = {
                locationFilterLabel = null
                locationFilterIds = null
                rebuildViews()
            })
        }
    }

    private fun buildAlbumCards() {
        val snapshotAll = all
        val snapshotDone = doneIds
        pool.execute {
            val items = mutableListOf<Any>()
            val rawAlbums = Albums.prefs(applicationContext).all
            val albumMap = mutableMapOf<String, Set<String>>()
            val customNamesSet = sortedSetOf<String>()
            rawAlbums.forEach { (k, v) ->
                val set = (v as? Set<*>)?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }?.toSet() ?: emptySet()
                if (set.isNotEmpty()) {
                    albumMap[k] = set
                    set.forEach { if (it != Albums.FAV) customNamesSet.add(it) }
                }
            }
            val customNames = listOf(Albums.FAV) + customNamesSet
            items.add("ALBUM & FAVORIT")
            for (name in customNames) {
                val matched = snapshotAll.filter { name in (albumMap["${it.name}|${it.size}"] ?: emptySet()) }
                val prefix = if (name == Albums.FAV) "\u2665 $name" else name
                items.add(AlbumCard(prefix, "${matched.size} foto", matched.size, matched.firstOrNull(), true, albumKey = name))
            }

            val byFolder = snapshotAll.groupBy { it.folder }.entries
                .sortedByDescending { (_, list) -> list.maxOfOrNull { it.date }.orEmpty() }
            if (byFolder.isNotEmpty()) {
                items.add("FOLDER GALERI")
                byFolder.forEach { (fname, list) ->
                    val sorted = list.sortedByDescending { it.date }
                    val syncedCount = sorted.count { it.id.toString() in snapshotDone }
                    items.add(
                        AlbumCard(
                            title = fname,
                            subtitle = "${sorted.size} foto • $syncedCount di Telegram",
                            count = sorted.size,
                            cover = sorted.firstOrNull(),
                            isCustomAlbum = false,
                            folderKey = fname
                        )
                    )
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                albumCards = items
                if (currentTab == Tab.ALBUMS) {
                    if (!isInitialLoading && albumCards.isEmpty()) {
                        emptyIcon.setImageResource(R.drawable.ic_nav_albums)
                        emptyTitle.text = "Belum ada album atau folder"
                        emptySub.text = "Pastikan izin galeri aktif atau buat album baru dari mode pilih."
                        emptyBtn.visibility = View.GONE
                        emptyContainer.visibility = View.VISIBLE
                    } else {
                        emptyContainer.visibility = View.GONE
                    }
                    albumAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun labelPeriod(p: String): String {
        if (p.length == 4) return "Tahun $p"
        val names = listOf(
            "Jan", "Feb", "Mar", "Apr", "Mei", "Jun",
            "Jul", "Agu", "Sep", "Okt", "Nov", "Des"
        )
        val idx = p.substring(5, 7).toIntOrNull()?.minus(1) ?: return p
        return "${names.getOrElse(idx) { p }} ${p.take(4)}"
    }

    private fun pickFolder() {
        val scope = all.filter { p ->
            val synced = isSynced(p)
            val tabOk = when (currentTab) {
                Tab.CLOUD -> when (quickFilter) {
                    QuickFilter.CLOUD_ONLY -> synced && !p.local
                    QuickFilter.LOCAL_ONLY -> synced && p.local
                    else -> synced
                }
                Tab.PHOTOS -> when (quickFilter) {
                    QuickFilter.CLOUD_ONLY -> synced && !p.local
                    QuickFilter.LOCAL_ONLY -> synced && p.local
                    QuickFilter.UNSYNCED -> p.local && !synced
                    QuickFilter.ALL -> true
                }
                Tab.ALBUMS -> true
            }
            tabOk && (period == null || p.date.startsWith(period!!))
        }
        data class FolderRow(
            val key: String?,
            val label: String,
            val count: Int,
            val totalSize: Long,
            val cover: Photo?
        )
        val grouped = scope.groupBy { it.folder }
            .entries
            .sortedByDescending { it.value.size }
        val rows = ArrayList<FolderRow>()
        rows.add(
            FolderRow(
                key = null,
                label = "Semua folder",
                count = scope.size,
                totalSize = scope.sumOf { it.size.coerceAtLeast(0L) },
                cover = scope.firstOrNull()
            )
        )
        grouped.forEach { (name, list) ->
            rows.add(
                FolderRow(
                    key = name,
                    label = name,
                    count = list.size,
                    totalSize = list.sumOf { it.size.coerceAtLeast(0L) },
                    cover = list.maxByOrNull { it.date }
                )
            )
        }

        val dark = DezTheme.isDark(this)
        val fg = if (dark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
        val muted = if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#6B7280")
        val cardBg = if (dark) Color.parseColor("#1E2430") else Color.parseColor("#F4F6FA")
        val activeBg = if (dark) Color.parseColor("#1E3A5F") else Color.parseColor("#E0F2FE")
        val accent = DezTheme.accent(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }

        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var dialogRef: AlertDialog? = null

        fun renderRows(query: String) {
            listBox.removeAllViews()
            val q = query.trim().lowercase()
            val visible = if (q.isEmpty()) rows else rows.filter { it.key == null || it.label.lowercase().contains(q) }
            visible.forEach { r ->
                val isSelected = r.key == folder
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(if (isSelected) activeBg else cardBg)
                        if (isSelected) setStroke(dp(1), accent)
                    }
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    setOnClickListener {
                        DezTheme.hapticTick(this)
                        folder = r.key
                        dialogRef?.dismiss()
                        rebuildViews()
                    }
                }
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(if (dark) Color.parseColor("#2A303C") else Color.parseColor("#E5E7EB"))
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
                        }
                    }
                }
                val cover = r.cover
                if (cover != null) {
                    val peeked = Thumbs.peek(cover.id)
                    if (peeked != null) {
                        iv.setImageBitmap(peeked)
                    } else {
                        pool.execute {
                            val bmp = runCatching { Thumbs.get(applicationContext, cover) }.getOrNull()
                            if (bmp != null) {
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) iv.setImageBitmap(bmp)
                                }
                            }
                        }
                    }
                }
                card.addView(iv, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })

                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(TextView(this).apply {
                    text = r.label
                    textSize = 14f
                    setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(fg)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                info.addView(TextView(this).apply {
                    text = Thumbs.formatSize(r.totalSize)
                    textSize = 11.5f
                    setTextColor(muted)
                })
                card.addView(info, LinearLayout.LayoutParams(0, -2, 1f))

                val badge = TextView(this).apply {
                    text = if (isSelected) "✓ ${r.count}" else "${r.count}"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSelected) Color.WHITE else fg)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(if (isSelected) accent else if (dark) Color.parseColor("#2B3342") else Color.parseColor("#E5E7EB"))
                    }
                    setPadding(dp(9), dp(3), dp(9), dp(3))
                }
                card.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                listBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }

        if (rows.size > 6) {
            val filterInput = android.widget.EditText(this).apply {
                hint = "Cari folder…"
                setSingleLine(true)
                textSize = 13.5f
                setTextColor(fg)
                setHintTextColor(muted)
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(cardBg)
                }
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        renderRows(s?.toString().orEmpty())
                    }
                    override fun afterTextChanged(s: android.text.Editable?) {}
                })
            }
            root.addView(filterInput, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        renderRows("")
        val scroll = android.widget.ScrollView(this).apply {
            addView(listBox)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, dp(380)))

        val titleText = if (quickFilter == QuickFilter.CLOUD_ONLY) {
            "Folder di Telegram (${grouped.size})"
        } else {
            "Pilih Folder (${grouped.size})"
        }
        dialogRef = AlertDialog.Builder(this)
            .setTitle(titleText)
            .setView(root)
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun pickPeriod() {
        val months = all.groupingBy { it.date.take(7) }.eachCount().toSortedMap(reverseOrder())
        val keys = mutableListOf<String?>(null)
        val items = mutableListOf("Semua waktu")
        months.keys.groupBy { it.take(4) }.forEach { (year, list) ->
            keys.add(year)
            items.add("${labelPeriod(year)} (${list.sumOf { months[it] ?: 0 }})")
            list.forEach {
                keys.add(it)
                items.add("      ${labelPeriod(it)} (${months[it] ?: 0})")
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Pilih bulan atau tahun")
            .setItems(items.toTypedArray()) { _, i ->
                period = keys[i]
                rebuildViews()
            }
            .show()
    }

    private fun filter() {
        val q = search.text.toString().trim()
        val hits = all.filter { p ->
            val synced = isSynced(p)
            val tabOk = when (currentTab) {
                Tab.CLOUD -> when (quickFilter) {
                    QuickFilter.CLOUD_ONLY -> synced && !p.local
                    QuickFilter.LOCAL_ONLY -> synced && p.local
                    else -> synced
                }
                Tab.PHOTOS -> when (quickFilter) {
                    QuickFilter.UNSYNCED -> p.local && !synced
                    QuickFilter.LOCAL_ONLY -> synced && p.local
                    QuickFilter.CLOUD_ONLY -> synced && !p.local
                    QuickFilter.ALL -> true
                }
                Tab.ALBUMS -> true
            }
            tabOk &&
                (folder == null || p.folder == folder) &&
                (album == null || album in Albums.of(this, p)) &&
                (period == null || p.date.startsWith(period!!)) &&
                (similar?.contains(p.id) ?: true) &&
                (locationFilterIds?.contains(p.id) ?: true) &&
                (q.isEmpty() || p.name.contains(q, true) || p.folder.contains(q, true) || p.date.contains(q))
        }
        val useFolderGroups = groupCloudByFolder && (currentTab == Tab.CLOUD || quickFilter == QuickFilter.CLOUD_ONLY) && folder == null
        rows = if (sortBySize) {
            val sorted = hits.sortedByDescending { it.size }
            if (sorted.isEmpty()) emptyList()
            else listOf<Any>("Terbesar → Terkecil • ${sorted.size} foto") + sorted
        } else if (useFolderGroups) {
            hits.groupBy { it.folder }
                .entries
                .sortedByDescending { it.value.size }
                .flatMap { (fname, photos) -> listOf<Any>("$fname • ${photos.size} foto") + photos }
        } else {
            hits.groupBy { it.date.take(10) }
                .flatMap { (dateStr, photos) -> listOf<Any>(formatDateHeader(dateStr)) + photos }
        }
        if (!isInitialLoading && rows.isEmpty()) {
            when {
                currentTab == Tab.CLOUD && doneIds.isEmpty() -> {
                    emptyIcon.setImageResource(R.drawable.ic_badge_synced)
                    emptyTitle.text = "Cloud Telegram masih kosong"
                    emptySub.text = "Foto yang sudah dibackup akan tampil di sini dan aman meski dihapus dari HP."
                    emptyBtn.text = "Mulai Backup"
                    emptyBtn.visibility = View.VISIBLE
                    emptyBtn.setOnClickListener {
                        DezTheme.hapticConfirm(emptyBtn)
                        syncNow()
                        Toast.makeText(this, "Sinkronisasi dimulai...", Toast.LENGTH_SHORT).show()
                    }
                }
                quickFilter == QuickFilter.UNSYNCED -> {
                    emptyIcon.setImageResource(R.drawable.ic_badge_synced)
                    emptyTitle.text = "Semua foto sudah ter-backup!"
                    emptySub.text = "Tidak ada foto yang menunggu di-upload saat ini."
                    emptyBtn.text = "Lihat Semua"
                    emptyBtn.visibility = View.VISIBLE
                    emptyBtn.setOnClickListener {
                        quickFilter = QuickFilter.ALL
                        rebuildViews()
                    }
                }
                all.isEmpty() -> {
                    emptyIcon.setImageResource(R.drawable.ic_badge_local)
                    emptyTitle.text = "Belum ada foto terbaca"
                    emptySub.text = "Pastikan izin akses galeri sudah aktif agar foto muncul di sini."
                    emptyBtn.visibility = View.GONE
                }
                else -> {
                    emptyIcon.setImageResource(R.drawable.ic_search)
                    emptyTitle.text = "Tidak ada foto yang cocok"
                    emptySub.text = "Coba hapus filter aktif atau ubah kata kunci pencarian."
                    emptyBtn.text = "Reset Filter"
                    emptyBtn.visibility = View.VISIBLE
                    emptyBtn.setOnClickListener {
                        folder = null; album = null; period = null; similar = null; locationFilterLabel = null; locationFilterIds = null
                        quickFilter = QuickFilter.ALL
                        search.setText("")
                        rebuildViews()
                    }
                }
            }
            emptyContainer.visibility = View.VISIBLE
        } else {
            emptyContainer.visibility = View.GONE
        }
        val idxMap = HashMap<Long, Int>(rows.size)
        for (idx in rows.indices) {
            val item = rows[idx]
            if (item is Photo) idxMap[item.id] = idx
        }
        rowIndexById = idxMap
        photoAdapter.notifyDataSetChanged()
        if (selectionMode) updateSelectionUi()
    }

    override fun onActivityResult(r: Int, result: Int, data: Intent?) {
        if (r == 3) {
            if (result == RESULT_OK) {
                Toast.makeText(this, "Foto berhasil dihapus dari HP", Toast.LENGTH_SHORT).show()
                reload()
            }
            return
        }
        val uri = data?.data ?: return
        if (r != 2 || result != RESULT_OK) return
        Toast.makeText(this, "Mencari foto mirip...", Toast.LENGTH_LONG).show()
        val list = all
        pool.execute {
            val target = Thumbs.hash(applicationContext, uri)
            val saved = getSharedPreferences("hash", 0)
            val edit = saved.edit()
            val found = if (target == null) {
                emptySet()
            } else {
                list.filter { p ->
                    val key = p.id.toString()
                    val h = if (saved.contains(key)) {
                        saved.getLong(key, 0L)
                    } else {
                        Thumbs.hashPhoto(applicationContext, p)?.also { edit.putLong(key, it) }
                    }
                    h != null && java.lang.Long.bitCount(target xor h) <= 10
                }.map { it.id }.toSet()
            }
            edit.apply()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                similar = found
                folder = null
                album = null
                quickFilter = QuickFilter.ALL
                currentTab = Tab.PHOTOS
                updateNavHighlight()
                rebuildViews()
                Toast.makeText(this, "${found.size} foto mirip ditemukan", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun scheduleManualBackup(photos: List<Photo>) {
        if (photos.isEmpty()) return
        val cfg = getSharedPreferences("cfg", 0)
        val ids = photos.map { it.id.toString() }.toSet()
        cfg.edit()
            .putStringSet("manual", ids)
            .putBoolean("manualOnly", true)
            .commit()
        val started = syncNow(manualOnly = true, manualIds = ids.toTypedArray())
        if (started) {
            val prevId = uploadingId
            uploadingId = photos.first().id
            uploadingPct = 0
            if (prevId != -1L && prevId != uploadingId) {
                val prevIdx = rows.indexOfFirst { it is Photo && it.id == prevId }
                if (prevIdx >= 0) photoAdapter.notifyItemChanged(prevIdx)
            }
            val idx = rows.indexOfFirst { it is Photo && it.id == uploadingId }
            if (idx >= 0) photoAdapter.notifyItemChanged(idx)
            updateBanner()
            Toast.makeText(this, "Memulai backup ${photos.size} foto terpilih...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun network() = Constraints.Builder()
        .setRequiredNetworkType(
            if (getSharedPreferences("cfg", 0).getBoolean("wifi", true)) NetworkType.UNMETERED
            else NetworkType.CONNECTED
        )
        .build()

    private fun schedule() {
        val net = if (getSharedPreferences("cfg", 0).getBoolean("wifi", true)) NetworkType.UNMETERED
            else NetworkType.CONNECTED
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

    private fun pauseSync() {
        SyncWorker.bumpRunId(this)
        getSharedPreferences("cfg", 0).edit()
            .putBoolean("paused", true)
            .putLong("syncCurrentId", -1L)
            .putString("syncState", "paused")
            .commit()
        WorkManager.getInstance(this).cancelUniqueWork("now")
        getSystemService(NotificationManager::class.java)?.cancel(1)
        getSystemService(NotificationManager::class.java)?.notify(
            2,
            Progress.build(this, "Sinkron dijeda • Tekan Lanjutkan untuk meneruskan", 0, 0, true)
        )
        uploadingId = -1L
        uploadingPct = -1
        photoAdapter.notifyDataSetChanged()
        updateBanner()
        Toast.makeText(this, "Sinkronisasi dijeda", Toast.LENGTH_SHORT).show()
    }

    private fun syncNow(manualOnly: Boolean = false, manualIds: Array<String>? = null): Boolean {
        val cfg = getSharedPreferences("cfg", 0)
        val wifiOnly = cfg.getBoolean("wifi", true)
        if (wifiOnly && !Cloud.isOnUnmeteredWifi(this)) {
            Toast.makeText(
                this,
                "Mode 'Hanya lewat WiFi' aktif. Hubungkan ke WiFi atau matikan opsi di Pengaturan.",
                Toast.LENGTH_LONG
            ).show()
            cfg.edit()
                .putString("syncState", "paused")
                .putLong("syncCurrentId", -1L)
                .putString("error", "Menunggu WiFi (opsi Hanya lewat WiFi aktif)")
                .apply()
            updateBanner()
            return false
        }
        val runId = SyncWorker.bumpRunId(this)
        val e = cfg.edit()
            .remove("error")
            .putBoolean("paused", false)
            .putString("syncState", "running")
        if (!manualOnly) {
            e.putBoolean("manualOnly", false)
            e.putStringSet("manual", emptySet())
            e.putStringSet("skip", emptySet())
            e.remove("priority")
        }
        e.commit()
        getSystemService(NotificationManager::class.java)?.cancel(2)
        getSystemService(NotificationManager::class.java)?.cancel(3)
        Progress.showStarting(this)
        val netType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(
                if (manualIds != null && manualIds.isNotEmpty()) {
                    workDataOf("runId" to runId, "manualOnly" to true, "manualIds" to manualIds)
                } else {
                    workDataOf("runId" to runId, "manualOnly" to manualOnly)
                }
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(netType).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(this).enqueueUniqueWork("now", ExistingWorkPolicy.REPLACE, req)
        return true
    }
}
