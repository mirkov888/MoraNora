# Mora Nora

Clone fitur Nora (SNS browser) ditulis ulang dengan Rust core + shell Android WebView.
Belum dipush ke GitHub; repo dibuat pemilik nanti.

## Audit upstream (2026-12-28)

- Upstream: https://github.com/nonbili/Nora, AGPL-3.0, versi 0.9.10.
- Aslinya React Native/Expo (Android/iOS) + desktop. Cara kerja: bungkus situs SNS
  di WebView + injeksi kode blokir iklan.
- SNS: Bluesky, Facebook, Instagram, LinkedIn, Pinterest, Reddit, Threads,
  TikTok, Tumblr, VK, X, Xueqiu.
- Fitur: tanpa iklan, multi-akun cookie terpisah, blocklist EasyList/EasyPrivacy,
  unduh gambar + video fb/ig/tiktok/x, pilih teks, zoom, buang parameter tracking,
  CSS kustom, mode anonim (sembunyi prompt login/buka aplikasi), cari post publik
  tanpa login via DuckDuckGo.

## Arsitektur Mora

- `rust/mora-nora-core`: registry 12 SNS, pembersih parameter tracking,
  pencocok host iklan, sanitasi nama file, CSS mode anonim. Unit test.
  JNI tanpa crate eksternal, fallback Kotlin jujur bila .so absen.
- `app/`: shell Kotlin programmatic (tanpa Compose), WebView, drawer kiri pilih web
  (12 SNS + web sendiri tambah/edit/hapus tersimpan lokal),
  blokir host iklan via shouldInterceptRequest, unduhan via DownloadManager,
  mode anonim, cari DuckDuckGo.
- mora.4: menu titik tiga seperti Nora (Reload, Scroll to top, Open URL,
  Desktop site, Block ads on this site, Zoom, Add bookmark, Share,
  Add to Home screen, Extensions, Tools, Settings), Tools Download video
  FB/IG/TikTok/X + cobalt.tools dan Site Data (export/inject cookie,
  clear site data), Settings lengkap (Preferences, Appearance, Services,
  User Styles & Scripts CSS/JS, Usage limits, Profiles & Sessions cookie
  terpisah, Bookmarks, Search, Sync/Backup file lokal, About, Changelog).
- Extension AdBlock: EasyList unduhan + cosmetic filtering + per-site toggle.
  Extension Privacy: EasyPrivacy, buang parameter tracking, blokir cookie
  pihak ketiga, HTTPS upgrade, referrer protection, hapus cookie saat keluar.
- mora.5: kompatibilitas website seluas mungkin di mesin WebView Android:
  popup OAuth/pembayaran (jendela baru), upload file, fullscreen video,
  kamera/mikrofon/lokasi (izin runtime saat situs minta), dialog JS
  alert/confirm/prompt, HTTP auth, sertifikat bermasalah (pilihan user),
  skema tel:/mailto:/intent: ke aplikasi lain, mixed content + cleartext
  (HTTPS upgrade tetap default), unduhan blob/data, halaman error + retry,
  state WebView tersimpan saat rotasi/proses mati, buka link http/https dan
  share teks dari aplikasi lain, domain IDN, AdBlock tidak memblokir
  first-party, tracking-clean hanya navigasi utama. Optimasi: renderer
  priority, offscreen pre-raster, cache host halaman, injeksi CSS dedupe,
  minify + shrink resources. Batas jujur WebView: ekstensi Chrome,
  WebUSB/WebSerial, DRM Widevine L1 tidak bisa.
- Signing: keystore tetap Mora via GitHub Secrets yang sama
  (MORA_KEYSTORE_BASE64/PASSWORD, MORA_KEY_ALIAS/PASSWORD), update menimpa.

## Tahap

1. (ini) Source lokal + Rust core teruji + shell dasar. Belum build APK.
2. Sesudah repo dibuat: push, tambah 4 secret, Actions build APK pertama.
3. Multi-akun cookie terpisah (WebView profile), blocklist EasyList unduhan,
   unduh video per SNS, CSS kustom UI, tab/deck.

## Lisensi

AGPL-3.0, sama seperti upstream. Kredit di NOTICE-MORA.md.
Kode ditulis ulang, bukan salinan source upstream.

