import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningVariables = listOf(
    "LUNA_KEYSTORE_FILE", "LUNA_KEYSTORE_PASSWORD", "LUNA_KEY_ALIAS", "LUNA_KEY_PASSWORD",
)
val releaseSigningValues = releaseSigningVariables.associateWith { providers.environmentVariable(it).orNull }
val hasReleaseSigning = releaseSigningValues.values.any { it != null }
require(!hasReleaseSigning || releaseSigningValues.values.all { !it.isNullOrEmpty() }) {
    "Set all four signing variables (${releaseSigningVariables.joinToString()})."
}
val signReleaseWithDebugKey = providers.gradleProperty("signReleaseWithDebugKey").orNull?.let {
    requireNotNull(it.toBooleanStrictOrNull()) { "signReleaseWithDebugKey must be true or false." }
} ?: false
require(!hasReleaseSigning || !signReleaseWithDebugKey) {
    "Release credentials and debug signing cannot be combined."
}

val instrumentationBuild = providers.gradleProperty("luna.testBuildType").orElse("debug").get()
require(instrumentationBuild == "debug" || instrumentationBuild == "release") {
    "luna.testBuildType must be debug or release."
}
require(!hasReleaseSigning || instrumentationBuild == "debug") {
    "Use a debug key to test the optimized app. Distribution builds exclude instrumentation rules."
}

android {
    namespace = "com.lunaplayer.app"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.lunaplayer.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 34
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testProguardFiles("test-proguard-rules.pro")
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (hasReleaseSigning) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(requireNotNull(releaseSigningValues["LUNA_KEYSTORE_FILE"]))
            storePassword = releaseSigningValues["LUNA_KEYSTORE_PASSWORD"]
            keyAlias = releaseSigningValues["LUNA_KEY_ALIAS"]
            keyPassword = releaseSigningValues["LUNA_KEY_PASSWORD"]
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Only the separate test APK calls into these additional classes and methods.
            if (instrumentationBuild == "release") proguardFile("instrumentation-keep-rules.pro")
            signingConfig = when {
                hasReleaseSigning -> signingConfigs.getByName("release")
                signReleaseWithDebugKey -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
    lint { abortOnError = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    testBuildType = instrumentationBuild
    sourceSets {
        getByName("test").kotlin.directories += "src/sharedTest/java"
        getByName("androidTest").kotlin.directories += "src/sharedTest/java"
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    // The manifest configures App Startup directly to suppress the emoji provider lookup.
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.media3:media3-exoplayer:1.11.0")
    implementation("androidx.media3:media3-session:1.11.0")
    implementation("androidx.media3:media3-inspector:1.11.0")
    // Source-retained annotations used by the maintained Media3 audio-sink fork.
    compileOnly("com.google.errorprone:error_prone_annotations:2.54.0")
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("com.google.re2j:re2j:1.9")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // AndroidX Test references these compile-time annotations; keep R8's test classpath complete.
    androidTestImplementation("com.google.errorprone:error_prone_annotations:2.54.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.08.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
tasks.withType<Test>().configureEach {
    providers.environmentVariable("LUNA_ROBOLECTRIC_DIR").orNull?.let { root ->
        val sdks = rootProject.file("$root/sdk")
        systemProperty("robolectric.dependency.dir", sdks.absolutePath)
        systemProperty("robolectric.offline", "true")
        inputs.files(sdks).withPropertyName("robolectricSdks").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val apks = variant.artifacts.get(SingleArtifact.APK)
    val loader = variant.artifacts.getBuiltArtifactsLoader()
    val buildTools = android.buildToolsVersion
    val executable = if (System.getProperty("os.name").startsWith("Windows")) "dexdump.exe" else "dexdump"
    val dexdump = androidComponents.sdkComponents.sdkDirectory.map { it.file("build-tools/$buildTools/$executable") }
    val checkReflection = tasks.register("checkReleaseReflection") {
        group = "verification"
        description = "Checks reflective constructors in the optimized release APK."
        inputs.dir(apks)
        inputs.file(dexdump)
        doLast {
            val apk = loader.load(apks.get())?.elements?.singleOrNull()?.outputFile
                ?: error("Expected a single release APK")
            val missing = mutableSetOf(
                "Landroidx/core/content/FileProvider;()V",
                "Lcom/lunaplayer/app/LunaApplication;()V",
                "Lcom/lunaplayer/app/MainActivity;()V",
                "Lcom/lunaplayer/app/LunaViewModel;(Landroid/app/Application;)V",
                "Lcom/lunaplayer/app/playback/PlaybackService;()V",
                "Lcom/lunaplayer/app/widget/ArtworkPlayerWidget;()V",
                "Lcom/lunaplayer/app/widget/CompactPlayerWidget;()V",
                "Lcom/lunaplayer/app/widget/WidgetConfigurationActivity;()V",
                "Lcom/lunaplayer/app/widget/WidgetControlsReceiver;()V",
            )
            // Jaudiotagger builds the class name from the frame ID and reflects both constructors.
            for (id in listOf("TIT2", "TPE1", "TPE2", "TALB", "TRCK", "TPOS", "TYER", "TDRC", "TXXX", "WXXX", "COMM", "USLT", "APIC")) {
                val body = "Lorg/jaudiotagger/tag/id3/framebody/FrameBody$id;"
                missing.add("${body}()V")
                missing.add("${body}(Ljava/nio/ByteBuffer;I)V")
            }
            val process = ProcessBuilder(dexdump.get().asFile.absolutePath, "-n", apk)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            process.inputStream.bufferedReader(Charsets.ISO_8859_1).use { reader ->
                var owner = ""
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("  Class descriptor")) {
                        owner = line.substringAfter("'").substringBefore("'")
                    } else if (line.endsWith("'<init>'")) {
                        val signature = reader.readLine().substringAfter("'").substringBefore("'")
                        if ("PUBLIC" in reader.readLine()) missing.remove(owner + signature)
                    }
                }
            }
            check(process.waitFor() == 0) { "dexdump failed for $apk" }
            check(missing.isEmpty()) { "Release APK is missing public constructors: ${missing.joinToString()}" }
        }
    }
    tasks.configureEach {
        if (name == "assembleRelease") dependsOn(checkReflection)
    }
}
