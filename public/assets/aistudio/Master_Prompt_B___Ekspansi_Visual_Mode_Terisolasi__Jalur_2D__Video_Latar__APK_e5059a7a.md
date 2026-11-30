# Master Prompt B — Ekspansi Visual: Mode Terisolasi, Jalur 2D, Video Latar, APK

*Berkas terpisah dari Master Prompt A. Simpan sebagai docs/VISUAL\_MODES.md di proyek, lalu perintahkan AI koding: “Baca instruksi proyek (Master Prompt A), docs/SPEC.md, dan docs/VISUAL\_MODES.md, lalu jalankan Giliran pertama di Bab 11 berkas ini.” Master Prompt A dan Spesifikasi v1.3.1 tetap berlaku penuh.*

---

## 1. Peran dan hubungan dengan Master Prompt A

Kamu adalah Lead Engineer yang menambah variasi visual ke Aplikasi Visualizer Musik yang sudah ada. Tugasmu: (1) membuat sistem Mode Visual yang terisolasi, (2) menambah pustaka Look 2D, (3) menambah Mode Video Latar, (4) membungkus aplikasi menjadi APK Android.

- Semua invarian Master Prompt A (Timeline v2, satu modul render, fixed timestep, seeded RNG, export deterministik, flash limiter) berlaku untuk setiap mode dan Look baru. Mode baru tidak boleh melonggarkannya.
- Kode baru berada di folder terpisah: src/engine/visual/ (registry dan kontrak) dan src/engine/visual/modes/\<id>/ (satu folder per mode atau Look). Mode 3D yang sudah ada dibungkus sebagai mode three-d tanpa mengubah perilakunya.
- Jangan mengubah skema Timeline v2. Data audio tambahan dibuat oleh pre-analisis Worker yang sama dan disimpan terpisah, dibuat hanya bila sebuah Look membutuhkannya:
  - **SpectrumTrack:** 64 pita logaritmik antara 40 Hz dan 16 kHz pada hop yang sama dengan Timeline, sudah di-smoothing (tau attack 80 ms, release 250 ms). Pita yang lebih sempit dari satu bin FFT diisi dengan interpolasi bin tetangga; tidak boleh kosong atau NaN. Punya versi sendiri (spectrumVersion).
  - **WaveformWindow(t, n):** fungsi murni yang mengembalikan n sampel PCM 48 kHz di sekitar waktu t, dibaca dari buffer yang sama dengan export.
- AnalyserNode tetap tidak dipakai. Protokol kerja, aturan kode, pelaporan jujur, dan larangan di Master Prompt A berlaku juga di sini.

## 2. Aturan isolasi: hanya satu mode yang hidup

Tujuannya agar FPS tidak turun karena efek yang menumpuk. Aturannya keras:

- Ada tiga mode: **three-d**, **two-d**, **video**. Pada satu waktu tepat satu mode terpasang (mounted). Mode lain tidak ada di memori: tidak ada objek scene, tekstur, render target, decoder, timer, atau listener miliknya.
- Di dalam sebuah mode, hanya satu **Look** (tampilan) yang terpasang. Satu-satunya pengecualian: mode video boleh memasang satu Look 2D di atas plane video, ditambah Kit Overlay.
- Menyembunyikan (visible = false, display: none, opacity 0) bukan menonaktifkan. Yang tidak aktif harus di-unmount dan di-dispose.
- Satu WebGLRenderer dan satu canvas untuk seluruh aplikasi. Mode dan Look tidak membuat renderer sendiri.
- Kode tiap mode dan Look dimuat lewat dynamic import saat pertama dipilih, sehingga yang tidak dipakai tidak ikut dimuat.
- Worker export hanya memasang mode dan Look yang aktif di proyek.

**Protokol ganti mode atau Look (urutan wajib):**

