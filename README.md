# PersonalCloudStreamRepo

Android TV ve Android Box üzerindeki **CloudStream 3** için kişisel eklenti deposu.

* Her içerik sağlayıcı **bağımsız bir Gradle modülüdür** (bir sağlayıcının hatası diğerlerini etkilemez).
* Kaynak alan adları **kodda değil**, tek bir [`sources.json`](sources.json) dosyasında tutulur. GitHub üzerinde bir satırı değiştirmek yeterlidir; yeniden derleme, sürüm artırma ya da eklentiyi yeniden yükleme gerekmez.
* GitHub Actions kodu test eder, derler, `.cs3` dosyalarını `builds` dalına yayınlar ve kaynakların erişilebilirliğini düzenli kontrol eder.
* Hosting, VPS, PHP, MySQL gerekmez. Her şey GitHub üzerinde çalışır.

> **Yasal not:** Bu depoya yalnızca kullanım hakkına (lisans/izin) sahip olduğunuz kaynakları ekleyin. Dahil gelen örnek sağlayıcı, Blender Vakfı'nın CC-BY lisanslı açık filmlerini kullanır.

---

## 1. Dizin yapısı

```
PersonalCloudStreamRepo/
├── sources.json              ← TÜM kaynak adresleri burada (elle düzenlenir)
├── status.json               ← kaynak durum raporu (Actions yazar)
├── repo.json                 ← CloudStream'in okuduğu depo tanımı
├── build.gradle.kts          ← ortak derleme ayarları
├── settings.gradle.kts       ← build.gradle.kts içeren her klasörü otomatik modül yapar
├── gradlew, gradlew.bat, gradle/wrapper/
├── shared/                   ← tüm modüllerin kullandığı çekirdek (adres çözümleyici)
│   └── src/{main,test}/kotlin/com/personalrepo/shared/
├── OpenMovies/               ← örnek sağlayıcı modülü (CC-BY içerik)
├── scripts/sources_tool.py   ← sources.json doğrulama + durum kontrolü (yalnızca Python std. kütüphane)
└── .github/workflows/
    ├── build.yml             ← test + derleme + builds dalına yayın
    └── sources.yml           ← 6 saatte bir kaynak durumu → status.json
```

`plugins.json` depoda tutulmaz; derleme sırasında üretilir ve `builds` dalına konur.

---

## 2. GitHub'a yükleme (adım adım)

### 2.1 Depoyu oluştur
1. <https://github.com/new> → depo adı: **`PersonalCloudStreamRepo`** → **Public** (CloudStream'in dosyaları indirebilmesi için herkese açık olmalı) → *Create repository*. README/lisans eklemeyin.
2. Aşağıdaki komutlarda `KULLANICI_ADI` yerine GitHub kullanıcı adınızı yazın.

### 2.2 Önce yer tutucuyu düzelt
[`repo.json`](repo.json) içindeki `KULLANICI_ADI` ifadesini kendi kullanıcı adınızla değiştirin (PowerShell):

```powershell
(Get-Content repo.json -Raw) -replace 'KULLANICI_ADI','GERCEK_KULLANICI_ADINIZ' | Set-Content repo.json -Encoding utf8
```

> `builds` dalındaki `repo.json` kopyasını Actions otomatik doğru kullanıcı adıyla üretir; yine de ana daldaki dosyayı da düzeltmeniz önerilir.

### 2.3 Kodu gönder
```powershell
git init -b main
git add .
git commit -m "İlk sürüm"
git remote add origin https://github.com/KULLANICI_ADI/PersonalCloudStreamRepo.git
git push -u origin main
```

### 2.4 Actions izinlerini aç (bir kez)
Depo → **Settings → Actions → General**
* *Actions permissions*: **Allow all actions and reusable workflows**
* *Workflow permissions*: **Read and write permissions** → Save

### 2.5 İlk derlemeyi izle
Depo → **Actions** sekmesi → **Build** çalışmasının yeşil olmasını bekleyin (ilk seferde birkaç dakika sürer). Başarılı olunca `builds` dalı oluşur ve içinde `OpenMovies.cs3`, `plugins.json`, `repo.json` bulunur.

Başarısız olursa `builds` dalına **hiçbir şey yazılmaz**; son çalışan sürüm olduğu gibi kalır.

