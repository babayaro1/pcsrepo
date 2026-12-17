// Sürüm: yerel derlemede bu değer kullanılır; GitHub Actions modül başına otomatik artan sürüm verir.
version = 1

cloudstream {
    description = "Türkiye'nin en hızlı hd film izleme sitesi. Adres sources.json'dan gelir."
    authors = listOf("hexated", "keyiflerolsun", "PersonalCloudStreamRepo")

    /**
     * 0: Down, 1: Ok, 2: Slow, 3: Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries")
    language = "tr"
}
