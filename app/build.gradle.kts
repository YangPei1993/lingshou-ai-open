import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }

// 发布签名只从本地 keystore.properties 读取（已在 .gitignore 中，不入库）。没有该文件时 release 构建产出未签名包。
// 文件内容：storeFile=/绝对路径/release.jks、storePassword=…、keyAlias=…、keyPassword=…
val signingProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.lingshou.ai"
    compileSdk = 35
    defaultConfig { applicationId = "com.lingshou.ai"; minSdk = 26; targetSdk = 35; versionCode = 9; versionName = "5.3-dev" }
    // 仪器测试用 AndroidX Test（JUnit 4）。运行：ANDROID_SERIAL=<专用测试设备> ./gradlew :app:connectedDebugAndroidTest
    defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    // OCR 原生库只打包手机用的 ARM 架构（x86 只用于少数模拟器），避免安装包无谓变大。
    // CI 的 x86_64 模拟器需要额外打包 x86_64：只在命令行传 -PextraAbi=x86_64 时加入，平时出的包不变。
    defaultConfig { ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") + listOfNotNull(providers.gradleProperty("extraAbi").orNull) } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; aidl = true; buildConfig = true }
    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) create("release") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
}
dependencies {
    implementation(project(":core"))
    // 只用于界面层：Compose + Material 3；引擎、策略与服务不依赖它们。
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    // 后台虚拟屏（用户开启、默认关闭）：通过 Shizuku 以 shell 身份创建可信虚拟显示器。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // 本机文字识别（OCR）：中文模型随应用打包，在手机上识别目标窗口截图里的文字与位置；不需要 Play 服务，图像不上传。
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
}