### 2.6 Nihai CloudStream depo adresi

```
https://raw.githubusercontent.com/KULLANICI_ADI/PersonalCloudStreamRepo/builds/repo.json
```

---

## 3. Android TV / Android Box üzerinde kurulum

Yalnızca **depo adı** ve **URL** girmeniz yeterlidir.

1. CloudStream 3'ü açın → **Ayarlar → Eklentiler** (Extensions).
2. **Depo ekle** (Add repository) seçeneğine gelin.
3. **Depo adı:** `PersonalCloudStreamRepo`
4. **URL:** yukarıdaki nihai adres.
5. Depo listesinde açılır; **Açık Filmler (Örnek)** eklentisini seçip **İndir**'e basın.
6. Ana ekrandaki sağlayıcı listesinden **Açık Filmler (Örnek)** kaynağını seçin.

TV kumandasıyla uzun adres yazmak zordur. Kolaylaştırmak için:
* Adresi bir kısaltma servisiyle kısaltıp (ör. `cutt.ly`) CloudStream'e kısa adresi girebilirsiniz; yönlendirmeyi takip eder.
* Ya da telefonunuzdaki CloudStream'e ekleyip yedekten (Ayarlar → Yedekleme) TV'ye aktarabilirsiniz.

### Eklenti ayarları / manuel yenileme
Eklentiler listesinde **Açık Filmler (Örnek)** yanındaki dişli simgesine basın. Açılan pencerede kaynağın çözümlenen adresi, durumu (doğrulandı / önbellek / son geçerli adres) ve varsa hata nedeni görünür. **Yenile** düğmesi önbelleği geçersiz kılıp `sources.json`'u GitHub'dan yeniden indirir.

---

## 4. Alan adlarını yönetme: `sources.json`

Biçim düz bir sözlüktür: `"anahtar": "https://alanadi.tld"`

```json
{
  "open_movies": "https://download.blender.org",
  "source2": "https://example.org"
}
```

**Adres değiştirmek için:** GitHub'da `sources.json` dosyasını açın → kalem simgesi → ilgili satırı düzenleyin → *Commit changes*. Hepsi bu. Eklenti bir sonraki açılışta (en geç 10 dakika içinde; elle yenilemede anında) yeni adresi alır. Derleme ya da sürüm artırma gerekmez.

> `raw.githubusercontent.com` içeriği kısa süreli (birkaç dakika) önbellekleyebilir. Eklenti, manuel yenilemede önbellek kırıcı parametre kullanır.

Kurallar: yalnızca `https`, IP adresi / `localhost` / yerel alan adı yok, sorgu (`?`) ve parça (`#`) yok. `_` ile başlayan anahtarlar açıklama sayılır ve yok sayılır.

### Eklenti yeni adrese nasıl güvenir? (koruma katmanları)

Yeni bir adres aşağıdaki **hepsini** geçmedikçe kullanılmaz; geçemezse **son doğrulanmış adres** kullanılmaya devam eder:

| Kontrol | Yakalanan durum |
|---|---|
| Adres biçimi (https, IP/yerel ad yok) | yazım hatası, tehlikeli adres |
| DNS çözümleme | var olmayan alan adı (**NXDOMAIN**) |
| Bağlantı zaman aşımı (8 sn) | cevap vermeyen sunucu |
| HTTP durum kodu (2xx olmalı) | 404 / 5xx hataları |
| Yönlendirme kuralı | başka alan adına yönlendiren adres reddedilir (resmi yeni adres doğrudan yazılmalı) |
| **Kimlik izi** (`identityMarker`) | adres, yetkili kaynağın içeriğini sunmuyorsa (başka siteye ait alan adı) reddedilir |

Ayrıca: `sources.json` bozuksa, boşsa, GitHub'a ulaşılamıyorsa eklenti **son geçerli yapılandırmayı** (telefona/TV'ye kalıcı kaydedilmiş) kullanır. Tek bir bozuk satır diğer kaynakları etkilemez.

**Kimlik izi nedir?** Her sağlayıcı kodunda, doğru kaynağa ait olduğunu kanıtlayan ve alan adı değişse bile aynı kalan bir metin tanımlar (ör. belirli bir dosya adı, site başlığı, API alanı). Adres değiştiğinde bu iz yeni adreste bulunmalıdır. Bu iz bir **adres değildir**; kodda adres tutulmaz.