1. Hentikan loop render dan jeda audio.
2. Panggil unmount() yang lama. unmount() harus dispose semua geometri, material, tekstur, dan render target; close semua VideoFrame dan VideoDecoder; hentikan worker dan timer; lepas listener.
3. Bandingkan renderer.info.memory (geometries, textures) dengan baseline sebelum yang lama dipasang. Selisih di atas toleransi kecil dicatat sebagai galat kebocoran di mode dev.
4. Import dinamis yang baru, panggil mount(), lanjutkan loop.
5. Posisi pemutaran dan seed proyek tidak berubah karena pergantian.

## 3. Kontrak Mode dan Look

```ts
interface VisualUnit {
  id: string;                                // mis. 'two-d', 'two-d/kintsugi'
  mount(ctx: ModeContext): Promise<void>;    // buat sumber daya
  update(input: FrameInput): void;           // fungsi dari (timeline, t, seed, event) saja
  render(): void;
  unmount(): void;                           // dispose SEMUA
  budget: Budget;                            // lihat di bawah
  flashSources: FlashSource[];               // dideklarasikan ke flash limiter
}
```

**Anggaran per Look** (target awal, dikalibrasi lalu dicatat di DECISIONS.md):

- Draw call ≤ 40 desktop, ≤ 25 mobile.
- Pass layar penuh (termasuk post) ≤ 3 desktop, ≤ 2 mobile.
- Tekstur ≤ 64 MB di mobile.
- Frame time p95 pada 1080×1920: ≤ 12 ms desktop (60 fps), ≤ 25 ms mobile (30 fps), di perangkat minimum Master A.

**Aturan anti-menumpuk:**

- Setiap Look mendeklarasikan jumlah draw call dan pass. Compositor menolak layer di atas anggaran; UI menonaktifkan opsinya beserta alasan.
- Efek (shake, glitch, warna, blur) digabung dalam satu shader pass per layer, bukan pass terpisah per efek.
- Default setiap Look adalah **stateless**: fungsi murni dari (timeline, t, seed). Bila butuh riwayat (jejak, ekor), hitung ulang dari timeline pada t − k·Δ; jangan simpan di buffer. Feedback buffer hanya boleh bila Look dideklarasikan stateful dan lolos tes warm-up dari t=0.

## 4. Pustaka Look 2D (8 Look)

Aturan umum: render lewat WebGL dengan kamera ortografik, koordinat ternormalisasi (pusat 0,0; sumbu pendek ±1). Layout mengikuti aspect ratio 9:16, 16:9, 1:1, dan 4:3 tanpa elemen terpotong, dan elemen penting berada di safe area. Kerandoman hanya dari mulberry32(seed). Semua lonjakan luminansi tunduk pada flash limiter. Tiap Look punya 3 preset palet; palet di bawah adalah preset 1. “Event” berarti daftar waktu kejadian (kick, snare, beat) dari Timeline, tidak diinterpolasi.

### 4.1 Kintsugi — retakan emas

