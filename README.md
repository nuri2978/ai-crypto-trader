# AI Crypto Trader – V1.0 (Android + Market Data Engine)

V1.0 yalnızca **piyasa verilerini izler**.

**Tek uygulama (varsayılan):** Market Data Engine telefonun içinde çalışır. Kapanmış mumlar API anahtarı gerektirmeyen herkese açık borsa API'lerinden (OKX, Bybit, KuCoin, Gate.io, Binance — Ayarlar'dan seçilebilir, "Otomatik" modda bu sırayla denenir) indirilir ve telefondaki Room/SQLite veritabanında saklanır. Bilgisayar, Python veya PostgreSQL gerekmez; yalnızca internet bağlantısı yeterlidir. Python backend'i isteğe bağlı **Harici backend** modu için repoda durur (Ayarlar → Veri kaynağı). Gerçek para ile işlem yapmaz, otomatik alım/satım yapmaz, borsa API anahtarı/secret saklamaz.

```
ai-crypto-trader/
├── backend/            FastAPI + CCXT + PostgreSQL Market Data Engine (Android uyumlu REST API)
├── android/            Kotlin · Jetpack Compose · Material 3 · MVVM · Retrofit · Room · Navigation
└── .github/workflows/  CI: backend testleri + Android testleri + release APK
```

## 1. Backend

### Kurulum

```bash
cd backend
python -m venv .venv && source .venv/bin/activate      # Windows: .venv\Scripts\activate
pip install -r requirements.txt
```

PostgreSQL veritabanı oluşturun ve adresi ortam değişkeniyle verin:

```bash
export DATABASE_URL="postgresql+psycopg2://postgres:SIFRE@localhost:5432/ai_crypto_trader"
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

`--host 0.0.0.0` zorunludur; aksi halde telefon backend'e erişemez. İlk açılışta her parite ve zaman aralığı için geçmiş mumlar indirilir (varsayılan 1000 mum), sonra her 30 sn'de bir yeni **kapanmış** mumlar eklenir.

| Ortam değişkeni | Varsayılan | Açıklama |
|---|---|---|
| `DATABASE_URL` | `postgresql+psycopg2://postgres:postgres@localhost:5432/ai_crypto_trader` | SQLAlchemy adresi |
| `EXCHANGE_ID` | `binance` | CCXT borsa kimliği |
| `SYMBOLS` | `BTC/USDT,ETH/USDT,SOL/USDT` | İzlenen pariteler |
| `TIMEFRAMES` | `1m,5m,15m,1h,4h,1d` | Zaman aralıkları |
| `BACKFILL_LIMIT` | `1000` | İlk indirmede mum sayısı |
| `SYNC_INTERVAL_SEC` | `30` | Senkronizasyon aralığı |
| `STALE_AFTER_SEC` | `180` | Bu süreden eski veri "güncel değil" işaretlenir |

Binance verileri herkese açık uç noktalardan alınır; API anahtarı gerekmez ve kodda yoktur.

**Binance/PostgreSQL olmadan deneme:** `python run_demo.py` → SQLite + deterministik çevrimdışı borsa ile aynı API'yi 8000 portunda sunar.

**Testler:** `python -m pytest -q`

### REST API (`/api/v1`)

| Endpoint | Açıklama |
|---|---|
| `GET /health` | Backend, veritabanı, borsa ve motor durumu |
| `GET /symbols` | Pariteler ve zaman aralıkları |
| `GET /tickers` | Parite başına son fiyat, 24s açılış/en yüksek/en düşük/değişim/hacim, `is_stale`, piyasa eğilimi (`bullish`/`bearish`/`neutral`) |
| `GET /candles?symbol=BTC/USDT&timeframe=1h&limit=300` | Yalnızca kapanmış OHLCV mumları (`t,o,h,l,c,v`; `t` = açılış zamanı, UTC ms). `BTCUSDT`, `BTC-USDT` de kabul edilir. `limit` ≤ 1000 |

24s istatistikleri 1m kapanmış mumlardan kayan 24 saatlik pencere ile hesaplanır. Açık (oluşmakta olan) mum hiçbir zaman saklanmaz veya döndürülmez.

