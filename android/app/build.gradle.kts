import java.util.Properties
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 发布签名：keystore.properties 位于 Android 工程根目录，已被 .gitignore 忽略，禁止提交。
// 缺失时 debug 构建正常；任何 release 打包/签名任务会在任务图就绪时失败，绝不回退 debug 签名。
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseSigning = keystorePropsFile.isFile
val signingMode = if (!hasReleaseSigning) "standard" else
    keystoreProps.getProperty("signingMode", "standard").trim().lowercase().also {
        require(it == "standard" || it == "lineage") {
            "keystore.properties 的 signingMode 只能是 standard 或 lineage，当前=$it"
        }
    }
val releaseSigning: Map<String, String> = if (!hasReleaseSigning) emptyMap() else
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword").associateWith { key ->
        keystoreProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
            ?: error("keystore.properties 缺少必填项：$key（该文件禁止提交到仓库）")
    }

android {
    namespace = "dev.localaudio.player"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.localaudio.player"
        minSdk = 34
        targetSdk = 36
        versionCode = 17
        versionName = "1.5.0-alpha.1"
        manifestPlaceholders["appLabel"] = "澄音"
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.1"
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val ksFile = rootProject.file(releaseSigning.getValue("storeFile"))
                require(ksFile.isFile) { "keystore.properties 的 storeFile 不存在：${ksFile.path}" }
                storeFile = ksFile
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // QA 验收包：-Pqa=true 时使用独立包名 dev.localaudio.player.qa.integration，与资料验收隔离。
            if (providers.gradleProperty("qa").orNull == "true") {
                applicationIdSuffix = ".qa.integration"
                manifestPlaceholders["appLabel"] = "澄音 1.5 验收"
            }
        }
        release {
            isMinifyEnabled = false
            // 绝不回退 debug 签名；无配置时由下方任务图门禁拦截，lineage 模式产出未签名包。
            signingConfig = if (hasReleaseSigning && signingMode == "standard") {
                signingConfigs.getByName("release")
            } else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
ksp(libs.androidx.room.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation("dev.usbdac:usbdac:0.2.6")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// 缺少发布签名配置时，release 打包/签名任务在任务执行前失败；IDE sync / debug / lintRelease 不受影响。
gradle.taskGraph.whenReady {
    val appPath = project.path
    val releaseTasks = allTasks.filter {
        it.project.path == appPath &&
            it.name.matches(Regex("(assemble|bundle|package|sign|validateSigning).*Release"))
    }
    if (releaseTasks.isEmpty()) return@whenReady
    if (!hasReleaseSigning) {
        throw GradleException(
            "缺少发布签名配置：请创建 android/keystore.properties（已在 .gitignore 中忽略，禁止提交）。" +
                "必填：storeFile / storePassword / keyAlias / keyPassword；可选 signingMode=standard|lineage。" +
                "debug 构建与 lintRelease 不受影响。"
        )
    }
    if (signingMode == "lineage") {
        logger.warn("A1 lineage 模式：Gradle 只产出未签名 release APK（app-release-unsigned.apk），发布前必须执行受控 apksigner --lineage 步骤。")
    }
}
