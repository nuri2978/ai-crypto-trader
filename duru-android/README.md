# yTube – reklamsız video izleme (Android telefon ve Android TV)

YouTube'un mobil sitesini kendi penceresinde açan ve reklamları ayıklayan küçük bir Android uygulaması (Android 8.0+). Televizyonda YouTube'un kumandaya uygun TV arayüzünü açar. YouTube veya Google ile bağlantısı yoktur; YouTube Google'ın markasıdır.

Uygulamanın ilk adı Duru'ydu; klasör (`duru-android`) ve paket adı (`com.duru.player`) güncellemeler eskisinin üzerine kurulabilsin diye aynı kaldı.

## Nasıl çalışır

1. **İstek engelleme** (`UrlRules.kt`): reklam sunucularına giden istekler boş yanıtla kesilir.
2. **Oynatıcı verisi** (`assets/adfilter.js`): reklam planı, oynatıcı görmeden veriden silinir.
3. **Yedek:** yine de başlayan reklam sessize alınır ve sonuna sarılır; akıştaki reklam kartları gizlenir.

Tam ekran, geri tuşu, "Paylaş → yTube" ve YouTube bağlantılarını açma desteklenir. Diğer siteler tarayıcıda açılır. Uygulama kendisi veri toplamaz.

## Video ve Müzik

Telefonda alttaki **Video** ve **Müzik** sekmeleri YouTube ile YouTube Music'i aynı uygulamada açar; reklam filtresi ikisinde de çalışır. Sekme değiştirince müzik sürer, videoyu başlatınca müzik durur (ve tersi). `music.youtube.com` bağlantıları Müzik sekmesinde açılır.

Televizyonda sekme yoktur: YouTube Music sitesi TV tarayıcılarını kabul etmez. Orada TV arayüzünün sol menüsündeki **Müzik** bölümü kullanılır.

## Arka planda oynatma (telefon)

Uygulamadan çıkınca veya ekran kapanınca ses sürer. Bildirimde, kilit ekranında ve kulaklıkta oynat/duraklat, önceki, sonraki ve ileri sarma çalışır. Kulaklık çıkınca ses durur. Uygulama son uygulamalar listesinden kaydırılınca veya 10 dakika duraklatılmış kalınca oynatma biter. Televizyonda uygulamadan çıkınca video durur.

Bazı telefonlar (Xiaomi, Huawei, Oppo, Samsung…) pil tasarrufu için uygulamayı kapatabilir; o zaman ayarlardan yTube'un pil kullanımını "Kısıtlamasız" yapın.

## Android TV / Google TV

Aynı APK televizyona da kurulur (ör. "Downloader" uygulaması veya `adb install` ile). Samsung (Tizen), LG (webOS) ve diğer Android olmayan televizyonlarda çalışmaz; bunlara bir Android TV kutusu/çubuğu takılabilir.

| Tuş | İşlev |
|---|---|
| Oklar / OK | Gezinme ve seçim |
| Geri | Önceki ekran; ana ekranda çıkış. Basılı tutmak uygulamayı kapatır |
| Oynat, duraklat, ileri, geri sar | Video denetimi (10 sn atlar) |
| Arama kutusunda OK veya kumandadaki arama tuşu | Android klavyesiyle arama (Türkçe harfler dahil) |

TV arayüzüne YouTube yalnızca TV tarayıcılarını aldığı için uygulama televizyonda kendini TV tarayıcısı olarak tanıtır. Bazı kumandalarda arama/mikrofon tuşunu Google Asistan kullanır ve uygulamaya iletmez.

## Sınırlar

- Reklam engelleme YouTube Hizmet Şartları'na aykırıdır; kişisel kullanım içindir. Play Store bu tür uygulamaları kabul etmez.
- YouTube sitesini değiştirdiğinde filtre bozulabilir; güncellenecek yer `adfilter.js` dosyasıdır.
- Google, uygulama içi tarayıcılarda oturum açmayı reddedebilir. İzlemek için oturum gerekmez.
- Videoya gömülü sponsor bölümleri atlanmaz.

## Derleme

```bash
cd duru-android
./gradlew assembleRelease testDebugUnitTest
node --test app/src/test/js/adfilter.test.js
```

APK: `app/build/outputs/apk/release/app-release.apk`. GitHub Actions'ta `duru` iş akışının `duru-apk` çıktısından da indirilebilir. `keystore.properties` yoksa APK geçici debug anahtarıyla imzalanır; farklı anahtarla imzalanmış sürümü kurmadan önce eskisini kaldırın.
