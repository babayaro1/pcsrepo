// Sürüm: yerel derlemede bu değer kullanılır; GitHub Actions modül başına otomatik artan sürüm verir.
version = 1

cloudstream {
    description = "en yeni dizileri güvenli ve hızlı şekilde sunar. Adres sources.json'dan gelir."
    authors = listOf("keyiflerolsun", "muratcesmecioglu", "PersonalCloudStreamRepo")

    /**
     * 0: Down, 1: Ok, 2: Slow, 3: Beta-only
     */
    status = 1

    tvTypes = listOf("TvSeries", "Movie")
    language = "tr"
}
