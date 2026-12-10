# Kasir & Stok UMKM 2.0 Cloud — Android

Proyek Android Studio (Java + WebView lokal) dengan API Python/SQLite pusat. **Ini source code, bukan APK yang sudah dikompilasi, dan bukan layanan cloud yang sudah aktif.** Tidak ada akun/login pengguna; satu kode koneksi privat per usaha dipasang pada setiap HP. Semua HP membaca dan menyimpan ke server yang sama. Data transaksi tidak disimpan sebagai database lokal di HP. Internet wajib untuk perubahan. Tampilan terakhir di memori bisa tertinggal bila offline; status offline ditampilkan.

## 1. Aktifkan server online (satu kali)

Siapkan VPS/server Linux dengan Docker Compose, domain dan HTTPS valid. Server hanya memerlukan satu instance dan disk persisten. Salin folder `server/` ke server. Dari folder tersebut:

```sh
cp .env.example .env
python3 -c 'import secrets; print(secrets.token_urlsafe(32))'
```

Ganti isi `KASIR_KEY` di `.env` dengan hasil acak (jangan pakai contoh). Jalankan:

```sh
docker compose up -d --build
curl http://127.0.0.1:8080/health
```

Atur reverse proxy HTTPS (misalnya Caddy/Nginx) agar domain pribadi meneruskan ke `127.0.0.1:8080`. Contoh Caddyfile jika Caddy dipasang langsung di host:

```
kasir.domainanda.id {
    reverse_proxy 127.0.0.1:8080
}
```

Ganti domain contoh, arahkan DNS ke VPS, izinkan port 80/443 sesuai konfigurasi HTTPS. Jangan buka port backend 8080 ke internet. Gunakan satu instance, satu volume `kasir_data` yang persisten; jangan hapus volume dengan `docker compose down -v`. Biaya domain/hosting di luar paket ini. Tidak ada akun hosting yang dibuat otomatis.

## 2. Buat APK Android

Opsi Android Studio: buka folder proyek (berisi `settings.gradle`), gunakan JDK 17 dan instal SDK Android API 35, sync Gradle, kemudian Build > Build APK(s) atau jalankan Gradle 8.9: `gradle assembleDebug`. File hasil ada di `app/build/outputs/apk/debug/app-debug.apk`. Minimum Android 8 (API 26). Untuk distribusi tetap, gunakan release signing key milik sendiri, simpan dengan aman; APK debug hanya untuk uji coba. Android SDK/Gradle tidak tersedia pada lingkungan pembuat paket, jadi build belum diverifikasi.

Opsi GitHub Actions: unggah isi folder proyek ke repositori privat GitHub (termasuk folder tersembunyi `.github`). Jangan unggah `.env`, kunci bank, atau database. Buka Actions > Build Android APK > Run workflow; setelah build sukses unduh artifact `Kasir-Stok-Android-debug`. APK debug dari runner baru mungkin memiliki tanda tangan berbeda, sehingga pembaruan lintas build bisa membutuhkan uninstall. Gunakan signing release yang konsisten untuk produksi.

## 3. Hubungkan semua HP

1. Instal APK hasil build. Izinkan instalasi dari sumber yang digunakan hanya bila diperlukan.
2. Pada layar Koneksi database online, isi alamat HTTPS server (tanpa path) dan kode `KASIR_KEY` yang sama di semua HP. Tidak perlu daftar atau login setiap hari.
3. Setelah terhubung, isi pengaturan usaha, varian, resep, harga, stok awal dan produksi. Jika memiliki cadangan JSON versi lama, impor melalui Lainnya > Pulihkan cadangan **sebelum perubahan pertama pada server baru** (versi database 0). Impor mengubah data untuk semua HP; jangan impor ulang jika server sudah dipakai.
4. Gunakan menu Kasir, Stok, Produksi, Pengeluaran, Laporan. Laporan dapat disimpan sebagai XLSX atau dibagikan ke aplikasi Google Sheets/Drive/Excel; tidak ada sinkronisasi Google Sheets langsung. Cetak melalui layanan cetak Android yang kompatibel, termasuk printer yang didukung layanan tersebut. Printer Bluetooth ESC/POS langsung belum tersedia.

## 4. Konsistensi data

Server SQLite merupakan satu sumber data. Aplikasi memuat data ketika pindah menu, serta mengecek otomatis tiap 15 detik pada Beranda/Laporan saat terlihat. Tombol Muat ulang tersedia. Form transaksi menyimpan snapshot dengan nomor versi; server melakukan pemeriksaan dan perubahan dalam satu transaksi SQLite `BEGIN IMMEDIATE`. Bila dua perangkat mencoba perubahan berdasarkan versi sama, hanya satu diterima, lainnya diminta memuat data terbaru. Tidak ada perubahan offline yang antre. Setiap permintaan memiliki ID unik; jika respons hilang, Muat ulang memeriksa hasil dan mencegah permintaan yang belum diterima masuk belakangan. Selalu cek riwayat dan konfirmasi merchant sebelum mengulang pembayaran/penjualan.

Model snapshot JSON dengan CAS ini cocok untuk pilot toko kecil, bukan sistem skala besar. API membatasi permintaan 16 MiB dan mengirim seluruh snapshot; untuk volume besar migrasikan ke tabel SQL per transaksi, otorisasi per perangkat/peran, dan endpoint server-side khusus setiap operasi. Kode koneksi memberi hak baca/tulis penuh; semua perangkat tepercaya. Tidak ada audit identitas karyawan, dan validasi server bersifat struktural, bukan perhitungan bisnis menyeluruh. Jangan publikasikan kode, gunakan TLS, batasi perangkat, dan rotasi kode bila bocor. Saat mengganti kode, selesaikan dulu semua transaksi yang statusnya belum pasti dan atur ulang kode pada setiap HP. Kode koneksi tersimpan di preferensi privat Android, bukan akun pengguna. Waktu transaksi saat ini mengikuti jam perangkat; sinkronkan waktu HP.

## 5. QRIS

QRIS lintas bank dicatat sebagai metode pembayaran dan referensi; kasir memeriksa pembayaran pada perangkat merchant sebelum menyimpan transaksi. Tidak menagih atau menerima notifikasi bank otomatis. Integrasi dinamis membutuhkan kontrak/akun merchant dan API resmi bank/PJP, backend webhook terverifikasi dan pengujian sandbox. Jangan masukkan secret bank pada aplikasi Android.

## 6. Cadangan

Database memakai volume persisten dan WAL. Untuk backup konsisten di server, dari folder `server/` jalankan:

```sh
docker compose exec -T kasir python -c "import sqlite3; s=sqlite3.connect('/data/kasir.sqlite3'); d=sqlite3.connect('/tmp/kasir-backup.sqlite3'); s.backup(d); d.close(); s.close()"
docker compose cp kasir:/tmp/kasir-backup.sqlite3 ./kasir-backup.sqlite3
```

Simpan salinan di lokasi privat terpisah dan uji pemulihan. Cadangan JSON dari aplikasi tersedia untuk migrasi database baru, bukan pengganti backup SQLite yang menyertakan versi dan status permintaan. Cadangan server harus dikelola oleh operator; tidak ada penjadwalan backup otomatis dalam paket.

## 7. Pengujian

`cd server && python -m unittest -v test_server.py`: 3 test integrasi HTTP lulus, mencakup kode koneksi, persistensi database, dua perangkat menjual satu stok, replay request, resolusi request, penolakan stok negatif. JavaScript aplikasi lulus `node --check`. Build APK, koneksi HTTPS server publik, antarmuka perangkat Android, printer dan pembayaran bank belum diuji langsung.