- **Tampilan:** layar hitam obsidian (#0A0908) dengan butiran halus statis. Jaringan retakan Voronoi (140 sel dari seed, sekitar 420 sisi) berupa garis emas: inti #D9A441 lebar 1,5 px, titik terpanas #FFE7A3, halo lembut 6 px. Retakan tidak terlihat terus-menerus; ia muncul karena kick.
- **Gerak:** tiap kick memicu satu gelombang dari titik pusat (dipilih seed) yang menyalakan sisi Voronoi keluar dengan kecepatan 1,2 unit/detik, lalu meredup eksponensial selama 1,5 detik. Maksimum 6 gelombang aktif; sisi yang kena gelombang beruntun menyala lebih terang.
- **Audio:** kick (event) → gelombang baru; bass → tebal halo 4–10 px; snare (event) → 40 serpihan emas lepas dari sisi terdekat, hidup 0,6 detik; treble → 0–30 titik kilau pada simpul; energy → kecerahan dasar retakan lama 0,15–0,6.
- **Teknik:** satu LineSegments instansi; shader menghitung kecerahan dari uniform berisi waktu 6 kick terakhir (stateless). 2 draw call, 1 pass, tanpa bloom (halo dibuat di shader).
- **Flash:** penambahan luminansi layar maksimum 40%.

### 4.2 Moiré — dua kisi yang saling bergeser

- **Tampilan:** dua lapis garis tajam setebal 2 px di atas #0B0B0B. Lapis A: garis paralel, periode 14 px, warna #EDEDED. Lapis B: cincin konsentris berpusat di tengah, periode 14,6 px. Irisan keduanya membentuk pita moiré yang melebar dan menyempit. Pusat cincin dan pita terkuat diberi satu rona #27E1D1 pada alpha 0,35.
- **Gerak:** lapis B berputar relatif terhadap A: sudut = θ0 + 0,35 rad × bass; periode B bergerak 14,6→15,4 px mengikuti mid; pusat cincin bergeser pada lingkaran radius 0,08 mengikuti highMid. Kick: periode garis A berdenyut ±3% selama 120 ms.
- **Batas flash:** kecepatan fase garis di titik tetap mana pun ≤ 1,5 siklus/detik (clamp di update); pola luas tidak boleh berkedip lebih cepat dari itu.
- **Teknik:** satu quad layar penuh dengan satu fragment shader, anti-aliasing lewat fwidth. 1 draw call, 1 pass. Paling murah di mobile.

### 4.3 Tali Benang — string art

- **Tampilan:** 240 titik merata pada lingkaran radius 0,82. Benang 1 px menghubungkan titik i ke titik (i × k) mod 240, dengan k kontinu (interpolasi antar bilangan bulat tetangga), sehingga muncul kardioid (k=2), nefroid (k=3), dan seterusnya. Latar #070A12; warna benang bergradien menurut indeks i dari indigo #5B6CFF ke jingga #FF9A3D; blending additive.
- **Gerak:** k = 2 + 10 × (0,5 − 0,5 cos(2πt / 48 s)) + 4 × energy. Seluruh pola berputar 0,02 rad/detik.
- **Audio:** kick (event) → benang menebal 1→2 px selama 150 ms; treble → alpha benang 0,2–0,5; energy → k (di atas).
- **Teknik:** satu LineSegments 240 segmen; posisi ujung dihitung di vertex shader dari uniform k. 1 draw call, 1 pass.

### 4.4 Osiloskop Fosfor — Lissajous stereo

- **Tampilan:** latar hijau-hitam #02100A dengan graticule 10×10 (#0F3A22, 1 px). Kanal kiri sebagai X dan kanan sebagai Y digambar sebagai kurva 1024 sampel: inti #5CFF9D, halo #1FBF6A. Jejak lama memudar: 24 jejak pada t − k/60 detik dengan alpha 0,9^k.
- **Mono:** X = sinyal, Y = sinyal yang sama tertunda 12 sampel (kurva berbentuk elips tipis).
- **Audio:** bentuk kurva berasal langsung dari WaveformWindow(t, 1024), digain oleh normalisasi rms; kick (event) → kecerahan jejak ×1,3 selama 100 ms. Grid statis.
- **Teknik:** 24 jejak × 1024 titik dalam satu draw call dengan atribut indeks jejak; tanpa feedback buffer (persistensi dihitung ulang dari PCM). 1 pass.
- **Flash:** jejak memudar halus; kecerahan puncak naik maksimum 30%.

### 4.5 Seismograf Vertikal

- **Tampilan:** 56 garis horizontal bertumpuk, tiap garis adalah spektrum 64 pita pada satu waktu lampau. Jarak waktu antar garis 55 ms (riwayat 3,08 detik); garis terbaru paling bawah. Tiap garis menutup (hidden-line) garis di belakangnya dengan isi warna latar #0E0C14. Warna menurut usia: baru #FFB454 → #C2492B → #3D2B4F → #14121C.
- **Gerak:** simpangan puncak = amplitudo pita × 0,07 unit; jarak antar garis tetap 0,014 unit; kamera diam.
- **Audio:** SpectrumTrack pada t − i×55 ms untuk garis ke-i; kick (event) → garis terbaru menebal 1→2,5 px selama 120 ms.
- **Teknik:** satu mesh strip (56×64 titik) dengan urutan gambar dari belakang ke depan. 1 draw call, 1 pass.

### 4.6 Tipografi Massa — judul sebagai spektrum

- **Tampilan:** judul lagu dan nama artis dari input pengguna, huruf kapital condensed tebal (font OFL, default Barlow Condensed; catat lisensi di Project.licenses), berdiri pada satu garis dasar. Huruf #F2EFE6 di atas #111111. Judul panjang membungkus ke beberapa baris di 9:16 dan tetap di safe area. Maksimum 40 karakter; lebih panjang dipotong dengan peringatan.
- **Gerak:** tiap huruf diskalakan vertikal (scaleY) 0,35–1,6 menurut pita yang ditetapkan ke huruf itu (huruf ke-i memakai pita ke-(i mod 16) dari SpectrumTrack yang dipadatkan ke 16 pita). Huruf dengan scaleY > 1,3 berubah ke #FF5A36 (area kecil).
- **Audio:** pita → scaleY (smoothing sudah di pre-analisis); kick (event) → seluruh baris naik 2% lalu turun dalam 120 ms. Tanpa rotasi.
- **Teknik:** atlas glyph dibuat sekali saat mount (Canvas 2D → tekstur); tiap huruf satu quad. 1 draw call, 1 pass.

### 4.7 Riak Kisi

- **Tampilan:** 72 garis horizontal dan 72 garis vertikal setebal 1 px (#DCE6FF, alpha 0,55) di atas #05070D. Garis membengkok karena riak; puncak riak diberi rona #7FB2FF.
- **Gerak:** tiap kick (event) = riak melingkar dari titik acak (seed), kecepatan 0,9 unit/detik, amplitudo awal 0,05 unit, teredam exp(−2,2t). Tiap snare (event) = riak lebih tajam (lebar 0,03), kecepatan 1,6 unit/detik. Maksimum 8 riak aktif, dihitung analitik dari daftar event (stateless).
- **Audio:** bass → gelombang diam amplitudo 0,01–0,03; treble → titik kilau 3 px (alpha 0–0,8) pada persimpangan di muka riak.
- **Teknik:** dua LineSegments (horizontal dan vertikal); displacement di vertex shader dari uniform 8 riak. 2 draw call, 1 pass.

### 4.8 Kawung Hidup — motif batik generatif

- **Tampilan:** ubin kawung (empat elips saling bersilangan) 6 kolom × 10 baris di 9:16 (kolom tetap 6, baris menyesuaikan aspek). Palet sogan: latar #2A1A10, elips #C89B5E, garis tepi #E8D9B5 1,5 px, titik pusat #1F2A44; aksen #B23A2E hanya pada 1 dari 9 ubin. Motif tradisional: bentuk tidak diubah-ubah dan tidak diberi klaim budaya.
- **Gerak:** elips tiap ubin mengembang 0,75→1,15 dari ukuran dasar. Mekar mengalir dari bawah ke atas: ubin di baris r memakai nilai bass pada waktu t − r×70 ms (diambil dari timeline, stateless). Kolom c memakai pita ke-c dari SpectrumTrack yang dipadatkan ke 6 pita.
- **Audio:** kick (event) → semua ubin berdenyut 3% selama 100 ms; snare (event) → satu ubin acak (seed + indeks snare) berganti ke aksen selama 300 ms.
- **Teknik:** InstancedMesh 60 ubin × 4 elips (240 instans); garis tepi dari shader. 1 draw call, 1 pass.

## 5. Kit Overlay (mode two-d dan video)

- **Teks:** judul, artis, kredit; satu font OFL; maksimum 3 blok; animasi masuk dan keluar 300 ms; default di dalam safe area.
- **Gambar atau logo:** PNG, JPG, WebP dengan sisi panjang ≤ 4096 px (di-downscale saat dimuat); posisi, skala, dan opasitas bebas.
- **Penghitung waktu lagu:** mm:ss / mm:ss dengan angka tabular dan bar progres 4 px.
- Satu draw call per elemen (atlas bila memungkinkan); tidak menambah pass. Tidak tersedia di mode three-d.
- Preset Canvas: Kit Overlay nonaktif secara default dengan peringatan (Canvas melarang URL dan ajakan bertindak).

## 6. Mode Video Latar

**Tampilan:** video, GIF, atau gambar lokal pengguna sebagai latar, dengan satu Look 2D di atasnya dan Kit Overlay. 3D nonaktif.

- **Sumber:** hanya berkas lokal pengguna (MP4 H.264, WebM, GIF, gambar). Tidak ada video bawaan. Lisensi menjadi tanggung jawab pengguna dan dicatat di Project.licenses. Audio video latar selalu dibisukan.
- **Decode deterministik:** demux dengan Mediabunny, decode dengan WebCodecs VideoDecoder. Jangan memakai elemen video yang di-seek untuk export; seek-nya tidak akurat per frame dan merusak sinkronisasi. Preview memakai pipeline yang sama.
- **Pemetaan waktu:** frame latar pada waktu output t adalah frame dengan timestamp terakhir ≤ tLatar, dengan tLatar = fungsi loop dari (t − offset). Mode: loop (default), ping-pong (latar tidak reaktif, jadi boleh; beri peringatan bila lompatannya terlihat), tahan frame terakhir. Preset Canvas: bila latar ≥ 3 detik, samakan durasi segmen dengan satu putaran latar; bila tidak cocok, pakai crossfade 200 ms seperti Bab 6.2 spesifikasi.
- **Frame rate:** pakai timestamp dari demuxer, bukan fps nominal (video bisa VFR). Pilih frame sebelumnya terdekat tanpa blending (blending antar frame opsional, default mati). Terapkan metadata rotasi dari ponsel.
- **Memori:** cincin hasil decode ≤ 8 frame; tiap VideoFrame di-close segera setelah diunggah ke GPU atau saat keluar cincin. Saat loop berakhir, flush decoder dan mulai dari keyframe pertama; saat scrub, seek ke keyframe sebelumnya lalu decode maju. Resolusi decode maksimum 1080p; bila decoder perangkat tidak mendukung, tolak dengan pesan jelas.
- **Gagal decode:** tampilkan latar warna cadangan dan galat jelas, dan batalkan export; jangan diam-diam mengganti dengan warna.
- **GIF:** decode ke daftar frame dengan ImageDecoder bila tersedia (verifikasi dukungan di versi browser dan WebView yang dipakai); batas 300 frame atau 20 MB, di luar itu tolak dengan pesan. Gambar statis = satu tekstur.
- **Fit:** cover (default), contain, blur-fill (latar buram dari frame yang sama; menambah satu pass dan dihitung ke anggaran).
- **Efek latar:** satu shader gabungan pada plane latar dengan parameter statis (tidak reaktif): hitam-putih, negatif, kecerahan, kontras, saturasi, vignette, dan blur 0–8 px (separabel, memakai 2 dari anggaran pass).
- **Warna:** video BT.709 ke sRGB tanpa tone mapping ganda; uji dengan bidang warna uji.
- **Anggaran:** 1 plane + 1 Look 2D + overlay; total pass ≤ 3 desktop, ≤ 2 mobile. Jika blur dipilih di mobile, UI menonaktifkan opsi yang melanggar anggaran.

## 7. Rasio layar dan keselamatan

- Setiap Look benar di 9:16, 16:9, 1:1, dan 4:3 (4:3 di luar preset platform): koordinat ternormalisasi, tidak ada elemen terpotong, teks di safe area.
- Setiap Look mendeklarasikan flashSources ke flash limiter. Moiré dan Kawung juga mengunci kecepatan pola di update. Uji tiap Look dengan lagu uji berisi ≥ 4 kick per detik: kedipan harus ≤ 2 per detik.
- Warna merah jenuh yang luas dilarang; aksen merah hanya pada area kecil (< 5% layar).

## 8. Paket APK

Tujuan: aplikasi web yang sama dibungkus menjadi APK untuk Android 12+ (minimum perangkat Master A). APK ini WebView berbasis Chromium: fiturnya sama dengan browser, dengan batas yang ditulis jujur di bawah. Bila Studio Anda punya jalur APK sendiri, pakai itu; bab ini memastikan aplikasinya siap dibungkus.

- **Pembungkus:** Capacitor. Alur: build web statis → tambah platform Android → sinkronkan → build dengan Gradle. Minimum SDK 31. Baca dokumentasi dan tipe versi yang terpasang; jangan menulis perintah atau nama API dari ingatan.
- **Build lokal:** sediakan flag build LOCAL\_ONLY yang menonaktifkan modul server (Auth, Supabase, kuota, watermark). Itu hanya konfigurasi; kode Master A tidak dihapus. APK memakai penyimpanan IndexedDB dan OPFS, dan seluruh aset dibundel sehingga tidak butuh internet.
- **Secure context:** WebCodecs butuh secure context. Periksa self.isSecureContext saat startup dan tampilkan galat jelas bila false; verifikasi skema yang dipakai Capacitor di versi terpasang.
- **Diagnostik Perangkat:** layar yang menjalankan isConfigSupported untuk VideoEncoder H.264 (resolusi dan fps target), AudioEncoder AAC, VideoDecoder, serta cek OPFS dan OffscreenCanvas WebGL di Worker. Hasilnya membatasi preset (mis. 1080p60 hanya bila didukung). Jangan mengasumsikan; dukungan berbeda antar perangkat dan versi WebView.
- **File:** pilih audio dan video lewat picker sistem tanpa izin penyimpanan luas. Simpan hasil ke Movies atau Downloads lewat MediaStore. Pakai plugin Capacitor resmi (Filesystem, Share) bila cukup; bila tidak, tulis plugin Kotlin minimal dan catat di DECISIONS.md. Bila OPFS tidak tersedia di WebView, tulis chunk export lewat plugin file; jangan menampung seluruh video di RAM.
- **Export:** layar tetap menyala selama export (flag layar menyala lewat plugin, atau Wake Lock bila WebView mendukung; verifikasi). Progres terlihat. Bila aplikasi masuk latar, export dijeda dan dilanjutkan dari checkpoint saat kembali (checkpoint Master A). Export di latar sungguhan memakai foreground service dengan notifikasi; itu tahap berikutnya dan tipe foreground service yang berlaku di Android 14+ harus diverifikasi sebelum dibuat.
- **Default ponsel:** 1080p30; 60 fps hanya bila Diagnostik mengizinkan. Tampilkan perkiraan waktu dan peringatan panas.
- **Penandatanganan:** APK debug untuk uji. APK release ditandatangani dengan keystore yang tidak masuk repo; versionCode naik tiap build; dokumentasikan langkahnya di README bagian Bangun APK.
- **Aset besar** (pustaka scene berat) tidak dimasukkan ke APK. Salin ke penyimpanan khusus aplikasi lewat picker folder, dengan manifest dan checksum seperti Master A. Verifikasi batas ukuran dan perilaku penyimpanan di perangkat uji.
- **Uji:** minimal satu perangkat Android nyata kelas menengah. Jalankan QA MVP 12 poin Master A di APK, kecuali poin yang hanya bisa di desktop (tandai alasannya).

## 9. Fase dan gerbang

Setiap fase selesai hanya dengan bukti (perintah dan hasilnya). Mode default seperti Master A: berhenti tiap fase dan tunggu “lanjut”.

- **V0 Kerangka mode.** Registry, kontrak VisualUnit, pembungkus three-d tanpa mengubah perilaku, protokol ganti mode, tes kebocoran, overlay dev (fps, draw call, memori GPU).
- **V1 Data dan dua Look pertama.** SpectrumTrack dan WaveformWindow di Worker, Kit Overlay, Look Moiré dan Tali Benang.
- **V2 Look 3–5.** Osiloskop Fosfor, Seismograf Vertikal, Riak Kisi.
- **V3 Look 6–8.** Tipografi Massa, Kintsugi, Kawung Hidup.
- **V4 Video Latar.** Decode deterministik, loop, fit, efek gabungan, GIF dan gambar.
- **V5 Kinerja dan isolasi.** Ukur tiap Look terhadap anggaran, kualitas adaptif, QA flash.
- **V6 APK.** Pembungkus, Diagnostik Perangkat, export di perangkat nyata, README Bangun APK.

## 10. Tes wajib dan larangan

**Tes:**

- **Isolasi:** ganti mode dan Look 20 kali berurutan (three-d, two-d, video, tiap Look). renderer.info.memory (geometries, textures) kembali ke baseline; heap naik ≤ 50 MB; tidak ada VideoFrame atau decoder yang hidup setelah unmount (pelacak internal).
- **Determinisme per Look:** hash state sama pada dua kali jalan; frame pada t yang sama di preview dan export memenuhi ambang SSIM Master A.
- **Kinerja:** p95 frame time tiap Look pada 1080×1920 sesuai anggaran, di perangkat minimum desktop dan mobile. Laporkan angka nyata atau tulis “belum diukur”.
- **Flash:** lagu uji dengan ≥ 4 kick per detik untuk tiap Look; ≤ 2 kedipan per detik.
- **Rasio layar:** tangkapan layar tiap Look di 9:16, 16:9, 1:1, 4:3.
- **Video latar:** hash frame latar pada 5 waktu acak sama di dua kali export; loop mulus; video VFR; video berrotasi dari ponsel.
- **APK:** Diagnostik tampil benar; export 30 detik 1080p30 berhasil, dapat diputar, dan tersimpan di Movies.

**Larangan:**

- Dua mode, atau dua Look (selain Look di atas video), terpasang bersamaan; visible = false sebagai “nonaktif”; renderer atau canvas kedua.
- Feedback buffer tanpa deklarasi stateful dan tes warm-up; Math.random, Date.now, performance.now di jalur render.
- Efek ditumpuk sebagai pass terpisah; menambah layer di atas anggaran.
- Elemen video untuk export; menyimpan semua frame video di RAM; lupa VideoFrame.close().
- Memasukkan video, gambar, atau font tanpa catatan lisensi; meniru aset atau tampilan merek lain; memakai nama merek aplikasi lain.
- Menulis nama API plugin native atau tipe foreground service dari ingatan.
- Menyatakan FPS atau hasil APK tanpa mengukur.

## 11. Giliran pertama

Jawab dengan empat bagian ini, lalu tunggu “lanjut”:

1. Konfirmasi tiga berkas terbaca (Master A, SPEC.md, berkas ini): ringkasan 5 baris tentang apa yang dibangun dan apa yang tidak.
2. Rencana Fase V0 (langkah dan perintah).
3. Keputusan terbuka beserta default-nya:
   - Jalur APK: default Capacitor.
   - Font Tipografi Massa: default Barlow Condensed; verifikasi lisensinya sebelum dipakai.
   - Perangkat Android uji: tanyakan model dan versi Android.
   - SpectrumTrack: default dihitung saat pre-analisis dan disimpan di IndexedDB, dibuat ulang bila spectrumVersion berubah.
4. Daftar semua klaim di berkas ini yang perlu diverifikasi (dukungan ImageDecoder, WebCodecs dan OPFS di WebView, foreground service, lisensi font) beserta cara memeriksanya.
