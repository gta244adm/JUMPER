
plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}
val pagerUrl = System.getenv("PAGER_URL").orEmpty()
require(pagerUrl.startsWith("https://")) { "Defina PAGER_URL com o endereço https do seu PAGER" }
android {
    namespace = "app.pager"
    compileSdk = 35
    // Chave fixa (segredos do GitHub) para o APK novo instalar por cima do antigo.
    val keyFile = System.getenv("APK_KEY_FILE")
    if (!keyFile.isNullOrEmpty()) signingConfigs.getByName("debug") {
        storeFile = file(keyFile)
        storeType = "pkcs12"
        storePassword = System.getenv("APK_KEY_PASSWORD")
        keyAlias = "pager"
        keyPassword = System.getenv("APK_KEY_PASSWORD")
    }
    defaultConfig {
        applicationId = "app.pager"
        minSdk = 26
        targetSdk = 34
        versionCode = System.getenv("BUILD_NUMBER")?.toInt() ?: 1
        versionName = "1.0.$versionCode"
        buildConfigField("String", "PAGER_URL", "\"$pagerUrl\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("io.getstream:stream-webrtc-android:1.3.10") }
