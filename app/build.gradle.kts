import java.util.Properties
import java.nio.charset.CharacterCodingException
import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 发布签名：keystore.properties 位于仓库根目录，已被 .gitignore 忽略，禁止提交。
// 缺失时 debug 构建正常；任何 release 打包/签名任务会在任务图就绪时失败，绝不回退 debug 签名。
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        // UTF-8 (optionally BOM), retaining legacy ISO-8859-1 and Java property escapes.
        val bytes = keystorePropsFile.readBytes()
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            bytes.toString(Charsets.ISO_8859_1)
        }
        text.reader().use { load(it) }
    }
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

val revision = providers.gradleProperty("sourceSha").orNull ?: "unknown"
val qaBuild = providers.gradleProperty("qa").orNull == "true"
val fullLossless = providers.gradleProperty("losslessCodecs").orNull == "true"

android {
    namespace = "dev.localaudio.player"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.localaudio.player"
        minSdk = 34
        targetSdk = 36
        if (qaBuild) {
            testInstrumentationRunner = "dev.localaudio.player.OfflineTraceProbe"
        }
        versionCode = 48
        require(revision == "unknown" || revision.matches(Regex("[0-9a-f]{40}")))
        buildConfigField("String", "SOURCE_SHA", "\"$revision\"")
        buildConfigField("int", "SCHEMA_VERSION", "1")
        manifestPlaceholders["traceRevision"] = revision
        manifestPlaceholders["traceCode"] = versionCode.toString()
        versionName = "1.6.0-preview.16"
        manifestPlaceholders["appLabel"] = "澄音"
        ndk {
            val qaAbi = providers.gradleProperty("qaAbi").orNull
            require(qaAbi == null || (qaBuild &&
                qaAbi in setOf("arm64-v8a", "x86_64"))) { "qaAbi 仅用于 arm64-v8a 或 x86_64 独立验收构建" }
            if (qaAbi == "x86_64") {
                require(listOf("liboboe.so", "libc++_shared.so").all {
                    project.file("src/main/jniLibs/x86_64/$it").isFile
                }) { "请按 docs/CODECS.md 在隔离构建副本准备 x86_64 运行库" }
            }
            abiFilters += (qaAbi ?: "arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DCHENGYIN_REQUIRE_CODECS=" + (if (fullLossless) "ON" else "OFF")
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
            if (qaBuild) {
                applicationIdSuffix = ".qa.integration"
                manifestPlaceholders["appLabel"] = "澄音 1.6 P16"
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
        buildConfig = true
    }

    packaging {
        resources {
            merges += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// The app imports Rounded (including AutoMirrored.Rounded) only. Build from
// the upstream classes, not a fork of the vectors. Compile and package the
// same subset: adding a different family must fail compilation, not playback.
val iconArchive = configurations.create("iconArchive") {
    isCanBeConsumed = false
    isTransitive = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
    }
}
val extractIcons by tasks.registering(Sync::class) {
    from(iconArchive.elements.map { zipTree(it.single().asFile) })
    include("classes.jar")
    into(layout.buildDirectory.dir("icons/upstream"))
}
val roundedIcons by tasks.registering(Jar::class) {
    dependsOn(extractIcons)
    archiveFileName.set("material-icons-rounded.jar")
    destinationDirectory.set(layout.buildDirectory.dir("icons"))
    from(layout.buildDirectory.file("icons/upstream/classes.jar").map { zipTree(it.asFile) })
    // Leave metadata, licences and any non-icon classes intact.
    for (family in listOf("filled", "outlined", "sharp", "twotone")) {
        exclude("androidx/compose/material/icons/**/$family/**")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // This AAR has no Android resources or components. Re-audit before upgrading.
    add(iconArchive.name, "androidx.compose.material:material-icons-extended-android:1.7.8")
    implementation(libs.androidx.compose.material.icons.core)
    implementation(files(roundedIcons))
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
            "缺少发布签名配置：请在仓库根目录创建 keystore.properties（已在 .gitignore 中忽略，禁止提交）。" +
                "必填：storeFile / storePassword / keyAlias / keyPassword；可选 signingMode=standard|lineage。" +
                "debug 构建与 lintRelease 不受影响。"
        )
    }
    if (qaBuild) throw GradleException("正式构建禁止使用 -Pqa=true 或 QA 专用 ABI。")
    if (!fullLossless) throw GradleException("正式构建必须准备无损解码库并指定 -PlosslessCodecs=true。")
    if (revision == "unknown" || revision.all { it == '0' }) {
        throw GradleException("正式构建必须通过 -PsourceSha 指定当前源码的完整 Git 提交号。")
    }
    if (signingMode == "lineage") {
        logger.warn("A1 lineage 模式：Gradle 只产出未签名 release APK（app-release-unsigned.apk），发布前必须执行受控 apksigner --lineage 步骤。")
    }
}

// Keep the corresponding notices available offline even when the optional codecs are linked.
val syncLegalAssets = tasks.register<Sync>("syncLegalAssets") {
    from(rootProject.projectDir) {
        include("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md", "licenses/**", "docs/CODECS.md")
    }
    into(layout.buildDirectory.dir("generated/legalAssets/legal"))
}
// No inherited QA catalogue, even when using the QA package ID. Private data is a separate
// explicit local comparison mode; distribution builds are empty of unreviewed EQ datasets.
val privateEqQa = providers.gradleProperty("privateEqQa").orNull.let {
    require(it == null || it == "false" || it == "true") { "invalid privateEqQa" }; it == "true"
}
require(!privateEqQa || qaBuild) { "privateEqQa requires -Pqa=true" }
val gateScript = rootProject.file("tools/publicdist/gate.py")
val pythonCommand = providers.gradleProperty("publicGatePython").orNull?.let { listOf(it) }
    ?: if (System.getProperty("os.name").startsWith("Windows", true)) listOf("py", "-3") else listOf("python3")
fun publicGate(vararg args:String) {
    val process = ProcessBuilder(pythonCommand + listOf("-B",gateScript.absolutePath) + args)
        .directory(rootProject.projectDir).inheritIO().start()
    check(process.waitFor() == 0) { "Public distribution gate failed (see audit above)." }
}
val curatedAssets = tasks.register<Sync>("stageEqAssets") {
    from("src/main/assets") { include("headphones.json","eq/NOTICE.txt","eq/LICENSE.txt") }
    into(layout.buildDirectory.dir("generated/eqAssets-public"))
}
val auditPublicInputs = tasks.register("auditPublicInputs") {
    doLast { publicGate("inputs", rootProject.projectDir.absolutePath) }
}
// No release source set can ever reference private assets, even via raw AGP task names.
// Replace (do not append to) the AGP default main asset root.
android.sourceSets.getByName("main").assets.setSrcDirs(listOf(curatedAssets.map { it.destinationDir },layout.buildDirectory.dir("generated/legalAssets")))
tasks.named("preBuild").configure { dependsOn(curatedAssets, syncLegalAssets, auditPublicInputs) }
if (privateEqQa) {
    // SourceSet.srcDir rejects Provider directly (AGP); pass the concrete directory
    // also used by Sync. Explicit dependency below retains generation before merge.
    val privateDebugAssetDir = layout.buildDirectory.dir("generated/eqReferences-privateDebug").get().asFile
    val privateDebugAssets = tasks.register<Sync>("stagePrivateQaDebugEqAssets") {
        from("src/main/assets") {
            include("eq/parametric_profiles.tsv.gz.bin","eq/preset_library.tsv.gz.bin")
        }
        into(privateDebugAssetDir)
    }
    android.sourceSets.getByName("debug").assets.srcDir(privateDebugAssetDir)
    tasks.named("preBuild").configure { dependsOn(privateDebugAssets) }
}
// Audit the *actual* package artifact even if the AGP packaging task is UP-TO-DATE.
// SingleArtifact providers follow AGP output locations for both APK and AAB variants.
androidComponents.onVariants { v ->
    if (v.buildType != "debug" || !privateEqQa) {
        val suffix = v.name.replaceFirstChar { it.uppercaseChar() }
        val apkOutput = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK)
        val bundleOutput = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE)
        val auditApk = tasks.register("audit"+suffix+"PublicApk") {
            dependsOn(apkOutput)
            doLast {
                val apks = apkOutput.get().asFile.walkTopDown().filter { it.isFile && it.extension=="apk" }.toList()
                require(apks.isNotEmpty()) { "no APK to audit" }
                apks.forEach { publicGate("check","apk",it.absolutePath) }
            }
        }
        val auditBundle = tasks.register("audit"+suffix+"PublicBundle") {
            dependsOn(bundleOutput)
            doLast { publicGate("check","aab",bundleOutput.get().asFile.absolutePath) }
        }
        tasks.matching { it.name=="assemble"+suffix }.configureEach { dependsOn(auditApk) }
        tasks.matching { it.name=="bundle"+suffix }.configureEach { dependsOn(auditBundle) }
    }
}
