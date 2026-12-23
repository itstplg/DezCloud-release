## Perubahan Terbaru (Patch v57)

- **Fix force close saat hapus foto individual di tab `Sudah Backup` (`Menu.kt`)**:
  - Proses hapus file lokal, `WaScanCache.removePaths()`, dan `MediaScannerConnection.scanFile()` dipindahkan ke background thread dan dibungkus `try/catch (Throwable)`.
  - Validasi URI `content://` sebelum memanggil `MediaStore.createDeleteRequest` sehingga tidak bisa crash bila ada file/URI yang sudah tidak valid.
- **Kembalikan jumlah foto di semua chip tab dengan label asli (`MainActivity.kt`)**:
  - Tab **Foto**: **`Semua (N)`**, **`Belum Backup (N)`**, **`Sudah Backup (N)`**, **`Tinggal di Telegram (N)`**.
  - Tab **Cloud**: **`Semua (N)`**, **`Di HP & Telegram (N)`**, **`Tinggal di Telegram (N)`**.
- **Perbaikan performa & stabilitas 3 tab `Bersihkan duplikat & foto mirip` (`Menu.kt`)**:
  - **Duplikat**: menghilangkan pemanggilan ganda `loadPhotosMediaStoreOnly()` + menambahkan dialog progres yang rapi dan aman dari hang (`try/catch Throwable`).
  - **Mirip TG**: menggabungkan penulisan cache `dhash` ke 1x `edit.apply()` di akhir (jauh lebih cepat), update progres tiap 10 foto, dan menangkap `Throwable` agar dialog progres selalu tertutup rapi.
  - **WA vs Asli**: dibungkus `try/catch Throwable` agar dialog progres tidak pernah macet saat terjadi error/memori penuh.

## Patch v56 — hotfix gabungan v54 + v55

- **Fix compile error `Menu.kt`** (`Unresolved reference: WaCache` & `Cannot find a parameter with this name: uri`):
  - `Photos.kt`: membuka visibilitas `object WaScanCache` (sebelumnya `private object WaScanCache`).
  - `Menu.kt`: mengganti `WaCache.removePaths(...)` menjadi `WaScanCache.removePaths(...)` dan menghapus argumen `uri = android.net.Uri.EMPTY` pada konstruktor `Photo(...)` di `similarTelegram()`.
- **Termasuk seluruh perubahan Patch v55 & v54**:
  - Fix ikon Galeri HP yang masih muncul setelah foto dihapus dari HP (`WaScanCache` filter `File(path).exists()` + `removePaths()` + `MediaScannerConnection.scanFile()` + `reload()`).
  - Menu gabungan **`Bersihkan duplikat & foto mirip`** 3 tab (`Duplikat`, `Mirip TG` dengan pilihan manual `KEEP` / `HAPUS`, dan `WA vs Asli`).

## Patch v55 — gabungan v54 + v55

- **Fix bug ikon Galeri HP masih muncul setelah foto dihapus dari HP (`Photos.kt`, `Menu.kt`, `MainActivity.kt`)**:
  - `WaCache.ensureLoaded()` & `peekCached()` kini memfilter file yang sudah tidak ada di penyimpanan (`File(path).exists()`) dan otomatis membersihkan cache disk.
  - Ditambahkan `WaCache.removePaths()` yang langsung dipanggil setelah penghapusan file lokal di `Menu.deleteSelectedVerified()` dan `Menu.freeSpace()`, beserta `MediaScannerConnection.scanFile()`.
  - `MainActivity.kt` kini memicu `reload()` langsung setelah file dihapus dari HP agar ikon Galeri HP langsung hilang dan hanya ikon awan Telegram yang tersisa.
- **Termasuk seluruh perubahan Patch v54**: menu gabungan **`Bersihkan duplikat & foto mirip`** 3 tab (`Duplikat`, `Mirip TG` dengan pilihan manual `KEEP` / `HAPUS`, dan `WA vs Asli`) di `Menu.kt` & `SettingsActivity.kt`.

## Patch v54

- **Menu gabungan `Bersihkan duplikat & foto mirip` dengan 3 tab (`Menu.kt`, `SettingsActivity.kt`)**:
  - Dua menu terpisah di Setelan digabung menjadi **1 pintu masuk** dengan 3 tab yang jelas target hapusnya:
    1. **Duplikat** *(instan, target: **Telegram**)* — cek duplikat pasti berdasarkan SHA-256 / nama + ukuran.
    2. **Mirip TG** *(on-demand, target: **Telegram**)* — fitur baru memindai foto mirip di Telegram (dari file lokal atau cache thumbnail, menghindari rate-limit download). Tiap grup tampil berdampingan dan bisa diketuk untuk menukar status **`KEEP` / `HAPUS`** secara manual (default menyimpan file terbesar, minimal 1 foto per grup wajib di-Keep).
    3. **WA vs Asli** *(on-demand, target: **Galeri HP**)* — menghapus versi kompresi WhatsApp di HP yang sudah punya foto asli (termasuk `Screenshots`).

