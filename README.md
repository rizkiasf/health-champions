# Health Champions

**Lomba langkah harian bareng teman, ditemani karakter berbulu yang menggemaskan.**

Health Champions adalah aplikasi Android untuk berlomba siapa yang paling banyak melangkah setiap hari bersama teman-temanmu. Langkahmu dihitung otomatis dari sensor pendeteksi langkah bawaan HP, peringkat harian diperbarui sendiri, dan karakter plush berbulu 3D pilihanmu menemanimu di layar utama — merayakan saat kamu jadi juara, menyemangati saat kamu tertinggal.

![Beranda Health Champions](screenshots/beranda.png)

## Fitur

### Lomba langkah harian
- Sensor langkah bawaan HP (step counter + step detector) — langkah bertambah langsung per langkah, tetap terhitung saat aplikasi tertutup, reset otomatis tengah malam.
- Peringkat harian antar teman, podium juara, riwayat 7 hari, streak target (bawaan 10.000 langkah, bisa diatur).
- Jarak dan kalori perkiraan dari langkahmu.
- Tombol **Ingatkan** untuk menyemangati teman yang masih tertinggal, lengkap dengan notifikasi di HP-nya.
- Sinkronisasi sepenuhnya otomatis, tanpa tombol sinkron.

### Karakter berbulu 3D
- 14 karakter plush berbulu yang bisa dipilih: Dino, Mimi si Kucing, Panda, Rubi si Rubah, Pingu si Penguin, Koko si Beruang, Momo si Hamster, Kala si Koala, Nara si Kelinci, Raka si Rakun, Oti si Berang-berang Pink, Milo si Kucing, Lala si Alpaka, dan Yuki si Rubah Salju — semuanya memakai sepatu lari.
- Karakter diam dengan tenang dan bergerak sekali saat diketuk, ekspresinya berubah mengikuti keadaanmu.
- Kumpulkan **poin** dari menambah teman dan peringkat harian, lalu tukar dengan karakter baru di **Shop**.

![Karakter baru v1.18: Oti, Milo, Lala, Yuki](screenshots/karakter-baru.png)

### Teman dan chat
- Halaman **Teman** seperti aplikasi chat: daftar percakapan temanmu rapi dalam satu layar.
- Tambah teman lewat kode undangan (ada di **Profil**) atau **scan QR** — cukup arahkan kamera ke QR temanmu.
- **Chat live antar teman**: kirim teks, foto, dan stiker karakter dengan banyak ekspresi menggemaskan.
- **Hapus pertemanan** lewat menu titik tiga di chat, dengan konfirmasi nama teman.

![Halaman Teman seperti aplikasi chat](screenshots/teman.png)
- Notifikasi pesan dan pengingat yang cepat lewat Firebase Cloud Messaging, dengan layanan latar belakang sebagai cadangan.

### Kebiasaan sehat lain
- **Air minum**: ketuk gelas setiap minum, target harian, dan lomba bareng teman.
- **Tidur**: catat jam tidur dan bangun, jaga keteraturan istirahatmu.
- **Tantangan mingguan** berhadiah poin dan **lencana pencapaian** yang bisa dikoleksi di Profil.

### Kartu bagikan
- Satu ketuk menghasilkan kartu gambar yang rapi dan lucu — **langkah dan peringkatmu tampil menonjol**, karaktermu bergaya sesuai peringkat, lengkap dengan jarak, kalori, dan daftar peringkat teman — siap dibagikan ke WhatsApp dan media sosial.

| Aktivitas | Profil | Pengaturan | Kartu Bagikan |
|---|---|---|---|
| ![Aktivitas](screenshots/aktivitas.png) | ![Profil](screenshots/profil.png) | ![Pengaturan](screenshots/pengaturan.png) | ![Kartu Bagikan](screenshots/kartu-bagikan.png) |

## Download dan instal

APK terbaru tersedia di halaman **[Releases](../../releases)** repo ini.

1. Buka halaman Releases, unduh berkas `HealthChampions-vX.Y.apk` versi terbaru.
2. Ketuk berkas APK di HP untuk memasang. Karena aplikasi ini belum ada di Google Play Store, Android/Xiaomi akan menampilkan pemindaian keamanan dan peringatan aplikasi dari luar Play Store — itu wajar untuk APK yang dipasang langsung. Izinkan instal dari browser/file manager bila diminta, lalu pilih tetap pasang.
3. Buka aplikasi dan izinkan **Aktivitas Fisik** saat diminta — izin ini yang membuat sensor langkah HP bisa dibaca.
4. Daftar akun, pilih karaktermu, lalu ajak teman lewat kode undangan di **Profil** atau scan QR.

