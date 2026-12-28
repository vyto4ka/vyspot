import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("key.properties")
val hasReleaseKeystore = keystorePropertiesFile.exists()
if (hasReleaseKeystore) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val targetAbi =
    if (project.findProperty("target-platform") == "android-arm") "armeabi-v7a" else "arm64-v8a"

val helperDexFile = project.file("../../assets/helper/helper.dex")
val rustDataplaneSoFile = project.file("src/main/jniLibs/$targetAbi/libvyspot_dataplane.so")

fun sourcesNewerThan(output: File, vararg inputs: File): Boolean {
    if (!output.isFile || output.length() == 0L) return true
    val outputMtime = output.lastModified()
    return inputs.any { root ->
        when {
            !root.exists() -> false
            root.isFile -> root.lastModified() > outputMtime
            root.isDirectory -> root.walkTopDown().any { it.isFile && it.lastModified() > outputMtime }
            else -> false
        }
    }
}

val ensureHelperDex = tasks.register<Exec>("ensureHelperDex") {
    description = "Builds assets/helper/helper.dex via tool/build_helper_dex.sh when missing or stale."
    workingDir = project.projectDir
    commandLine("bash", "../../tool/build_helper_dex.sh", "--skip-tests")
    onlyIf {
        sourcesNewerThan(
            helperDexFile,
            project.file("../helper/src/main"),
            project.file("../helper/proguard.pro"),
            project.file("../../tool/build_helper_dex.sh"),
        )
    }
}

val ensureRustDataplane = tasks.register<Exec>("ensureRustDataplane") {
    description = "Builds libvyspot_dataplane.so for $targetAbi when missing or stale."
    workingDir = project.projectDir
    commandLine("bash", "../../tool/build_rust_android.sh", targetAbi)
    onlyIf {
        sourcesNewerThan(
            rustDataplaneSoFile,
            project.file("../../rust/vyspot-dataplane/src"),
            project.file("../../rust/vyspot-dataplane/Cargo.toml"),
            project.file("../../rust/vyspot-dataplane/Cargo.lock"),
            project.file("../../tool/build_rust_android.sh"),
        )
    }
}

tasks.named("preBuild") {
    dependsOn(ensureHelperDex, ensureRustDataplane)
}

android {
    namespace = "com.vyto4ka.vyspot"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.vyto4ka.vyspot"
        minSdk = 26
        targetSdk = 36
        versionCode = flutter.versionCode
        versionName = flutter.versionName

        ndk {
            abiFilters += listOf(targetAbi)
        }
    }

    androidResources {
        localeFilters += listOf("en", "ru")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += listOf("x86", "x86_64", "armeabi-v7a", "arm64-v8a")
                .filter { it != targetAbi }
                .map { "**/$it/**" }
        }
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/*.kotlin_module",
            )
        }
    }

    if (hasReleaseKeystore) {
        signingConfigs {
            create("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias", "")
                keyPassword = keystoreProperties.getProperty("keyPassword", "")
                storeFile = keystoreProperties.getProperty("storeFile")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { file(it) }
                storePassword = keystoreProperties.getProperty("storePassword", "")
            }
        }
    }

    buildTypes {
        val effectiveReleaseSigning = if (hasReleaseKeystore) {
            signingConfigs.getByName("release")
        } else {
            signingConfigs.getByName("debug")
        }

        maybeCreate("profile").signingConfig = effectiveReleaseSigning

        release {
            signingConfig = effectiveReleaseSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

tasks.configureEach {
    val variant = Regex("package(\\w+)UnitTestForUnitTest").matchEntire(name)?.groupValues?.get(1)
        ?: return@configureEach
    dependsOn("copyFlutterAssets$variant")
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
