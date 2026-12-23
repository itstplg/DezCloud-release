package com.dezcloud

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Photo(
    val id: Long,
    val name: String,
    val date: String,
    val size: Long,
    val mime: String,
    val folder: String,
    val fileId: String = "",
    val thumbId: String = "",
    val local: Boolean = true,
    val localPath: String? = null,
    val relPath: String = ""
) {
    val uri: Uri
        get() = if (localPath != null) {
            Uri.fromFile(File(localPath))
        } else {
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        }
}

fun hasAllFilesAccess(c: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

private fun stablePathId(absPath: String): Long {
    var h = -3750763034362895579L // FNV-1a 64-bit offset
    for (ch in absPath) {
        h = h xor ch.code.toLong()
        h *= 1099511628211L
    }
    val positive = (h and 0x0000_00FF_FFFF_FFFFL) + 1_000_000_000L
    return -positive
}

private fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "heic", "heif" -> "image/heic"
    "bmp" -> "image/bmp"
    else -> "image/jpeg"
}

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp")

object WaScanCache {
    private const val CACHE_FILE = "wa_photos_cache.json"
    private var loadedFromDisk = false
    private val dirStamps = mutableMapOf<String, Long>()
    private val dirCounts = mutableMapOf<String, Int>()
    private val dirPhotos = mutableMapOf<String, List<Photo>>()

    private fun ensureLoaded(c: Context) {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val file = File(c.filesDir, CACHE_FILE)
        if (!file.exists()) return
        runCatching {
            val root = org.json.JSONObject(file.readText())
            root.keys().forEach { rel ->
                val obj = root.optJSONObject(rel) ?: return@forEach
                val stamp = obj.optLong("stamp", -1L)
                val count = obj.optInt("count", -1)
                val arr = obj.optJSONArray("items") ?: return@forEach
                val list = mutableListOf<Photo>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val path = o.optString("path").takeIf { it.isNotBlank() } ?: continue
                    if (!File(path).exists()) continue
                    list += Photo(
                        id = o.optLong("id", stablePathId(path)),
                        name = o.optString("name", "foto"),
                        date = o.optString("date", ""),
                        size = o.optLong("size", 0L),
                        mime = o.optString("mime", "image/jpeg"),
                        folder = o.optString("folder", "WhatsApp Images"),
                        local = true,
                        localPath = path,
                        relPath = rel
                    )
                }
                dirStamps[rel] = stamp
                dirCounts[rel] = count
                dirPhotos[rel] = list
            }
        }
    }

    private fun saveToDisk(c: Context) {
        runCatching {
            val root = org.json.JSONObject()
            dirPhotos.forEach { (rel, list) ->
                val arr = org.json.JSONArray()
                list.forEach { p ->
                    arr.put(
                        org.json.JSONObject()
                            .put("id", p.id)
                            .put("name", p.name)
                            .put("date", p.date)
                            .put("size", p.size)
                            .put("mime", p.mime)
                            .put("folder", p.folder)
                            .put("path", p.localPath.orEmpty())
                    )
                }
                root.put(rel, org.json.JSONObject().put("stamp", dirStamps[rel] ?: 0L).put("count", dirCounts[rel] ?: -1).put("items", arr))
            }
            File(c.filesDir, CACHE_FILE).writeText(root.toString())
        }
    }

    @Synchronized
    fun removePaths(c: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        ensureLoaded(c)
        val dead = paths.toSet()
        var changed = false
        val keys = dirPhotos.keys.toList()
        for (rel in keys) {
            val cur = dirPhotos[rel] ?: continue
            val next = cur.filter { it.localPath !in dead }
            if (next.size != cur.size) {
                dirPhotos[rel] = next
                dirStamps.remove(rel)
                dirCounts.remove(rel)
                changed = true
            }
        }
        if (changed) saveToDisk(c)
    }

    @Synchronized
    fun peekCached(c: Context): List<Photo> {
        ensureLoaded(c)
        val out = mutableListOf<Photo>()
        var changed = false
        val keys = dirPhotos.keys.toList()
        for (rel in keys) {
            val cur = dirPhotos[rel] ?: continue
            val alive = cur.filter {
                val lp = it.localPath
                lp == null || File(lp).exists()
            }
            if (alive.size != cur.size) {
                dirPhotos[rel] = alive
                dirStamps.remove(rel)
                dirCounts.remove(rel)
                changed = true
            }
            out.addAll(alive)
        }
        if (changed) saveToDisk(c)
        return out
    }

    @Synchronized
    fun scan(c: Context, root: File, targets: List<Pair<String, String>>, fmt: SimpleDateFormat): List<Photo> {
        ensureLoaded(c)
        val all = mutableListOf<Photo>()
        var changed = false
        for ((rel, label) in targets) {
            val dir = File(root, rel)
            if (!dir.exists() || !dir.isDirectory) {
                if (dirStamps.remove(rel) != null || dirPhotos.remove(rel) != null) changed = true
                continue
            }
            val stamp = dir.lastModified()
            val entryCount = runCatching { dir.list()?.size ?: -1 }.getOrDefault(-1)
            val cached = dirPhotos[rel]
            if (cached != null && dirStamps[rel] == stamp && (entryCount < 0 || dirCounts[rel] == entryCount)) {
                all.addAll(cached)
                continue
            }
            val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
            val fresh = mutableListOf<Photo>()
            for (f in files) {
                if (!f.isFile) continue
                val name = f.name
                if (name.startsWith(".")) continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                if (ext !in IMAGE_EXTS) continue
                val size = f.length()
                if (size <= 0L) continue
                fresh += Photo(
                    id = stablePathId(f.absolutePath),
                    name = name,
                    date = fmt.format(Date(f.lastModified())),
                    size = size,
                    mime = mimeForName(name),
                    folder = label,
                    local = true,
                    localPath = f.absolutePath,
                    relPath = rel
                )
            }
            dirStamps[rel] = stamp
            dirCounts[rel] = entryCount
            dirPhotos[rel] = fresh
            changed = true
            all.addAll(fresh)
        }
        if (changed) saveToDisk(c)
        return all
    }
}

