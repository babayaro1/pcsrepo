rootProject.name = "PersonalCloudStreamRepo"

// Kök dizindeki build.gradle.kts içeren her klasör otomatik olarak bir eklenti modülü olur.
// Yeni sağlayıcı eklemek için klasörü oluşturmanız yeterlidir (bkz. README.md).
// Geçici olarak devre dışı bırakmak için klasör adını aşağıdaki listeye yazın.
val disabled = listOf<String>()

File(rootDir, ".").eachDir { dir ->
    if (!disabled.contains(dir.name) && File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory }?.forEach { block(it) }
}
