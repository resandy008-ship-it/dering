# HP tidak berdering? Dan masalah lain

Mulai dari sini: buka `http://127.0.0.1:8790/live` di laptop, lalu tekan **Telepon tes ke HP** di
`http://127.0.0.1:8790/pair`. Halaman itu menampilkan tiap langkah telepon dan di mana ia berhenti.

Lama tidak ada telepon? Buka `calls.log` di folder Dering: tiap telepon dari agent tercatat di sana, berdering
atau ditahan beserta alasannya (penyaring, jam tenang, jeda). Catatan ini tetap ada walau laptop mati atau restart.

## HP tidak berdering

Periksa berurutan:

1. **Laptop menyala dan jendela Dering masih terbuka?** Laptop yang tidur tidak bisa menelepon. Di Windows: Setelan >
   Sistem > Daya, atur supaya tidak tidur saat dicolok.
2. **HP sudah dipasangkan?** Buka Dering. Kalau tertulis "Belum tersambung ke laptop", atau tombol **Telepon agent**
   tidak mendapat jawaban, buka gerigi > **Scan ulang QR dari laptop**.
3. **Dering sudah dibuka sekali setelah dipasang atau diperbarui?** Saat dibuka, Dering mengirim alamat Firebase-nya
   ke laptop. Di halaman `/live` harus muncul "Dering dikirim lewat Firebase" saat ada telepon. Penjelasannya ada di
   [Cara kerja: bel](how-it-works.md#the-bell).
4. **Baru saja menolak atau melewatkan telepon?** Dering lalu diam 5 menit (lalu 10, 20, 40 menit kalau terus tidak
   dijawab) supaya HP-mu tidak dibanjiri telepon. Angkat satu telepon atau telepon Claude dari aplikasi untuk
   mengakhiri jeda.
5. **Mode "Jangan ganggu" di Dering menyala?** Lihat di gerigi > **Jangan ganggu**.
6. **Di halaman `/live` tertulis "HP tidak tersambung ke relay"?** Itu wajar saat aplikasi tertutup; yang
   menentukan adalah langkah 3.

## Infinix, Xiaomi, Oppo, Vivo

HP ini mematikan aplikasi di latar belakang. Di Dering buka gerigi, lalu kerjakan semua baris di bagian
**Supaya selalu berdering**:

- **Selalu siaga**: pilih Izinkan (penghemat baterai tidak mematikan Dering).
- **Autostart**: izinkan, lalu kunci Dering di daftar aplikasi terbaru.
- **Layar telepon muncul saat HP dipakai**: izinkan "Tampil di atas aplikasi lain".
- **Cadangan dering lewat ntfy** (pilihan): hanya kalau Firebase tidak sampai di HP-mu. Pasang dan Subscribe, beri ntfy izin yang sama.

Menutup aplikasi lewat **Paksa berhenti** selalu mematikan dering sampai Dering dibuka lagi. Ini aturan Android.

## AI tidak mendengar atau tidak menjawab

- **"Suaramu tidak tertangkap"**: kunci Gemini salah, habis kuota harian, atau internet laptop putus. Buka
  `http://127.0.0.1:8790/setup` dan tempel ulang kuncinya.
- **Izin mikrofon** ditolak: Setelan Android > Aplikasi > Dering > Izin > Mikrofon.
- **Jawaban lambat**: lihat waktunya di `/live`. Koneksi laptop yang lambat terasa di tiap giliran bicara.

## Setup dan relay

- **Halaman setup tidak terbuka**: buka sendiri `http://127.0.0.1:8790/setup` di laptop.
- **"Kunci Gemini itu ditolak Google"**: salin ulang dari [aistudio.google.com/apikey](https://aistudio.google.com/apikey),
  tanpa spasi.
- **Tidak tahu alamat relay**: buka [dash.cloudflare.com](https://dash.cloudflare.com) > Workers & Pages >
  `dering-relay`. Alamatnya berakhiran `.workers.dev`. Buka `<alamat>/health` di browser: harus tampil `{"ok":true}`.
- **Ganti relay**: simpan alamat baru di halaman setup, tutup jendela Dering, lalu buka `start.bat` lagi dan scan
  ulang QR.
- **`start.bat` langsung tertutup dengan "Dering sudah jalan"**: memang sudah jalan. Buka `Sambungkan HP.bat`.
- **Mencari pesan error**: semua keluaran server ada di file `phone.log` di folder Dering.

## Supaya Dering menyala sendiri saat laptop hidup (Windows)

Tekan `Win + R`, ketik `shell:startup`, Enter. Di folder yang terbuka, buat pintasan (shortcut) ke `start.bat`.

## Memperbarui

- **Aplikasi**: pasang APK baru dari [Releases](../../../releases/latest) di atas yang lama. Pasangan dengan laptop
  tetap tersimpan.
- **Laptop**: tutup jendela Dering, unduh zip baru, ekstrak ke folder Dering yang lama dan timpa file-filenya, lalu
  buka `start.bat` lagi. Pengaturan dan pasangan HP-mu tersimpan di file tersembunyi di folder itu, jadi tidak perlu
  setup dan scan ulang.

Masih buntu? Buka [Issue](../../../issues) dan sertakan merek HP, versi Android, versi Dering (di bawah halaman
gerigi), dan baris terakhir di halaman `/live`. Jangan tempelkan isi `.token`, `.env` atau foto kode QR.