- mora.6: mode 120 Hz (minta refresh rate tertinggi layar, target 120 Hz)
  + frame meter fps/p50 (toggle Preferences, default mati, bukti bukan
  klaim), scroll WebView tanpa overscroll/scrollbar, drawer animasi
  decelerate. VPN WireGuard built-in (library tunnel resmi GoBackend):
  import config .conf / paste, connect/disconnect, status di menu titik
  tiga + Settings, cek IP publik. Server VPN tidak dibundel (butuh
  config provider/server sendiri, mis. Proton VPN free); private key
  hanya tersimpan lokal. APK membesar karena native WireGuard.

- mora.14: tetap di web anti paksa aplikasi (blokir intent/market/deep-link, link Play Store, unduhan APK, banner install app; toggle Settings > Preferences default nyala).
- mora.13: fix logout X + semua SNS (popup login ikut profil akun, x.com/twitter.com satu sesi, API/auth tidak diblokir, UA dibekukan, flush semua profil).

- mora.12: foreground icon launcher diperkecil (inset 15%) masuk
  safe-zone adaptive icon, tidak kepotong mask bulat/squircle;
  background tactical camo tetap.

- mora.11: icon launcher background tactical camo (olive/cokelat/hitam)
  ala Discord, foreground pesut tengkorak koboy transparan dengan
  outline gelap + shadow, lebih tegas di launcher.

- mora.10: panel akun tidak lagi stuck di belakang drawer (drawer
  ditutup sebelum panel akun dibuka, overlay elevation di atas
  drawer), buka drawer tanpa bangun ulang isi, animasi drawer lama
  dibatalkan, refresh rate 120 Hz diterapkan ulang di onResume,
  cookie login di-flush juga di onTrimMemory. Login tersimpan
  sesudah keluar/update APK selama tidak uninstall/hapus data.

- mora.7: Proxy Extension bawaan (WebView tidak bisa memasang extension
  Chrome .crx): ProxyController AndroidX, browser-only tanpa izin VPN,
  cari + tes proxy HTTP gratis elite/SSL dari ProxyScrape (fallback 3
  server tercepat yang lolos tes HTTPS), proxy manual HTTP/SOCKS5,
  cek IP, matikan/hapus. Proxy publik tidak aman untuk login/bayar;
  untuk akun pakai WireGuard tepercaya. Proxy tidak ikut backup.

- mora.9: player video situs streaming/dewasa: request media
  (mp4/m3u8/segmen HLS/DASH, Accept video/audio, Sec-Fetch-Dest)
  tidak pernah diblokir AdBlock/Privacy (CDN video pihak ketiga
  sering masuk EasyList/EasyPrivacy dan player mati total),
  referrer protection jadi strict-origin-when-cross-origin
  (no-referrer membuat CDN hotlink-check menolak 403; origin saja
  lolos, path tetap privat), popunder tanpa ketukan user ditolak
  (toggle Preferences > Blokir popunder, default nyala; popup
  OAuth/bayar dari ketukan tetap jalan), video dipaksa
  playsinline + preload metadata, poster default hitam, dialog
  gagal muat menawarkan Proxy Extension bila situs diblokir ISP
  (proxy publik tetap tidak untuk login).

- mora.8: menu titik tiga simple (4 aksi cepat Reload/Open URL/
  Bookmark/Share + Desktop site, Block ads, Extensions, Tools,
  Settings; Zoom di Preferences, Proxy/VPN di Extensions, Scroll to
  top/Add to Home screen di Tools). Sesi login awet: cookie di-flush
  tiap halaman selesai + saat stop, AdBlock/Privacy tidak memblokir
  API satu domain yang sama (graph.facebook.com dsb), UA tidak ganti
  di tengah sesi, parameter generik s/t/si/feature tidak lagi dibuang
  dari URL, hapus-cookie-saat-keluar hanya saat app benar-benar
  ditutup (bukan rotasi/recreate). Prefs di-cache.

- mora.9: multi-akun per SNS (maks 5 akun/SNS). Tiap akun profil
  WebView sendiri (multi-profile AndroidX: cookie, DOM storage, cache
  terpisah), ganti dari chip akun / tekan lama SNS di drawer atau
  Settings > Profiles & Sessions, tanpa logout dan tanpa restart.
  Akun 1 memakai profil Default, jadi login yang sudah ada tidak
  hilang. Tambah/ubah nama/hapus akun; hapus akun membersihkan data
  profilnya (bila profil sedang dimuat, dibersihkan saat app restart).
  WebView yang di-cache maks 4 profil. WebView lama tanpa
  MULTI_PROFILE hanya bisa Akun 1 dan diberi peringatan jujur.
  Proxy Extension hanya berlaku di profil utama; akun tambahan
  memakai koneksi langsung/VPN.
