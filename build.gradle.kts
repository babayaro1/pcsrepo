import com.android.build.gradle.BaseExtension
import com.lagradost.cloudstream3.gradle.CloudstreamExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

buildscript {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }

    dependencies {
        classpath("com.android.tools.build:gradle:8.7.3")
        // CloudStream gradle eklentisi: .cs3 ve plugins.json üretir
        classpath("com.github.recloudstream:gradle:-SNAPSHOT")
        // CloudStream'in güncel stub'ları Kotlin 2.4 metadata'sıyla derlendiği için daha eski derleyici okuyamaz
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

fun Project.cloudstream(configuration: CloudstreamExtension.() -> Unit) =
    extensions.getByName<CloudstreamExtension>("cloudstream").configuration()

fun Project.android(configuration: BaseExtension.() -> Unit) =
    extensions.getByName<BaseExtension>("android").configuration()

// GitHub Actions içinde GITHUB_REPOSITORY = "kullanici/PersonalCloudStreamRepo"
val githubRepository: String = System.getenv("GITHUB_REPOSITORY") ?: "KULLANICI_ADI/PersonalCloudStreamRepo"
// sources.json'un çekileceği adres. Dal adı (main) değişirse SOURCES_BRANCH ile ezilebilir.
val sourcesBranch: String = System.getenv("SOURCES_BRANCH") ?: "main"
val sourcesUrl = "https://raw.githubusercontent.com/$githubRepository/$sourcesBranch/sources.json"

subprojects {
    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")
    apply(plugin = "com.lagradost.cloudstream3.gradle")

    cloudstream {
        setRepo(githubRepository)
    }

    // CI, her modül için "git commit sayısı" tabanlı tek yönlü artan sürüm verir (CS_VERSION_<MODÜL>).
    // Böylece yalnızca değişen eklentiler uygulamada "güncelleme var" olarak görünür.
    val ciVersion = System.getenv("CS_VERSION_${project.name.uppercase()}")?.toIntOrNull()
    // Kısa commit kimliği: TV/telefonda hangi derlemenin yüklü olduğunu kesin görmek için.
    val shortSha = System.getenv("GITHUB_SHA")?.take(7)

    afterEvaluate {
        ciVersion?.let { version = it }
        // Sürüm, CloudStream'in eklenti listesinde açıklamanın başında görünür: "[v4] ..."
        val cs = extensions.getByName<CloudstreamExtension>("cloudstream")
        cs.description?.let { if (!it.startsWith("[v")) cs.description = "[v$version] $it" }
    }

    android {
        namespace = "com.personalrepo.${project.name.lowercase()}"

        defaultConfig {
            minSdk = 21
            compileSdkVersion(35)
            targetSdk = 35
            buildConfigField("String", "SOURCES_URL", "\"$sourcesUrl\"")
            val versionLabel = (ciVersion?.let { "v$it" } ?: "yerel derleme") + (shortSha?.let { " ($it)" } ?: "")
            buildConfigField("String", "PLUGIN_VERSION", "\"$versionLabel\"")
        }

        buildFeatures.buildConfig = true

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }

        // Ortak çekirdek (alan adı çözümleyici) her modüle derleme zamanında dahil edilir
        // ve ortak testler her modülün birim testlerine eklenir.
        sourceSets.getByName("main").java.srcDir("$rootDir/shared/src/main/kotlin")
        sourceSets.getByName("test").java.srcDir("$rootDir/shared/src/test/kotlin")

        tasks.withType<KotlinJvmCompile> {
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_1_8) // Zorunlu
                freeCompilerArgs.addAll(
                    "-Xno-call-assertions",
                    "-Xno-param-assertions",
                    "-Xno-receiver-assertions"
                )
            }
        }
    }

    dependencies {
        val cloudstream by configurations
        val implementation by configurations
        val compileOnly by configurations
        val testImplementation by configurations

        // CloudStream sınıflarının stub'ları
        cloudstream("com.lagradost:cloudstream3:pre-release")

        // Uygulama çalışma zamanında kendi coroutines sürümünü sağlar; pakete eklenmez.
        compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

        implementation(kotlin("stdlib"))
        // app.get(...) gibi CloudStream HTTP API'lerinin tipleri ve HTML ayrıştırma için yeni sağlayıcılarda gerekir
        implementation("com.github.Blatzar:NiceHttp:0.4.18")
        implementation("org.jsoup:jsoup:1.22.1")
        // ÖNEMLİ: Jackson 2.13.1 üstüne çıkmayın (eski Android cihazlarla uyumsuz).
        implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1")

        testImplementation("junit:junit:4.13.2")
        testImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
    }
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