// Scan folder WhatsApp Images di Android/media (atau legacy internal storage) yang sering tidak terindeks MediaStore
private fun loadExtraWhatsAppImages(
    c: Context,
    existingKeys: MutableSet<String>,
    fmt: SimpleDateFormat
): List<Photo> {
    if (!hasAllFilesAccess(c)) return emptyList()
    val root = Environment.getExternalStorageDirectory() ?: return emptyList()
    val targets = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images" to "WhatsApp Images",
        "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent" to "WhatsApp Images/Sent",
        "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Private" to "WhatsApp Images/Private",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images" to "WA Business Images",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/Sent" to "WA Business Images/Sent",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images/Private" to "WA Business Images/Private",
        "WhatsApp/Media/WhatsApp Images" to "WhatsApp Images",
        "WhatsApp/Media/WhatsApp Images/Sent" to "WhatsApp Images/Sent"
    )
    val scanned = WaScanCache.scan(c, root, targets, fmt)
    val extras = mutableListOf<Photo>()
    for (p in scanned) {
        val dedupKey = "${p.name}|${p.size}".lowercase(Locale.US)
        if (existingKeys.add(dedupKey)) extras += p
    }
    return extras
}

data class PhotoLoadResult(val photos: List<Photo>, val mediaStoreCount: Int, val whatsappExtraCount: Int)

fun loadPhotosDetailed(c: Context): PhotoLoadResult {
    val cols = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.MIME_TYPE,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.RELATIVE_PATH
    )
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    data class RawRow(
        val id: Long,
        val name: String,
        val date: String,
        val size: Long,
        val mime: String,
        val bucket: String,
        val relPath: String
    )
    val raw = mutableListOf<RawRow>()
    val existingKeys = mutableSetOf<String>()
    // Filter file 0-byte, file sampah (trashed), dan file pending agar jumlah sesuai galeri asli HP
    val selection = if (Build.VERSION.SDK_INT >= 30) {
        "${MediaStore.Images.Media.SIZE} > 0 AND ${MediaStore.Images.Media.IS_TRASHED} = 0 AND ${MediaStore.Images.Media.IS_PENDING} = 0"
    } else {
        "${MediaStore.Images.Media.SIZE} > 0"
    }
    try {
        c.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cols,
            selection,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: "foto_$id.jpg"
                val size = cursor.getLong(3)
                if (size <= 0L) continue
                val dateAdded = cursor.getLong(2) * 1000L
                val dateTaken = cursor.getLong(6)
                val dateModified = cursor.getLong(7) * 1000L
                val ts = when {
                    dateTaken > 0L -> dateTaken
                    dateModified > 0L -> dateModified
                    else -> dateAdded
                }
                val mime = cursor.getString(4)?.takeIf { it.isNotBlank() } ?: "image/jpeg"
                val bucket = cursor.getString(5)?.takeIf { it.isNotBlank() } ?: "Lainnya"
                val relPath = cursor.getString(8)?.trim('/')?.takeIf { it.isNotBlank() } ?: bucket
                existingKeys.add("$name|$size".lowercase(Locale.US))
                raw += RawRow(id, name, fmt.format(Date(ts)), size, mime, bucket, relPath)
            }
        }
    } catch (_: SecurityException) {
        // Izin galeri belum diberikan
    }

    // Jika ada nama folder kembar dari path berbeda (mis. DCIM/Camera vs Pictures/Camera), bedakan otomatis
    val pathsByBucket = raw.groupBy({ it.bucket }, { it.relPath }).mapValues { it.value.toSet() }
    fun displayFolder(bucket: String, relPath: String): String {
        val paths = pathsByBucket[bucket] ?: return bucket
        if (paths.size <= 1) return bucket
        val parts = relPath.split('/').filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[parts.size - 2]}/${parts.last()}" else relPath
    }

    val mediaPhotos = raw.map { r ->
        Photo(
            id = r.id,
            name = r.name,
            date = r.date,
            size = r.size,
            mime = r.mime,
            folder = displayFolder(r.bucket, r.relPath),
            relPath = r.relPath
        )
    }
    val waExtras = loadExtraWhatsAppImages(c, existingKeys, fmt)
    return PhotoLoadResult(
        photos = (mediaPhotos + waExtras).sortedByDescending { it.date },
        mediaStoreCount = mediaPhotos.size,
        whatsappExtraCount = waExtras.size
    )
}

