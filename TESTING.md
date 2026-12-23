# Catatan pengujian Classic 1.6.9

Pengujian pada Galaxy Z Fold7 memakai edisi simulasi yang mengarahkan editor ke aplikasi chat lokal tanpa akses internet. APK reguler kembali menggunakan WhatsApp. Tidak ada pesan yang dikirim ke kontak nyata.

| Perintah | Hasil sesi suara | Waktu dari transkrip ke hasil |
|---|---|---:|
| Kirim ke Contoh aku pulang | Satu klik simulasi dengan isi yang cocok | 94 ms |
| Kirim draf ini saat kolom kosong | Tidak ada klik. Jawaban masuk antrean audio | 980 ms |
| Ketik pesan besok sore | Hanya draf yang terisi | 73 ms |

Ketiga perintah dijalankan dalam satu sesi. Waktu dihitung sejak transkrip Gemini diterima sehingga tidak mencakup seluruh pemrosesan suara. Masing-masing angka berasal dari satu pengamatan. Pengujian tersebut tidak mengukur waktu pengiriman pesan oleh WhatsApp.

Uji terpisah di Android menjalankan dua perintah kirim identik, dua pemanggilan ulang alat pada giliran yang sama, dan satu permintaan draf. Hasilnya dua klik simulasi dan satu draf. Pengulangan identik dua kali berturut-turut lewat suara masih perlu pengujian. Suara cadangan Android belum diuji dengan pemutusan respons secara sengaja.

## Pengujian lokal

Jalankan `python3 tools/prepare_models.py` lalu `./gradlew :app:testDebugUnitTest`. Rangkaian uji meliputi pemisahan nama dan isi, pemilihan draf, penanganan kegagalan, perintah berturut-turut, penjadwalan gambar, dan penargetan elemen. Contoh dikte dalam kode publik memakai data contoh.
