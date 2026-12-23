# Skydive Fold Classic 1.6.9

Asisten Android untuk mengendalikan layar lewat suara dengan Gemini Live dan layanan aksesibilitas Android. Cabang `classic` berangkat dari [Skydive Fold 2.0](https://github.com/dafaaifiando/skydive-fold/tree/036b54e6c03212381f9da5996efcbbe0e0a1db9f). Paket `com.skydive.fold.classic` bisa dipasang berdampingan dengan Skydive Fold reguler.

[Unduh APK dan kode sumber lengkap](https://github.com/dafaaifiando/skydive-fold/releases/tag/classic-v1.6.9) · [Catatan pengujian](TESTING.md) · [Lisensi MIT](LICENSE)

## Fitur

- Perintah suara beruntun dalam bahasa Indonesia dan dukungan dikte campuran bahasa Jawa.
- Kursor putih yang menetap di posisi terakhir. Sky bisa memilih elemen lewat label yang unik dan memperbarui tampilan setelah mengetuk.
- Pemisahan perintah ketik, penerima, dan isi pesan WhatsApp. Ucapan baru bisa mengirim teks yang sama tanpa menunggu 60 detik.
- Pemulihan saat chat atau sasaran belum dikenali. Jika Gemini tidak mengeluarkan audio saat gagal, Classic dapat memakai suara Android.

## Sebelum mencoba

> **Versi eksperimen.** Konfirmasi tindakan sensitif di Classic mati secara bawaan. Ucapan orang sekitar atau kesalahan pengenalan dapat memicu aksi nyata. Nyalakan *Setelan → Minta konfirmasi tindakan sensitif* bila diperlukan. *Kirim otomatis WhatsApp* punya sakelar terpisah.

1. Gunakan perangkat Android ARM64 dengan Android 11 atau lebih baru. Pengujian utama dilakukan di Galaxy Z Fold7.
2. Pasang APK uji dari rilis. APK ditandatangani dengan sertifikat debug pengembang. Build yang ditandatangani sendiri memiliki sertifikat berbeda.
3. Masukkan kunci Gemini milik sendiri di perangkat. Periksa kuota dan status penagihan proyek yang dipilih. Tidak ada kunci yang disertakan.
4. Aktifkan layanan aksesibilitas Classic jika bersedia mengizinkan aplikasi membaca dan mengendalikan layar. Pilih mode Action untuk menjalankan perintah.
5. Ketuk kursor untuk memulai Live. Berikan izin mikrofon dan layar hanya saat dibutuhkan. Coba perintah sederhana seperti “Buka Kalkulator”. Ketuk kursor lagi untuk mengakhiri sesi.

Selama Live aktif, audio sekitar, gambar dan teks layar termasuk notifikasi bisa terkirim ke Gemini. Hindari membuka konten pribadi atau finansial. Periksa indikator mikrofon dan berbagi layar setelah selesai. Pengujian pesan menggunakan simulasi. Periksa status pengiriman sebelum mengulang perintah di chat asli.

## Membangun dari kode sumber

Gunakan JDK 21, Android SDK Platform 37, Build Tools 37.0.0 dan Python 3.9+. Atur `ANDROID_HOME` atau `sdk.dir` di `local.properties`. Jalankan dari direktori proyek.

```sh
python3 tools/prepare_models.py
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

Di Windows gunakan `gradlew.bat`. Hasil APK ada di `app/build/outputs/apk/release/app-release.apk`. Gradle Wrapper disertakan.

Git menyimpan referensi model dan checksum. Skrip persiapan mengunduh tiga bobot ASR Indonesia dari revisi tetap di Hugging Face dan memeriksa SHA-256. Arsip **Skydive-Fold-Classic-1.6.9-source.zip** di halaman rilis sudah menyertakan bobot itu. Gunakan arsip tersebut bila unduhan model dibatasi. Arsip sumber otomatis GitHub mengikuti isi cabang.

## Kredit

- [Model streaming Zipformer Indonesia](app/src/main/assets/asr_id/README.md) oleh spacewave, [lisensi dan sumber](app/src/main/assets/licenses/Zipformer-ID.txt).
- [Joyride](app/src/main/assets/licenses/Joyride.txt) oleh Thomas Dimson dan kontributor untuk bagian animasi kursor.
- [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) untuk pengenalan suara lokal.
