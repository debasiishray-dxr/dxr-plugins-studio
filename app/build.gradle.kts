import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.File

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  ndkVersion = "27.2.12479018"

  defaultConfig {
    applicationId = "studio.dxr.pluginstudio"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "0.1.0-alpha"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk {
      abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }
    externalNativeBuild {
      cmake {
        cppFlags += "-std=c++17"
      }
    }
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/dxr_autotune/CMakeLists.txt")
      version = "3.22.1"
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

// -----------------------------------------------------------------------------
// Reproducible Host JNI & Native C++ Verification Tasks (distinct from Android ABIs)
// -----------------------------------------------------------------------------
abstract class BuildDxrAutoTuneHostJniTask : org.gradle.api.DefaultTask() {

  @get:org.gradle.api.tasks.InputFiles
  @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
  abstract val sourceFiles: org.gradle.api.file.ConfigurableFileCollection

  @get:org.gradle.api.tasks.InputDirectory
  @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
  abstract val includeDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.Input
  abstract val ndkDirPath: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.Input
  abstract val javaHomePath: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.OutputFile
  abstract val outputSharedLibrary: org.gradle.api.file.RegularFileProperty

  @get:javax.inject.Inject
  abstract val execOperations: org.gradle.process.ExecOperations

  @org.gradle.api.tasks.TaskAction
  fun buildHostJniLibrary() {
    val outLib = outputSharedLibrary.get().asFile
    val outDir = outLib.parentFile
    outDir.mkdirs()

    val jdkIncludeDir = resolveJdkIncludeDir(javaHomePath.get())
    val jdkPlatformDir = listOf("linux", "darwin", "win32")
      .map { File(jdkIncludeDir, it) }
      .firstOrNull { it.isDirectory }
      ?: error("JDK platform JNI include directory not found under ${jdkIncludeDir.absolutePath}")

    val sources = sourceFiles.files.sortedBy { it.name }.map { it.absolutePath }
    val incPath = includeDir.get().asFile.absolutePath

    val systemCompiler = findSystemHostCppCompiler()
    val cmd = if (systemCompiler != null) {
      mutableListOf(
        systemCompiler,
        "-std=c++17",
        "-O2",
        "-fPIC",
        "-shared",
        "-Wall",
        "-Wextra",
        "-I${jdkIncludeDir.absolutePath}",
        "-I${jdkPlatformDir.absolutePath}",
        "-I$incPath"
      ).apply {
        addAll(sources)
        if (!System.getProperty("os.name").lowercase().contains("mac")) {
          add("-Wl,-z,defs")
          add("-lm")
        }
        add("-o")
        add(outLib.absolutePath)
      }
    } else {
      buildNdkHostSharedLibCommand(
        ndkDir = File(ndkDirPath.get()),
        workDir = outDir,
        jdkIncludeDir = jdkIncludeDir,
        jdkPlatformDir = jdkPlatformDir,
        cppIncludePath = incPath,
        sources = sources,
        outputFile = outLib
      )
    }

    execOperations.exec {
      commandLine(cmd)
    }
  }

  private fun resolveJdkIncludeDir(javaHome: String): File {
    val home = File(javaHome).canonicalFile
    val direct = File(home, "include")
    if (File(direct, "jni.h").isFile) return direct
    val parent = File(home.parentFile, "include")
    if (File(parent, "jni.h").isFile) return parent
    error("Could not locate jni.h under JAVA_HOME=$javaHome")
  }

  private fun findSystemHostCppCompiler(): String? {
    val candidates = listOf("/usr/bin/c++", "/usr/bin/g++", "/usr/bin/clang++")
    return candidates.firstOrNull { File(it).canExecute() }
  }

  private fun buildNdkHostSharedLibCommand(
    ndkDir: File,
    workDir: File,
    jdkIncludeDir: File,
    jdkPlatformDir: File,
    cppIncludePath: String,
    sources: List<String>,
    outputFile: File
  ): List<String> {
    val prebuilt = File(ndkDir, "toolchains/llvm/prebuilt/linux-x86_64")
    val clangxx = File(prebuilt, "bin/clang++")
    require(clangxx.canExecute()) {
      "Neither a host C++ compiler nor NDK clang++ was found (checked ${clangxx.absolutePath})."
    }

    // Generate isolated __config_site shim so NDK libc++ headers match NDK host libc++.so (__1 ABI)
    val shimIncDir = File(workDir, "inc").apply { mkdirs() }
    val origConfigSite = File(prebuilt, "sysroot/usr/include/c++/v1/__config_site")
    val shimConfigSite = File(shimIncDir, "__config_site")
    val patched = origConfigSite.readText().replace("__ndk1", "__1")
    if (!shimConfigSite.isFile || shimConfigSite.readText() != patched) {
      shimConfigSite.writeText(patched)
    }

    // Bridge Bionic <cassert>/<cerrno> symbols (__assert2, __errno) to host glibc
    val bionicShim = File(workDir, "dxr_glibc_bionic_shim.cpp")
    val bionicShimCode = """
      #include <cstdlib>
      #include <cstdio>
      extern "C" int* __errno_location(void);
      extern "C" int* __errno(void) { return __errno_location(); }
      extern "C" void __assert2(const char* file, int line, const char* func, const char* expr) {
          std::fprintf(stderr, "Assertion failed: %s (%s:%d in %s)\n", expr, file, line, func);
          std::fflush(stderr);
          std::abort();
      }
    """.trimIndent()
    if (!bionicShim.isFile || bionicShim.readText() != bionicShimCode) {
      bionicShim.writeText(bionicShimCode)
    }

    val hostLibDir = File(prebuilt, "lib/x86_64-unknown-linux-gnu")
    val libm = listOf("/lib/x86_64-linux-gnu/libm.so.6", "/usr/lib/x86_64-linux-gnu/libm.so.6")
      .first { File(it).isFile }
    val libc = listOf("/lib/x86_64-linux-gnu/libc.so.6", "/usr/lib/x86_64-linux-gnu/libc.so.6")
      .first { File(it).isFile }

    return mutableListOf(
      clangxx.absolutePath,
      "-target", "x86_64-linux-gnu",
      "-std=c++17",
      "-O2",
      "-fPIC",
      "-shared",
      "-nostdlib",
      "-Wall",
      "-Wextra",
      "-I${shimIncDir.absolutePath}",
      "-isystem", File(prebuilt, "sysroot/usr/include/c++/v1").absolutePath,
      "-isystem", File(prebuilt, "sysroot/usr/include/x86_64-linux-android").absolutePath,
      "-isystem", File(prebuilt, "sysroot/usr/include").absolutePath,
      "-I${jdkIncludeDir.absolutePath}",
      "-I${jdkPlatformDir.absolutePath}",
      "-I$cppIncludePath",
      bionicShim.absolutePath
    ).apply {
      addAll(sources)
      add("-L${hostLibDir.absolutePath}")
      add("-Wl,-rpath,${hostLibDir.absolutePath}")
      add("-Wl,-z,defs")
      add("-lc++")
      add("-lc++abi")
      add("-lunwind")
      add(libm)
      add(libc)
      add("-o")
      add(outputFile.absolutePath)
    }
  }
}

abstract class RunDxrAutoTuneNativeCppTestsTask : org.gradle.api.DefaultTask() {

  @get:org.gradle.api.tasks.InputFiles
  @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
  abstract val sourceFiles: org.gradle.api.file.ConfigurableFileCollection

  @get:org.gradle.api.tasks.InputDirectory
  @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
  abstract val includeDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.Input
  abstract val ndkDirPath: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.OutputDirectory
  abstract val outputDir: org.gradle.api.file.DirectoryProperty

  @get:javax.inject.Inject
  abstract val execOperations: org.gradle.process.ExecOperations

  @org.gradle.api.tasks.TaskAction
  fun compileAndRunNativeTests() {
    val workDir = outputDir.get().asFile.apply { mkdirs() }
    val sources = sourceFiles.files.sortedBy { it.name }.map { it.absolutePath }
    val incPath = includeDir.get().asFile.absolutePath
    val systemCompiler = listOf("/usr/bin/c++", "/usr/bin/g++", "/usr/bin/clang++")
      .firstOrNull { File(it).canExecute() }

    if (systemCompiler != null) {
      val binary = File(workDir, "dxr_autotune_native_test")
      execOperations.exec {
        commandLine(
          listOf(systemCompiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-I$incPath") +
            sources +
            listOf("-lm", "-o", binary.absolutePath)
        )
      }
      execOperations.exec {
        commandLine(binary.absolutePath)
      }
    } else {
      val ndkDir = File(ndkDirPath.get())
      val prebuilt = File(ndkDir, "toolchains/llvm/prebuilt/linux-x86_64")
      val clangxx = File(prebuilt, "bin/clang++")
      val shimIncDir = File(workDir, "inc").apply { mkdirs() }
      val origConfigSite = File(prebuilt, "sysroot/usr/include/c++/v1/__config_site")
      val shimConfigSite = File(shimIncDir, "__config_site")
      val patched = origConfigSite.readText().replace("__ndk1", "__1")
      if (!shimConfigSite.isFile || shimConfigSite.readText() != patched) {
        shimConfigSite.writeText(patched)
      }
      // Bridge Bionic <cassert>/<cerrno> (__assert2, __errno) to host glibc so all C++ checks stay live
      val assertShim = File(workDir, "dxr_glibc_assert_shim.cpp")
      val assertShimCode = """
        #include <cstdlib>
        #include <cstdio>
        extern "C" int* __errno_location(void);
        extern "C" int* __errno(void) { return __errno_location(); }
        extern "C" void __assert2(const char* file, int line, const char* func, const char* expr) {
            std::fprintf(stderr, "Assertion failed: %s (%s:%d in %s)\n", expr, file, line, func);
            std::fflush(stderr);
            std::abort();
        }
      """.trimIndent()
      if (!assertShim.isFile || assertShim.readText() != assertShimCode) {
        assertShim.writeText(assertShimCode)
      }
      val hostLibDir = File(prebuilt, "lib/x86_64-unknown-linux-gnu")
      val libm = listOf("/lib/x86_64-linux-gnu/libm.so.6", "/usr/lib/x86_64-linux-gnu/libm.so.6")
        .first { File(it).isFile }
      val libc = listOf("/lib/x86_64-linux-gnu/libc.so.6", "/usr/lib/x86_64-linux-gnu/libc.so.6")
        .first { File(it).isFile }
      val testLib = File(workDir, "libdxr_autotune_native_test.so")

      execOperations.exec {
        commandLine(
          listOf(
            clangxx.absolutePath,
            "-target", "x86_64-linux-gnu",
            "-std=c++17",
            "-O2",
            "-fPIC",
            "-shared",
            "-nostdlib",
            "-Wall",
            "-Wextra",
            "-Dmain=dxr_native_test_main",
            "-I${shimIncDir.absolutePath}",
            "-isystem", File(prebuilt, "sysroot/usr/include/c++/v1").absolutePath,
            "-isystem", File(prebuilt, "sysroot/usr/include/x86_64-linux-android").absolutePath,
            "-isystem", File(prebuilt, "sysroot/usr/include").absolutePath,
            "-I$incPath",
            assertShim.absolutePath
          ) + sources + listOf(
            "-L${hostLibDir.absolutePath}",
            "-Wl,-rpath,${hostLibDir.absolutePath}",
            "-Wl,-z,defs",
            "-lc++",
            "-lc++abi",
            "-lunwind",
            libm,
            libc,
            "-o", testLib.absolutePath
          )
        )
      }
      execOperations.exec {
        commandLine(
          "python3",
          "-c",
          "import ctypes, sys; lib = ctypes.CDLL(sys.argv[1]); fn = getattr(lib, '_Z20dxr_native_test_mainv'); fn.restype = ctypes.c_int; sys.exit(fn())",
          testLib.absolutePath
        )
      }
    }
  }
}

val resolvedNdkDirPath = androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath }

val buildDxrAutoTuneHostJni = tasks.register<BuildDxrAutoTuneHostJniTask>("buildDxrAutoTuneHostJni") {
  group = "verification"
  description = "Compiles host JVM JNI shared library app/build/dxr_autotune_host/libdxr_autotune_host.so for unit tests."
  val cppRoot = layout.projectDirectory.dir("src/main/cpp/dxr_autotune")
  sourceFiles.from(
    cppRoot.file("src/dxr_fft.cpp"),
    cppRoot.file("src/dxr_pitch_detector.cpp"),
    cppRoot.file("src/dxr_note_quantizer.cpp"),
    cppRoot.file("src/dxr_autotune_engine.cpp"),
    cppRoot.file("src/dxr_autotune_jni.cpp"),
    cppRoot.file("src/dxr_audio_decoder.cpp"),
    cppRoot.file("src/dxr_audio_decoder_jni.cpp"),
    cppRoot.file("src/dxr_pitch_shifter.cpp"),
    cppRoot.file("src/dxr_pitch_shifter_jni.cpp"),
    cppRoot.file("src/dxr_flac_encoder.cpp"),
    cppRoot.file("src/dxr_mp3_encoder.cpp"),
    cppRoot.file("src/dxr_audio_encoder_jni.cpp")
  )
  includeDir.set(cppRoot.dir("include"))
  ndkDirPath.set(resolvedNdkDirPath)
  javaHomePath.set(providers.systemProperty("java.home"))
  outputSharedLibrary.set(layout.buildDirectory.file("dxr_autotune_host/libdxr_autotune_host.so"))
}

tasks.register<RunDxrAutoTuneNativeCppTestsTask>("runDxrAutoTuneNativeCppTests") {
  group = "verification"
  description = "Compiles and executes standalone C++17 DXR AutoTune engine verification tests."
  val cppRoot = layout.projectDirectory.dir("src/main/cpp/dxr_autotune")
  sourceFiles.from(
    cppRoot.file("src/dxr_fft.cpp"),
    cppRoot.file("src/dxr_pitch_detector.cpp"),
    cppRoot.file("src/dxr_note_quantizer.cpp"),
    cppRoot.file("src/dxr_autotune_engine.cpp"),
    cppRoot.file("src/dxr_audio_decoder.cpp"),
    cppRoot.file("src/dxr_pitch_shifter.cpp"),
    cppRoot.file("src/dxr_flac_encoder.cpp"),
    cppRoot.file("src/dxr_mp3_encoder.cpp"),
    cppRoot.file("tests/dxr_autotune_native_test.cpp")
  )
  includeDir.set(cppRoot.dir("include"))
  ndkDirPath.set(resolvedNdkDirPath)
  outputDir.set(layout.buildDirectory.dir("dxr_autotune_host/native_tests"))
}

// Locate pre-cached local Maven repository for Robolectric SDK runtime JARs (avoids Maven Central HTTP 429)
val robolectricLocalMavenRepo: File? = listOfNotNull(
  System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }?.let(::File),
  File(System.getProperty("user.home"), ".m2/repository"),
  File("/home/appuser/.m2/repository")
).firstOrNull { repo ->
  File(repo, "org/robolectric/android-all-instrumented").isDirectory
}

tasks.withType<Test>().configureEach {
  dependsOn(buildDxrAutoTuneHostJni)
  if (robolectricLocalMavenRepo != null) {
    systemProperty("maven.repo.local", robolectricLocalMavenRepo.absolutePath)
  }
}