**Mevcut backend'inize entegrasyon:** Kendi projeniz zaten aynı işleri yapıyorsa, yalnızca `app/api.py` içindeki yönlendiriciyi (`router`) mevcut FastAPI uygulamanıza `app.include_router(router)` ile ekleyin ve `request.app.state.store/engine/settings` erişimlerini kendi veri katmanınıza bağlayın. Android uygulaması yalnızca yukarıdaki dört endpoint'i ve JSON alan adlarını kullanır.

## 2. Android uygulaması

- **Min SDK** 26 (Android 8.0), **target/compile SDK** 35
- Ekranlar: Panel (dashboard), Coin detay (Canvas mum grafiği, yakınlaştırma/kaydırma, 1m–1d), Teknik analiz (RSI 14, MACD 12/26/9, EMA 20/50/200, Bollinger 20/2), Ayarlar
- Room ile yerel önbellek: backend erişilemezse son veriler "güncel değil" uyarısı ve son güncelleme zamanıyla gösterilir
- Otomatik yenileme (5–60 sn) ve bağlantı koptuğunda üstel geri çekilmeli otomatik yeniden bağlanma (2, 4, 8, 16, 30 sn)
- Tüm API yanıtları doğrulanır (pozitif/sonlu fiyatlar, H ≥ max(O,C), L ≤ min(O,C), tekrar eden/sırasız mumlar ayıklanır)
- Koyu tema varsayılan; yeşil = yükseliş, kırmızı = düşüş, mavi = nötr; Türkçe arayüz ve sayı biçimi (95.123,45)
- Telefon, yatay ekran ve tablet düzenleri (geniş ekranda yan gezinme çubuğu)

### APK kurulumu

1. `app-release.apk` dosyasını telefona kopyalayın.
2. "Bilinmeyen kaynaklardan uygulama yükleme" iznini verin ve kurun.
   Veya USB ile: `adb install -r app-release.apk`

### Veri kaynağı

- **Telefonda (varsayılan):** kurulumdan sonra hiçbir ayar gerekmez. Ayarlar → Veri kaynağı → Borsa ile borsa seçilebilir; "Borsa bağlantısını test et" erişimi kontrol eder. Her borsanın verisi ayrı saklanır, seriler karışmaz. İlk açılışta her parite için son 24 saatin 1 dakikalık mumları (1440 adet) ve açılan grafik için geçmiş mumlar indirilir; sonraki yenilemelerde yalnızca yeni kapanan mumlar çekilir. Uygulama ön plandayken çalışır; arka planda veri indirmez.
- **Harici backend:** aşağıdaki adımlar.

### Harici backend bağlantısı

1. Telefon ve backend bilgisayarı **aynı Wi-Fi ağında** olmalı.
2. Bilgisayarın yerel IP'sini bulun: Windows `ipconfig`, macOS/Linux `ip addr` / `ifconfig` (ör. `192.168.1.100`).
3. Güvenlik duvarında TCP **8000** portuna gelen bağlantılara izin verin.
4. Uygulamada **Ayarlar → Backend IP adresi / Port** girin → **Bağlantıyı test et** → **Kaydet**.
5. Android Emulator'de "Android Emulator adresini kullan (10.0.2.2)" düğmesini kullanın (emülatörde ilk açılışta otomatik seçilir).

Uygulamada internete açık bir adres veya API anahtarı gömülü değildir. Yerel ağda düz HTTP kullanıldığı için cleartext trafiğe izin verilmiştir; backend'i internete açacaksanız önüne HTTPS ters vekil (ör. Caddy/Nginx) koyun.

### Kaynaktan derleme

```bash
cd android
./gradlew testDebugUnitTest      # birim + Robolectric arayüz testleri
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
```

Gereksinimler: JDK 17+, Android SDK (platform 35, build-tools 35). `local.properties` içine `sdk.dir=...` yazın veya `ANDROID_HOME` ayarlayın.

**İmzalama:** `android/keystore.properties` dosyası varsa (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) release APK bu anahtarla imzalanır; yoksa debug anahtarıyla imzalanır (kurulabilir, ama Play Store için uygun değildir). Güncellemelerin mevcut kurulumun üzerine yüklenebilmesi için aynı anahtarı saklayın.

### GitHub Actions ile derleme

Her push'ta `.github/workflows/build.yml`: backend testleri → release APK derleme + `apksigner` doğrulaması → birim ve Robolectric arayüz testleri → (main dalında, testler geçerse) APK `v1.0.0` GitHub Release'ine yüklenir:
https://github.com/nuri2978/ai-crypto-trader/releases/tag/v1.0.0