## Patch v53

- **Pemberitahuan jelas saat "Hapus HP" untuk file yang sudah tidak ada di galeri (`Menu.kt`)**:
  - Jika semua file terpilih sudah tidak ada di HP (cloud-only atau file lokal sudah hilang), muncul dialog **`"Sudah tidak ada di HP"`** yang menjelaskan file tidak perlu dihapus lagi dan salinannya tetap aman di Telegram.
  - Pada pilihan campuran, catatan memisahkan jumlah file yang memang sudah tidak ada di HP dan foto yang belum tersinkron.
- **Perbaikan posisi teks tanggal agar tidak menutupi tombol `"Pilih"` (`MainActivity.kt`)**:
  - Header tanggal kini membatasi teks tanggal 1 baris (`ellipsize END`) dengan jarak aman ke tombol `"Pilih"` / `"Batal"`.
  - Petunjuk tanggal mengambang (`scrollDatePill`) tetap di kanan atas dengan jarak vertikal aman (`topMargin = 46dp`) sehingga tidak menumpuk di atas tombol `"Pilih"` pada baris header tanggal.
- **Desain ulang & status UX tombol HD pada preview foto Telegram (`Preview.kt`)**:
  - Pill HD dipindahkan ke area mengambang rapi di tengah tepat di atas dock bawah sehingga `topBar` tetap bersih.
  - Kini memiliki 3 status jelas: **`HD • Unduh Asli (ukuran)`** (belum terunduh), **`Mengunduh HD... (ukuran)`** (sedang proses), dan **`✓ HD Terunduh • ukuran`** (hijau, tersimpan di cache).
  - Subjudul atas juga menampilkan status **`Preview hemat`** vs **`Asli terunduh`**.

## Patch v52 — hotfix v51

- **Fix compile error `MainActivity.kt:496`** (`Type checking has run into a recursive problem`):
  - Mengubah `photoAdapter.notifyDataSetChanged()` di dalam `photoAdapter` menjadi `notifyDataSetChanged()` dan menambahkan tipe eksplisit pada deklarasi `photoAdapter`.
  - Termasuk seluruh fitur **Patch v51** (`Urut: Terbesar`, tombol `"Pilih"`/`"Batal"` di header tanggal, total ukuran di bar mode pilih, dan ringkasan hasil `"Kosongkan ruang HP"`).

## Patch v51

- **Urutkan berdasarkan ukuran (`Terbesar → Terkecil`) (`MainActivity.kt`)**:
  - Chip toggle baru **`Urut: Terbaru` / `Urut: Terbesar`** untuk langsung melihat foto berukuran paling besar di paling atas.
- **Tombol `"Pilih"` / `"Batal"` di setiap header tanggal (`MainActivity.kt`)**:
  - Satu ketuk di samping header tanggal (mis. `Senin, 21 Des 2026`) untuk langsung mencentang/membatalkan seluruh foto pada tanggal tersebut.
- **Total ukuran di bar mode pilih (`MainActivity.kt`)**:
  - Bar atas mode pilih kini menampilkan **`X dipilih • YY MB`**.
- **Ringkasan hasil setelah "Kosongkan ruang HP" (`Menu.kt`, `SettingsActivity.kt`)**:
  - Menampilkan jumlah foto yang dihapus dan total ruang yang berhasil dihemat: **`"X foto dihapus dari HP • Hemat YY MB • Salinan Telegram aman"`**.

## Patch v50 (gabungan v49 + v50)

- Cegah duplikat muncul kembali di `done` saat tertaut ulang (`SyncWorker.kt`), konfirmasi status `Index Telegram diperbarui` di `cleanDuplicates()` (`Menu.kt`), dan tampilkan kembali ukuran cache secara asinkron di Setelan (`SettingsActivity.kt`).

## Patch v42–v48

- Deteksi akurat **Foto Mirip (WA vs Asli)** termasuk `Screenshots` (`MAE 32×32`), petunjuk tanggal kanan atas lengkap (hari + tanggal), fallback **BigDataCloud** + **Nominatim** untuk lokasi, fix crash Setelan, pratinjau visual duplikat Telegram, dan fix `Index.restoreDetailed()`.
