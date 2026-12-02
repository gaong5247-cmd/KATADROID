import javax.inject.Inject

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val enableOnnx = providers.gradleProperty("enableOnnx").map(String::toBoolean).orElse(false)
val qnnRuntimeDir = providers.gradleProperty("qnnRuntimeDir")

android {
    namespace = "io.github.gaong5247.katago"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "io.github.gaong5247.katago"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.2"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DKATAGO_DIR=${rootProject.layout.buildDirectory.get().asFile}/vendor/katago-mobile/cpp"
                arguments += "-DEIGEN_DIR=${rootProject.layout.buildDirectory.get().asFile}/vendor/eigen"
                arguments += "-DOPENCL_HEADERS_DIR=${rootProject.layout.buildDirectory.get().asFile}/vendor/opencl"
            }
        }
    }
    flavorDimensions += "distribution"
    productFlavors {
        create("full") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_GPU", "true")
            buildConfigField("boolean", "HAS_ONNX", enableOnnx.get().toString())
            buildConfigField("boolean", "HAS_QNN_RUNTIME", (enableOnnx.get() && qnnRuntimeDir.isPresent).toString())
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_ONNX=${if (enableOnnx.get()) "ON" else "OFF"}"
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_GPU=ON"
        }
        create("lite") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_GPU", "true")
            buildConfigField("boolean", "HAS_ONNX", "false")
            buildConfigField("boolean", "HAS_QNN_RUNTIME", "false")
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_ONNX=OFF"
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_GPU=ON"
        }
        create("cpu") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_GPU", "false")
            buildConfigField("boolean", "HAS_ONNX", "false")
            buildConfigField("boolean", "HAS_QNN_RUNTIME", "false")
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_ONNX=OFF"
            externalNativeBuild.cmake.arguments += "-DKATAGO_MOBILE_GPU=OFF"
        }
    }
    // clvk is an application-owned Vulkan OpenCL implementation. Keep its
    // original distribution bytes and do not include it in the CPU-only APK.
    val clvkJni = rootProject.layout.buildDirectory.dir("vendor/clvk-jni").get().asFile
    sourceSets.getByName("full").jniLibs.srcDir(clvkJni)
    sourceSets.getByName("lite").jniLibs.srcDir(clvkJni)
    packaging.jniLibs.keepDebugSymbols += "**/libkatago_clvk.so"
    if (enableOnnx.get() && qnnRuntimeDir.isPresent) {
        val runtime = rootProject.file(qnnRuntimeDir.get())
        require(runtime.resolve("arm64-v8a/libQnnHtp.so").isFile) {
            "qnnRuntimeDir must contain arm64-v8a/libQnnHtp.so and matching runtime files"
        }
        sourceSets.getByName("full").jniLibs.srcDir(runtime)
        packaging.jniLibs.useLegacyPackaging = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Local APKs are installable. CI may inject a maintained signing key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    androidResources { generateLocaleConfig = true; noCompress += listOf("asset") }
}

androidComponents {
    onVariants { variant ->
        val flavor = variant.productFlavors.single().second
        val prepare = tasks.register<PrepareModels>("prepare${variant.name.replaceFirstChar { it.uppercase() }}Models") {
            profile.set(flavor)
            outputDirectory.set(layout.buildDirectory.dir("generated/models/${variant.name}"))
            modelScript.set(rootProject.layout.projectDirectory.file("tools/models.py"))
            modelLock.set(rootProject.layout.projectDirectory.file("tools/models.lock.json"))
            noticesDirectory.set(rootProject.layout.projectDirectory.dir("licenses"))
            modelCache.set(rootProject.layout.buildDirectory.dir("model-cache"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(prepare, PrepareModels::outputDirectory)
    }
}

abstract class PrepareModels : DefaultTask() {
    @get:Input abstract val profile: Property<String>
    @get:InputFile abstract val modelScript: RegularFileProperty
    @get:InputFile abstract val modelLock: RegularFileProperty
    @get:InputDirectory abstract val noticesDirectory: DirectoryProperty
    @get:Internal abstract val modelCache: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @get:Inject abstract val executor: org.gradle.process.ExecOperations

    @TaskAction
    fun buildAssets() {
        executor.exec {
            commandLine("python3", modelScript.get().asFile, "bundle", profile.get(),
                modelCache.get().asFile, outputDirectory.get().asFile)
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
