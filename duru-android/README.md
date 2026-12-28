# Duru – reklamsız video izleme (Android)

YouTube'un mobil sitesini kendi penceresinde açan ve reklamları ayıklayan küçük bir Android uygulaması (Android 8.0+). YouTube veya Google ile bağlantısı yoktur; YouTube Google'ın markasıdır.

## Nasıl çalışır

1. **İstek engelleme** (`UrlRules.kt`): reklam sunucularına giden istekler boş yanıtla kesilir.
2. **Oynatıcı verisi** (`assets/adfilter.js`): reklam planı, oynatıcı görmeden veriden silinir.
3. **Yedek:** yine de başlayan reklam sessize alınır ve sonuna sarılır; akıştaki reklam kartları gizlenir.

Tam ekran, geri tuşu, "Paylaş → Duru" ve YouTube bağlantılarını açma desteklenir. Diğer siteler tarayıcıda açılır. Uygulama kendisi veri toplamaz.

## Sınırlar

- Reklam engelleme YouTube Hizmet Şartları'na aykırıdır; kişisel kullanım içindir. Play Store bu tür uygulamaları kabul etmez.
- YouTube sitesini değiştirdiğinde filtre bozulabilir; güncellenecek yer `adfilter.js` dosyasıdır.
- Google, uygulama içi tarayıcılarda oturum açmayı reddedebilir. İzlemek için oturum gerekmez.
- Videoya gömülü sponsor bölümleri atlanmaz; arka planda oynatma yoktur.

## Derleme

```bash
cd duru-android
./gradlew assembleRelease testDebugUnitTest
node --test app/src/test/js/adfilter.test.js
```

APK: `app/build/outputs/apk/release/app-release.apk`. GitHub Actions'ta `duru` iş akışının `duru-apk` çıktısından da indirilebilir. `keystore.properties` yoksa APK geçici debug anahtarıyla imzalanır; farklı anahtarla imzalanmış sürümü kurmadan önce eskisini kaldırın.