---

## 5. Kaynak durum kontrolü

`sources.yml` workflow'u 6 saatte bir (ve `sources.json` değişince, ve elle **Actions → Kaynak Durumu → Run workflow** ile) her kaynağı dener ve [`status.json`](status.json) dosyasına yazar:

```json
{
  "generatedAt": "2026-12-11T22:48:27Z",
  "sources": {
    "open_movies": {
      "url": "https://download.blender.org",
      "checkedAt": "2026-12-11T22:48:27Z",
      "httpStatus": 200,
      "state": "ok",
      "error": null,
      "ok": true,
      "responseMs": 230
    }
  }
}
```

`state` değerleri: `ok`, `http_error`, `dns_error`, `timeout`, `tls_error`, `error`, `invalid_config`. Gereksiz commit üretmemek için durum değişmediyse dosya en fazla 24 saatte bir yenilenir.

Yerelde çalıştırma:

```powershell
python scripts/sources_tool.py validate
python scripts/sources_tool.py check --out $env:TEMP\status.json
```

---

## 6. Yeni kaynak (sağlayıcı) ekleme

1. `OpenMovies` klasörünü kopyalayıp yeniden adlandırın (ör. `BenimKaynak`). Klasör `build.gradle.kts` içerdiği sürece otomatik modül olur.
2. Paket adını `com.personalrepo.benimkaynak` yapın (küçük harf klasör adı; `namespace` buna göre otomatik atanır) ve sınıf adlarını değiştirin.
3. Sağlayıcı sınıfı `DynamicMainAPI(SPEC)` türetir. `SPEC` içinde **adres yazmayın**:
   ```kotlin
   val SPEC = SourceSpec(
       key = "benim_kaynak",                 // sources.json anahtarı
       identityMarker = "sitede-hep-geçen-iz", // adresin doğru siteye ait olduğunu kanıtlar
       probePath = "/",                      // doğrulama isteğinin yolu
   )
   ```
4. Ağ çağrılarını `withSource { base -> ... }` içinde yapın: hata olursa adres otomatik yeniden çözülür ve bir kez daha denenir.
5. `sources.json`'a `"benim_kaynak": "https://..."` satırını ekleyin.
6. `git push` → Actions derler ve yayınlar. Mevcut kaynakları değiştirmek için yalnızca ilgili modül klasörünü düzenleyin.

Bir modülü geçici devre dışı bırakmak için klasör adını [`settings.gradle.kts`](settings.gradle.kts) içindeki `disabled` listesine yazın.

---

## 7. Sürümleme

* Domain değişikliği: sürüm **gerekmez**.
* Kod değişikliği: Actions her modül için *o modülü ya da `shared/` kodunu değiştiren commit sayısını* sürüm yapar. Sadece değişen eklentiler CloudStream'de "güncelleme var" olarak görünür.
* Yerel derlemede modülün `build.gradle.kts` içindeki `version` değeri kullanılır.

---

## 8. Yerel geliştirme

Gereksinimler: JDK 17, Android SDK (`ANDROID_HOME`), Python 3 (yalnızca betikler için).

```powershell
.\gradlew test                      # birim testleri (26 test)
.\gradlew make makePluginsJson      # OpenMovies\build\OpenMovies.cs3 ve build\plugins.json
```

Testler gerçek HTTP davranışını yerel bir sahte sunucuyla dener: önbellek, zorla yenileme, adres değişimi, NXDOMAIN, zaman aşımı, HTTP hatası, yönlendirme, bozuk JSON, kimlik izi, son geçerli yapılandırmanın uygulama yeniden başlayınca korunması ve kaynakların birbirinden bağımsızlığı.

### Bilinen sınırlar
* İlk kurulumda hem `sources.json`'a hem de kaynağa ulaşılamıyorsa doğrulanmış adres olmadığı için eklenti hata gösterir (güvenlik gereği doğrulanmamış adres kullanılmaz).
* `raw.githubusercontent.com` CDN'i değişikliği normal akışta birkaç dakika geç yansıtabilir; manuel **Yenile** bunu aşar.
* CloudStream API'si sık değişir. Derleme hatası alırsanız [resmi şablonun](https://github.com/recloudstream/TestPlugins) `build.gradle.kts` sürümleriyle karşılaştırın.