Kalıcı imza için depo ayarlarında (Settings → Secrets and variables → Actions) iki secret tanımlayın: `KEYSTORE_BASE64` (keystore dosyasının base64'ü) ve `KEYSTORE_PASSWORD` (anahtar alias'ı `aicryptotrader`). Tanımlı değilse her derleme runner'ın geçici debug anahtarıyla imzalanır; bu durumda yeni sürümü kurmadan önce eskisini kaldırmanız gerekir.

### V1.1 – AI sinyalleri, sanal portföy, arka plan ve bildirimler

- **Sinyaller sekmesi:** Her coin için seçilen süre (6 ay – 3 yıl) kadar 1 saatlik kapanmış mum indirilir, telefonda lojistik regresyon modeli eğitilir (özellikler: RSI 14, MACD histogramı, EMA 20/50/200 uzaklığı, Bollinger %B, 1/4/24 saatlik getiri, hacim z-skoru, 24 saatlik oynaklık; hedef: 4 saat sonra fiyatın %0,2'den fazla yükselmesi). Verinin son %20'si eğitimde kullanılmaz; doğruluk, sabit tahmin, AUC ve %0,1 komisyonlu geriye dönük test (model stratejisi vs al-tut) bu görülmemiş dönemde hesaplanır. Model zayıfsa ekranda açıkça uyarı gösterilir. Eğitim tahminlerinin en üst %15'i AL, en alt %15'i SAT eşiğidir.
- **Sanal portföy sekmesi:** 10.000 USDT sanal bakiye (sıfırlanabilir), anlık son fiyattan %0,1 komisyonlu al/sat, pozisyonlar, gerçekleşmiş/gerçekleşmemiş kâr-zarar, işlem geçmişi, isteğe bağlı sinyallere göre otomatik sanal işlem.
- **Arka plan:** WorkManager ile 15 dakikada bir (Android'in izin verdiği en kısa periyot) yeni kapanan 1s mum değerlendirilir; yeniden başlatmadan sonra da sürer.
- **Bildirimler:** Bir coinin sinyali AL veya SAT'a *değiştiğinde* bildirim (aynı fırsat tekrar bildirilmez). Sesli / sessiz / kapalı; 1 saat, 8 saat veya süresiz susturma. Android 13+ bildirim izni istenir.
- Gate.io en fazla ~10.000 mum geçmiş verdiği için Gate seçiliyken 1 saatlik eğitim verisi ~13 ay ile sınırlanır.

**Gerçek veriyle ölçülen sonuç (CI canlı testi, 2 yıl BTC/ETH/SOL 1s, Binance):** test doğruluğu sabit tahminle aynı, AUC 0,51–0,56, model stratejisi test döneminde al-tut'tan kötü (ör. BTC −19,2 % vs −3,8 %). Yani bu basit model piyasayı öngörmede anlamlı bir üstünlük göstermedi; sinyaller eğitim/deneme amaçlıdır.

### Mimari

```
com.aicryptotrader.app
├── domain/        model (Candle, Ticker, Timeframe, AppError…) · indicators (saf Kotlin, birim testli)
├── data/          remote (Retrofit + DTO + doğrulama) · local (Room) · settings (DataStore) · MarketRepository
├── ui/            theme · components (Canvas grafikler, ortak kartlar) · common (Poller)
│                  dashboard · detail · analysis · settings · navigation
└── AppContainer   elle bağımlılık enjeksiyonu
```

Sonraki sürümler için genişleme noktaları: yeni özellikler (AI sinyalleri, sanal portföy, işlem geçmişi, risk yönetimi, SL/TP simülasyonu, alarm/bildirim) `domain/` altında kendi modelleri, `data/` altında kendi repository'leri ve `ui/` altında kendi ekranlarıyla eklenir; `AppContainer`'a kaydedilir ve `Routes`'a bir rota eklenir. Farklı borsalar backend tarafında `EXCHANGE_ID` / CCXT ile, uygulama tarafında `symbols` listesi backend'den geldiği için kod değişikliği olmadan desteklenir. Göstergeler `IndicatorSet` üzerinden tek noktadan hesaplandığı için sinyal motoru aynı verileri kullanabilir.