fun loadPhotos(c: Context): List<Photo> = loadPhotosDetailed(c).photos


// Load cepat khusus MediaStore (tanpa scan folder WhatsApp di filesystem) agar halaman utama tampil instan
fun loadPhotosMediaStoreOnly(c: Context): List<Photo> {
    val cols = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.MIME_TYPE,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.RELATIVE_PATH
    )
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    data class RawRow(
        val id: Long,
        val name: String,
        val date: String,
        val size: Long,
        val mime: String,
        val bucket: String,
        val relPath: String
    )
    val raw = mutableListOf<RawRow>()
    val selection = if (Build.VERSION.SDK_INT >= 30) {
        "${MediaStore.Images.Media.SIZE} > 0 AND ${MediaStore.Images.Media.IS_TRASHED} = 0 AND ${MediaStore.Images.Media.IS_PENDING} = 0"
    } else {
        "${MediaStore.Images.Media.SIZE} > 0"
    }
    try {
        c.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            cols,
            selection,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: "foto_$id.jpg"
                val size = cursor.getLong(3)
                if (size <= 0L) continue
                val dateAdded = cursor.getLong(2) * 1000L
                val dateTaken = cursor.getLong(6)
                val dateModified = cursor.getLong(7) * 1000L
                val ts = when {
                    dateTaken > 0L -> dateTaken
                    dateModified > 0L -> dateModified
                    else -> dateAdded
                }
                val mime = cursor.getString(4)?.takeIf { it.isNotBlank() } ?: "image/jpeg"
                val bucket = cursor.getString(5)?.takeIf { it.isNotBlank() } ?: "Lainnya"
                val relPath = cursor.getString(8)?.trim('/')?.takeIf { it.isNotBlank() } ?: bucket
                raw += RawRow(id, name, fmt.format(Date(ts)), size, mime, bucket, relPath)
            }
        }
    } catch (_: SecurityException) {}

    val pathsByBucket = raw.groupBy({ it.bucket }, { it.relPath }).mapValues { it.value.toSet() }
    fun displayFolder(bucket: String, relPath: String): String {
        val paths = pathsByBucket[bucket] ?: return bucket
        if (paths.size <= 1) return bucket
        val parts = relPath.split('/').filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[parts.size - 2]}/${parts.last()}" else relPath
    }

    return raw.map { r ->
        Photo(r.id, r.name, r.date, r.size, r.mime, displayFolder(r.bucket, r.relPath), relPath = r.relPath)
    }.sortedByDescending { it.date }
}

fun loadCachedWhatsAppExtras(c: Context, existingLocal: List<Photo>): List<Photo> {
    if (!hasAllFilesAccess(c)) return emptyList()
    val keys = existingLocal.map { "${it.name}|${it.size}".lowercase(Locale.US) }.toMutableSet()
    val extras = mutableListOf<Photo>()
    for (p in WaScanCache.peekCached(c)) {
        val dedupKey = "${p.name}|${p.size}".lowercase(Locale.US)
        if (keys.add(dedupKey)) extras += p
    }
    return extras
}

fun loadWhatsAppExtrasOnly(c: Context, existingLocal: List<Photo>): List<Photo> {
    val keys = existingLocal.map { "${it.name}|${it.size}".lowercase(Locale.US) }.toMutableSet()
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return loadExtraWhatsAppImages(c, keys, fmt)
}
