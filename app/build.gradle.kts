plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.voidlysmart"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "com.voidlysmart"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = if (providers.gradleProperty("android8").isPresent) 26 else 24
        targetSdk = 36
        versionCode = 16
        versionName = "0.6.6"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    splits {
        abi {
            isEnable = providers.gradleProperty("releaseAbis").isPresent
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true; aidl = true; buildConfig = true }
    if (providers.gradleProperty("preview").isPresent) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".preview"
            manifestPlaceholders["appLabel"] = "Voidly Preview"
        }
    }
    // Fixed Preview signing key (-PpreviewKeystore=/path, password in
    // VOIDLY_PREVIEW_KS_PASS): the default debug keystore is regenerated
    // per build machine, which made every Preview update uninstall-first.
    providers.gradleProperty("previewKeystore").orNull?.let { ks ->
        signingConfigs.create("preview") {
            storeFile = file(ks)
            storePassword = System.getenv("VOIDLY_PREVIEW_KS_PASS")
            keyAlias = "voidly-preview"
            keyPassword = System.getenv("VOIDLY_PREVIEW_KS_PASS")
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("preview")
    }
    providers.gradleProperty("cityAssets").orNull?.let { dir ->
        sourceSets.getByName("main").assets.srcDir(file(dir))
    }
    bundle.language.enableSplit = false
    packaging.resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all {
        it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("com.wireguard.android:tunnel:1.0.20260102")
    implementation("com.zaneschepke:amneziawg-android:2.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.json:json:20250107")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
