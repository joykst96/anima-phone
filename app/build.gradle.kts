plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "app.anima.phone"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "app.anima.phone"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    // 엔진은 실행 파일이라 설치할 때 풀려 있어야 한다(lib*.so 이름이어야 풀린다)
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("engine-libs"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        // 배포용. 코드를 줄이거나 바꾸지 않아 시험한 것과 같게 돈다. 키는 이미 깔린 앱을 그대로 갱신할 수 있게 디버그용과 같은 것을 쓴다(키 파일은 저장소에 없다)
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// Robolectric이 쓰는 안드로이드 런타임. 홈 폴더(~/.m2)에 따로 받지 않게 여기서 받아 넘긴다.
val robolectricSdk: Configuration by configurations.creating { isTransitive = false }

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation(bom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
    debugImplementation(bom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    robolectricSdk("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")
}

// 엔진 실행 파일과 NPU 라이브러리: ../runner(빌드는 runner/build.sh), ../pkg에서 모은다
val copyEngineLibs by tasks.registering(Sync::class) {
    into(layout.buildDirectory.dir("engine-libs/arm64-v8a"))
    from("../runner") { include("engine"); rename { "libanima_$it.so" } }
    from("../pkg/ort-android/jni/arm64-v8a") { include("libonnxruntime.so") }
    from("../pkg/qnn-runtime-2.53/jni/arm64-v8a") { include("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV73Stub.so", "libQnnHtpV73Skel.so") }
    doLast {
        val missing = listOf("libanima_engine.so", "libonnxruntime.so", "libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV73Stub.so", "libQnnHtpV73Skel.so").filterNot { destinationDir.resolve(it).exists() }
        if (missing.isNotEmpty()) logger.warn("경고: $missing 이(가) 없어 이 APK로는 그림을 만들 수 없습니다. MAINTENANCE.md의 '준비'와 '빌드'를 보세요.")
    }
}
tasks.named("preBuild") { dependsOn(copyEngineLibs) }

val copyRobolectricSdk by tasks.registering(Copy::class) {
    from(robolectricSdk)
    into(layout.buildDirectory.dir("robolectric-sdk"))
}

tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricSdk)
    maxParallelForks = 1 // 램을 아끼려고 한 묶음씩. Gradle 2GB + 시험 1.5GB
    maxHeapSize = "1536m"
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-sdk").get().asFile.path)
    systemProperty("anima.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.path)
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
