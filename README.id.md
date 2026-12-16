# Dering

**Agent AI-mu menelepon kamu.** Saat agent yang bekerja untukmu butuh keputusan, HP-mu berdering seperti telepon
sungguhan. Kamu angkat, AI menjelaskan apa yang terjadi, kamu jawab pakai suara, dan perintahmu kembali ke sistem
yang menelepon.

[English](README.md) · [Mulai](#mulai) · [Hubungkan ke sistemmu](docs/integrations.md) ·
[Cara kerja dan privasi](docs/how-it-works.md) · [HP tidak berdering?](docs/masalah.md)

[![Demo: agent menunggu, HP berdering, pemilik menjawab dengan suara, agent lanjut bekerja](docs/demo.gif)](docs/demo.mp4)

[▶ Tonton dengan suara (43 detik)](docs/demo.mp4) · ilustrasi dari telepon sungguhan

[▶ Cerita 3 menit: kenapa Dering dibuat dan cara kerjanya (YouTube, bahasa Inggris)](https://youtu.be/327wtfEbgqU)

- **Telepon, bukan chat.** Layar panggilan penuh di atas layar kunci, geser untuk angkat, suara di speaker telinga,
  layar mati saat HP di telinga. Kamu bisa memotong AI saat ia bicara.
- **Milikmu sendiri, gratis.** Tanpa pulsa, tanpa nomor telepon, tanpa akun di server kami: server kecil di laptopmu,
  aplikasi Android, dan relay di akun Cloudflare gratis milikmu. Isi telepon antara HP dan laptop terenkripsi ujung
  ke ujung.
- **Bisa disambungkan ke apa saja.** Satu panggilan HTTP untuk menelepon dirimu, konektor (MCP) untuk Claude dan
  aplikasi AI lain, dan hook untuk Claude Code.

Pembaruan langsung dari GitHub ke HP: [<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.dering%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fresandy008-ship-it%2Fdering%22%2C%22author%22%3A%22resandy008-ship-it%22%2C%22name%22%3A%22Dering%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3A%20false%2C%20%5C%22apkFilterRegEx%5C%22%3A%20%5C%22Dering-.%2A%5C%5C%5C%5C.apk%5C%22%7D%22%7D)

Versi 1.10 · Android 8.1 ke atas · Lisensi Apache-2.0

![Cara kerja Dering: agent AI, laptop, relay, HP](docs/diagram.svg)

## Untuk apa

- **Sesi Claude Code yang menunggumu.** Sesi berhenti dan kamu tidak menjawab 2,5 menit; kalau ia memang butuh
  manusia (login, persetujuan, error yang tidak bisa ia perbaiki), HP-mu berdering. Jawabanmu masuk ke sesi itu.
- **Otomasi yang butuh persetujuan.** Alur n8n, Make atau skripmu sendiri menelepon: "Deploy gagal. Ulangi atau
  batalkan?" Jawabanmu dikirim ke webhook-mu.
- **Aplikasi AI yang perlu bertanya.** Minta Claude: "telepon aku lewat Dering, tanya mau makan siang apa."
- **Kamu yang menelepon.** Tombol **Telepon agent** di aplikasi: bicara dengan AI yang tahu keadaan sistemmu.

## Yang kamu butuhkan

| | |
|---|---|
| HP Android | Android 8.1 ke atas, dengan layanan Google Play. Belum ada versi iPhone. |
| Laptop atau PC | Windows, macOS atau Linux. **Harus tetap menyala dan tersambung internet**: Dering hidup di sana. Laptop mati atau tidur berarti telepon tidak sampai. |
| Kunci Gemini | Gratis dari Google AI Studio. Dipakai untuk mengubah suaramu jadi teks, dan untuk AI yang bicara. |
| Akun Cloudflare | Gratis. Untuk relay, supaya HP bisa dijangkau dari mana saja. Tombol Deploy-nya juga meminta akun GitHub. |
| Waktu | Sekitar 15 menit. |

## Paling gampang: minta Claude memasangnya

Punya Claude Code (atau asisten AI lain yang bisa menjalankan perintah di laptopmu)? Salin kalimat ini ke Claude:

```text
Pasang Dering untukku dari https://github.com/resandy008-ship-it/dering. Ikuti docs/claude-setup.md di repo itu.
```

Claude mengunduh kodenya, memasang relay, menyalakan server, dan memandumu untuk bagian yang memang harus kamu
lakukan sendiri: masuk ke Cloudflare, mengetik kunci Gemini, dan memasang aplikasi di HP. Kunci tetap kamu yang
mengetik, bukan Claude. Kalau tidak memakai Claude, ikuti langkah di bawah.

## Mulai

**1. Di laptop.** Buka halaman [Releases](../../releases/latest), unduh `Source code (zip)`, lalu ekstrak. Klik dua
kali `start.bat` (Windows) atau jalankan `./start.sh` (macOS, Linux). Di Windows, kalau Python belum ada, `start.bat`
memasangnya sendiri. Biarkan jendelanya terbuka.

**2. Isi halaman setup.** Halaman ini terbuka sendiri di browser.

- Buat **kunci Gemini** gratis di [aistudio.google.com/apikey](https://aistudio.google.com/apikey), lalu tempel.
- Klik **Deploy ke Cloudflare** dan ikuti langkahnya sampai selesai. Salin alamat `https://….workers.dev` yang
  muncul, lalu tempel di kolom relay.

**3. Di HP.** Unduh `Dering-1.10.apk` dari [Releases](../../releases/latest) dan pasang (Android akan bertanya soal
"sumber tidak dikenal": izinkan untuk sekali ini). Buka Dering, ketuk **Scan QR dari laptop**, arahkan ke kode QR di
layar laptop. Kode QR belum tampil? Klik dua kali `Sambungkan HP.bat`, atau buka `http://127.0.0.1:8790/pair`.
Izinkan semua yang diminta: mikrofon, notifikasi, layar panggilan, baterai.

**4. Selesai.** HP-mu sekarang berdering penuh layar saat agent menelepon, juga saat layar mati dan Dering tertutup,
seperti telepon WhatsApp. Tidak ada yang perlu diatur di HP.

> **Soal sinyal bangun.** Banyak HP (Infinix, Xiaomi, Oppo, Vivo) membekukan aplikasi di latar belakang. Yang tetap
> tembus adalah pesan Firebase, jalur yang dipakai aplikasi chat. APK di Releases membawa alamat "bel" milik pembuat
> Dering yang mengirim pesan itu. Isinya hanya token Firebase HP-mu dan nomor acak panggilan, **tanpa isi telepon**.
> Isi telepon tetap lewat relay-mu dan terenkripsi. Mau benar-benar mandiri? Bangun APK dengan
> [Firebase milikmu sendiri](docs/how-it-works.md#your-own-firebase).

**5. Coba.**

- Di aplikasi, ketuk **Telepon agent** dan bicaralah. Kalau AI menjawab, mikrofon, kunci Gemini dan relay sudah benar.
- Buat HP berdering: buka `http://127.0.0.1:8790/pair` di laptop dan tekan **Telepon tes ke HP**
  (di macOS dan Linux: `python3`).
- Ingin melihat apa yang terjadi di balik layar? Buka `http://127.0.0.1:8790/live` di laptop.

Ada yang tidak jalan? Lihat [HP tidak berdering?](docs/masalah.md)

## Hubungkan ke sistemmu

Dari skrip atau sistem apa pun di laptop yang sama:

```
curl -X POST http://127.0.0.1:8790/call -H "X-Token: <isi file .token>" -H "Content-Type: application/json" \
     -d '{"text": "Deploy gagal di main. Ulangi atau batalkan?", "ref": "deploy-42"}'
```

Perintah yang kamu ucapkan dikirim ke alamat `DERING_WEBHOOK` sebagai
`{"call": "...", "ref": "deploy-42", "text": "batalkan dan kabari tim"}`.

Selengkapnya di [docs/integrations.md](docs/integrations.md): n8n, konektor untuk Claude, hook Claude Code, dan
semua pengaturan.

## Kapan HP berdering

Dering bukan kotak notifikasi. Tiap telepon dari AI dinilai dulu, dan HP hanya berdering kalau menunggu beberapa jam
benar-benar merugikan: ada orang yang menunggu jawabanmu sekarang, ada tenggat, uang atau akun dirugikan, atau ada
masalah yang terlihat publik. Login, draf yang perlu disetujui, dan laporan tidak membuat HP berdering. Bawaannya:

| | Bawaan | Pengaturan di `.env` |
|---|---|---|
| Jarak antartelepon | 30 menit | `DERING_GAP_SECONDS=1800` |
| Telepon per hari | 6 | `DERING_CALLS_PER_DAY=6` |
| Jam tenang (hanya keamanan, uang, krisis) | 22.00-07.00 | `DERING_QUIET_HOURS=22-7` |
| Aturanmu sendiri, dalam kalimat biasa | kosong | `DERING_RULES=Klien yang menanyakan harga selalu ditelepon.` |
| Matikan penyaring | nyala | `DERING_GATE=off` |

Yang tidak jadi berdering dibacakan di awal telepon berikutnya, dan semua keputusan terlihat di
`http://127.0.0.1:8790/live`. Cara paling mudah mengubahnya: minta Claude, misalnya *"atur Dering supaya tidak
menelepon sebelum jam 8 pagi"*. Setelah `.env` diubah, nyalakan ulang Dering.

## Siapa yang bicara di telepon

- **Gemini** (bawaan): satu kunci gratis untuk mengubah suara jadi teks sekaligus menjawab. Model kecil kadang
  menebak, jadi tiap perintah yang mau diteruskan diperiksa sekali lagi; jawaban yang tidak jelas ("ok" untuk
  pertanyaan pilih A atau B) membuat AI bertanya ulang, bukan bertindak.
- **Claude** (lewat [Claude Code](https://claude.com/claude-code), memakai paket Claude-mu): dipakai otomatis kalau
  perintah `claude` terpasang dan sudah login. Suaramu tetap diubah jadi teks oleh Gemini.

AI di telepon hanya bicara. Ia tidak bisa mengerjakan apa pun sendiri: yang terjadi hanyalah perintahmu diteruskan
ke sistem yang menelepon.

## Batasan

- Laptop harus menyala, tidak tidur, dan tersambung internet. Tidak ada server kami yang menggantikannya.
- Hanya Android. Dirancang untuk satu pemilik dengan satu HP.
- Telepon berdering 60 detik, lalu tercatat tidak terjawab. Jangan dipakai untuk hal darurat.
- Suaramu dikirim ke Google (Gemini) untuk diubah jadi teks. Rinciannya, siapa melihat apa, ada di
  [Cara kerja dan privasi](docs/how-it-works.md).
- Kunci Gemini gratis punya batas pemakaian harian dari Google.
- Aplikasi berbahasa Indonesia atau Inggris (ikut bahasa HP, atau pilih di Pengaturan). AI menjawab dalam bahasa yang kamu pakai.
- HP yang dihentikan paksa (Setelan > Paksa berhenti) tidak berdering sampai Dering dibuka lagi: aturan Android.

## Bantuan dan kontribusi

Masalah atau ide: buka [Issue](../../issues). Mau ikut membangun: [CONTRIBUTING.md](CONTRIBUTING.md). Celah
keamanan: [SECURITY.md](SECURITY.md). Riwayat versi: [CHANGELOG.md](CHANGELOG.md).

---

## Lisensi

Apache-2.0. Lihat [LICENSE](LICENSE).
