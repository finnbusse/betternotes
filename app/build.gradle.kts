import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.roborazzi)
}

val engineDir = rootProject.layout.projectDirectory.dir("engine")

// Release signing is configured through an untracked keystore.properties (see README).
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "de.finnbusse.betternotes"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "de.finnbusse.betternotes"
        minSdk = 26
        targetSdk = 36
        // A new version needs its entry in feature/news/News.kt (docs/DESIGN.md, "What is new"); NewsTest asks for it.
        versionCode = 13
        versionName = "1.6.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        // The folder below Documents that keeps the copy on the device: one for each app that can be installed.
        buildConfigField("String", "SHARED_FOLDER", "\"BetterNotes\"")
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // The release under another name, to try what is new beside the app one works with. It has its own
        // library and its own folder for the copy on the device, so it never touches the real notebooks.
        create("preview") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-vorschau"
            buildConfigField("String", "SHARED_FOLDER", "\"BetterNotes Vorschau\"")
            signingConfig = signingConfigs.getByName("debug")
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
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.animation.ExperimentalSharedTransitionApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

// ---------------------------------------------------------------------------------------------
// Rust engine
// ---------------------------------------------------------------------------------------------

/** Cross-compiles `engine/crates/bn-jni` for the Android ABIs with cargo-ndk. */
abstract class CargoNdkTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val crates: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val manifest: RegularFileProperty

    /** Pins the dependency versions that are linked: a `cargo update` alone must rebuild the library. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val lockfile: RegularFileProperty

    @get:Input
    abstract val ndkPath: Property<String>

    @get:Input
    abstract val abis: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun build() {
        val workDir = manifest.get().asFile.parentFile
        val args = mutableListOf("cargo", "ndk")
        abis.get().forEach { args += listOf("-t", it) }
        args += listOf("--platform", "26", "-o", outputDir.get().asFile.absolutePath, "build", "--release", "-p", "bn-jni")
        execOperations.exec {
            workingDir = workDir
            environment("ANDROID_NDK_HOME", ndkPath.get())
            commandLine(args)
        }
    }
}

/**
 * Libraries that find their parts by the class names in the manifest (`<meta-data android:name="…:class">`,
 * as ML Kit does) make them with the constructor without arguments. Nothing calls that constructor in
 * the code, so R8 removes it unless a keep rule names it, and the part is missing at runtime: only in
 * the release, where no unit test looks, and without a crash.
 */
abstract class ReflectionCheckTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** Lists every method that is left, under the original name of its class. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    @TaskAction
    fun check() {
        val named = Regex("<meta-data[^>]*android:name=\"[\\w.-]+:([\\w.$]+)\"").findAll(mergedManifest.get().asFile.readText())
            .mapTo(sortedSetOf()) { it.groupValues[1] }
        val made = HashSet<String>()
        var current = ""
        mapping.get().asFile.forEachLine { line ->
            if (line.isNotEmpty() && !line[0].isWhitespace() && line[0] != '#') current = line.substringBefore(" -> ")
            if (current in named && NO_ARGUMENTS.matches(line)) made += current
        }
        if (named.isEmpty()) throw GradleException("no class is named in the manifest any more: this check looks at nothing")
        val lost = named - made
        if (lost.isNotEmpty()) {
            throw GradleException("R8 removed the constructor of classes that are only made by reflection, see app/proguard-rules.pro: $lost")
        }
    }

    private companion object {
        val NO_ARGUMENTS = Regex("\\s+(\\d+:\\d+:)?void <init>\\(\\)(:\\d+)*( -> <init>)")
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        if ((variant as? com.android.build.api.variant.CanMinifyCode)?.isMinifyEnabled == true) {
            val check = tasks.register<ReflectionCheckTask>("check${name}Reflection") {
                group = "verification"
                description = "Looks whether R8 left what the ${variant.name} variant makes by reflection"
                mergedManifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
                mapping.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE))
            }
            tasks.matching { it.name == "assemble$name" || it.name == "bundle$name" }.configureEach { dependsOn(check) }
        }
        val cargo = tasks.register<CargoNdkTask>("cargoNdk$name") {
            group = "rust"
            description = "Builds the Rust engine for the ${variant.name} variant"
            crates.set(engineDir.dir("crates"))
            manifest.set(engineDir.file("Cargo.toml"))
            lockfile.set(engineDir.file("Cargo.lock"))
            ndkPath.set(androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath })
            abis.set(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargo, CargoNdkTask::outputDir)
    }
}

/** Host build of the engine so JVM unit tests (Robolectric) can exercise the real JNI code. */
val cargoHostBuild by tasks.registering(Exec::class) {
    group = "rust"
    description = "Builds the Rust engine for the build host (used by unit tests)"
    workingDir = engineDir.asFile
    commandLine("cargo", "build", "-p", "bn-jni")
    inputs.dir(engineDir.dir("crates"))
    inputs.file(engineDir.file("Cargo.toml"))
    inputs.file(engineDir.file("Cargo.lock"))
    outputs.file(engineDir.file("target/debug/libbetternotes_engine.so"))
}

tasks.withType<Test>().configureEach {
    dependsOn(cargoHostBuild)
    systemProperty("bn.engine.lib", engineDir.file("target/debug/libbetternotes_engine.so").asFile.absolutePath)
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    maxHeapSize = "1536m"
    // Test classes are independent: -Pbn.testForks=3 runs them in that many processes (about
    // 2 GB each), for a full run on a machine that does nothing else.
    maxParallelForks = providers.gradleProperty("bn.testForks").map(String::toInt).getOrElse(1)
    // -Pbn.testPart=2/8 runs the second of eight parts of the classes, for a full run on several machines.
    providers.gradleProperty("bn.testPart").orNull?.let { wanted ->
        val (part, parts) = wanted.split('/').map(String::toInt)
        exclude {
            !it.isDirectory && Math.floorMod(it.path.removeSuffix(".class").substringBefore('$').hashCode(), parts) != part - 1
        }
    }
    // The heap of a test stays small, so nothing collects the pictures whose native memory hangs on
    // it: one process grew to 5 GB, and two of them do not fit on a small machine. A collection every
    // few seconds, few malloc arenas and a new process after some classes keep one at about 2 GB.
    jvmArgs("-XX:G1PeriodicGCInterval=4000")
    environment("MALLOC_ARENA_MAX", "2")
    environment("MALLOC_TRIM_THRESHOLD_", "1048576")
    setForkEvery(20)
    testLogging {
        events("failed")
        showStackTraces = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.window)
    implementation(libs.androidx.input.motionprediction)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.emoji2.emojipicker)

    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.window.size)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)
    implementation(libs.material.kolor)
    implementation(libs.mlkit.digital.ink)
    implementation(libs.mlkit.document.scanner)
    // Server backup (WebDAV) and uploads that outlive the app being in the foreground.
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.tls)
}