Update berikutnya juga diumumkan di dalam aplikasi; pasang APK baru menimpa versi lama, login dan datamu tetap aman. Jangan uninstall atau hapus data aplikasi bila tidak ingin kehilangan data lokal seperti poin.

### Syarat
- Android 8.0 (API 26) atau lebih baru.
- HP dengan sensor pendeteksi langkah bawaan untuk hitungan langkah otomatis (hampir semua HP modern punya). Tanpa sensor, aplikasi tetap bisa dicoba lewat Mode Demo.
- Koneksi internet untuk akun, peringkat teman, dan chat.

## Cara pakai singkat

- **Beranda**: karaktermu, langkah hari ini, target, dan peringkat bersama teman. Ketuk karaktermu untuk melihatnya bergerak.
- **Peringkat**: podium dan urutan lengkap hari ini.
- **Teman**: daftar chat seperti aplikasi pesan, tambah teman (kode undangan di Profil/scan QR), hapus pertemanan di menu titik tiga chat, dan ingatkan teman yang tertinggal.
- **Aktivitas**: air minum, tidur, tantangan mingguan, dan lencana.
- **Profil**: kode undanganmu, poin, Shop karakter, pilih karakter, dan tombol Pengaturan.
- Login cukup sekali — sesi tersimpan sampai kamu menekan Logout.

## Teknologi

- **Android**: Kotlin, framework Android polos tanpa AndroidX, tampilan digambar programatis, ikon gambar raster 3D, font Nunito.
- **Backend**: PHP + SQLite (mode WAL) di hosting sendiri — akun dengan kata sandi ter-hash, token sesi ter-hash, prepared statement, rate limit login, dan anti-curang dasar untuk langkah.
- **Notifikasi**: Firebase Cloud Messaging (FCM HTTP v1) untuk push instan chat dan pengingat, ditambah layanan latar belakang dan polling sebagai cadangan.
- **QR**: ZXing untuk membuat dan memindai QR teman.

## Privasi data

- Data yang disimpan: akun (nama tampilan, nama pengguna, kata sandi ter-hash — bukan kata sandi asli), langkah harian, air minum, tidur, daftar teman, serta pesan dan foto chat yang kamu kirim ke teman.
- Data langkah dan kebiasaan hanya terlihat oleh teman yang sudah kamu tambahkan, untuk keperluan peringkat.
- Foto chat disimpan di server agar bisa diterima temanmu; jangan kirim foto yang tidak ingin kamu bagikan.
- Poin dan kepemilikan karakter Shop tersimpan lokal di HP.
- Aplikasi ini pencatat dan penyemangat kebiasaan sehat, bukan alat medis dan tidak memberi diagnosis.

## Status pengembangan

Health Champions dikembangkan aktif dan masih dalam tahap pengujian bersama pengguna awal. Versi terbaru dan catatan perubahannya ada di halaman Releases. Aplikasi belum tersedia di Google Play Store; untuk saat ini distribusi lewat APK di Releases dan website pengembang.

Masukan dan laporan bug sangat diterima lewat Issues repo ini — sertakan versi aplikasi (terlihat di Profil) dan tangkapan layar bila ada.

## Lisensi

Hak Cipta (c) 2027 Rizki Ashari. Seluruh hak dilindungi.

Repo ini berlisensi proprietari, bukan open source. Kode dan asetnya boleh dilihat untuk belajar dan portofolio, dan aplikasinya boleh diunduh dari halaman Releases untuk dipakai pribadi. Menyalin, mengubah, mendistribusikan, atau memakai kode, aset, karakter, maupun nama Health Champions untuk keperluan lain — apalagi komersial — memerlukan izin tertulis dari pemilik. Ketentuan lengkapnya ada di berkas [LICENSE](LICENSE). Perangkat lunak pihak ketiga di repo ini (Firebase, ZXing, font Nunito) tetap tunduk pada lisensi masing-masing.

## Jajan Kopi

Health Champions gratis dipakai. Kalau aplikasi ini membantumu lebih rajin bergerak dan kamu ingin ikut mendukung pengembangannya, kamu boleh mentraktir kopi untuk pengembang lewat QRIS di bawah ini, seikhlasnya.

![QRIS Nearu Shop](qris-nearu-shop.png)

Scan pakai aplikasi pembayaran apa saja yang mendukung QRIS (DANA, OVO, GoPay, m-banking, dan lainnya), lalu isi nominal sesukamu. Pastikan nama penerima yang muncul adalah **Nearu Shop** sebelum membayar.

Terima kasih banyak atas dukungannya. Setiap jajan kopi yang masuk dipakai untuk mengembangkan Health Champions, misalnya biaya server dan waktu pengembangan fitur baru.
