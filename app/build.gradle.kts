import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 本 fork 的 release 签名配置（密钥放在仓库外的 ~/.config，不进版本库）。
// 找不到配置时 release 仍可编译（退化为 unsigned），避免换机器编译时因缺密钥失败。
val forkKeystoreProps = file("${System.getProperty("user.home")}/.config/xmillet-fork/keystore.properties")
val forkSigningProps = if (forkKeystoreProps.exists()) {
    Properties().apply { forkKeystoreProps.inputStream().use { load(it) } }
} else {
    null
}

// Hook 侧源码指纹（排除 ui/ 纯界面目录）：仅当 Hook / Core / IPC / System / PowerKeeper
// 代码发生改动时指纹变化，纯 UI 改动覆盖安装时自动跳过热重载。
fun computeHookFingerprint(): String {
    val srcRoot = layout.projectDirectory.dir("src/main/java/io/github/univers629/millet").asFile
    val files = ArrayList<Pair<String, java.io.File>>()
    fun collect(dir: java.io.File, relBase: String) {
        if (!dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (relBase == "millet" && child.name == "ui") continue
                collect(child, "$relBase/${child.name}")
            } else if (child.isFile && (child.extension == "kt" || child.extension == "java")) {
                files.add("$relBase/${child.name}" to child)
            }
        }
    }
    collect(srcRoot, "millet")
    if (files.isEmpty()) return "0".repeat(64)

    val digest = MessageDigest.getInstance("SHA-256")
    for ((path, file) in files.sortedBy { it.first }) {
        digest.update(path.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(file.readBytes())
        digest.update(0)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val hookFingerprint = computeHookFingerprint()
val generatedHookFingerprintAssetsDir = layout.buildDirectory.dir("generated/hookFingerprint/assets")

android {
    namespace = "io.github.univers629.millet"
    compileSdk = 37
    // miuix 0.9.5-rc04 的 AAR 元数据要求 minCompileSdk=37 + minCompileMinorSdk=2，AGP 9.4 起会校验次版本
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.univers629.millet"
        minSdk = 33
        targetSdk = 37
        versionCode = 1469
        versionName = "1.4.6"
        buildConfigField("String", "HOOK_FINGERPRINT", "\"$hookFingerprint\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // CI 通过环境变量提供 PKCS12 密钥库（来自仓库 Secrets），本地无密钥时 release 产物保持未签名
    val releaseKeystorePath = providers.environmentVariable("RELEASE_KEYSTORE_PATH").orNull
    val hasReleaseKeystore = !releaseKeystorePath.isNullOrBlank() && file(releaseKeystorePath).exists()
    signingConfigs {
        // 本 fork：优先使用仓库外的本地密钥（~/.config/xmillet-fork/keystore.properties）
        if (forkSigningProps != null) {
            create("fork") {
                storeFile = file(forkSigningProps.getProperty("storeFile"))
                storePassword = forkSigningProps.getProperty("storePassword")
                keyAlias = forkSigningProps.getProperty("keyAlias")
                keyPassword = forkSigningProps.getProperty("keyPassword")
            }
        }
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = file(releaseKeystorePath)
                storeType = "PKCS12"
                storePassword = providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (forkSigningProps != null) {
                signingConfig = signingConfigs.getByName("fork")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }

    sourceSets["main"].assets.directories.add(generatedHookFingerprintAssetsDir.get().asFile.absolutePath)
}

val writeHookFingerprintAsset = tasks.register("writeHookFingerprintAsset") {
    val outDir = generatedHookFingerprintAssetsDir
    val fingerprintValue = hookFingerprint
    inputs.property("hookFingerprint", fingerprintValue)
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        dir.resolve("hook_fingerprint.txt").writeText(fingerprintValue)
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(writeHookFingerprintAsset)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    // 现代 LSPosed / LibXposed API (102.0.0，由框架注入运行时)
    compileOnly("io.github.libxposed:api:102.0.0")

    // LibXposed 服务端：让 LSPosed 能把本应用的设置以 RemotePreferences 递给 Hook 进程
    implementation("io.github.libxposed:service:102.0.0")

    // Jetpack Compose & Activity & Lifecycle
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.navigationevent:navigationevent:1.2.0")
    implementation("androidx.navigationevent:navigationevent-compose:1.2.0")

    // Miuix KMP UI 组件库、可变符号图标、导航、设置项与毛玻璃特效 (0.9.5-rc04，配套 CMP 1.13.0)
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-nav-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-material-android:0.9.5-rc04")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:0.9.5-rc04")

    // 返回栈持久化（rememberNavBackStack 的 JSON 编解码）使用
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    // 预测性返回开关需要反射 ApplicationInfo 的隐藏 API
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}

