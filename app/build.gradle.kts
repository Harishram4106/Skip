import java.net.InetAddress
import java.net.URI

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

abstract class GenerateDebugNetworkConfig : DefaultTask() {
  @get:Input abstract val apiUrl: Property<String>
  @get:OutputDirectory abstract val resourceDirectory: DirectoryProperty

  @TaskAction
  fun generate() {
    val endpoint = URI(apiUrl.get())
    val cleartextDomain = if (endpoint.scheme.equals("http", ignoreCase = true)) {
      val host = requireNotNull(endpoint.host) { "The debug API URL must have a valid host." }
      """
        <domain-config cleartextTrafficPermitted="true">
            <domain>${host.removeSurrounding("[", "]")}</domain>
        </domain-config>
      """.trimIndent()
    } else ""
    val output = resourceDirectory.file("xml/network_security_config.xml").get().asFile
    output.parentFile.mkdirs()
    output.writeText(
      """
      <network-security-config>
          <base-config cleartextTrafficPermitted="false" />
          $cleartextDomain
      </network-security-config>
      """.trimIndent()
    )
  }
}

val debugApiUrl = providers.gradleProperty("skipApiUrl").orElse("http://10.0.2.2:8000/")

fun isLocalBackend(url: String): Boolean {
  val host = URI(url).host?.removeSurrounding("[", "]")?.trimEnd('.') ?: return false
  // Resolve only IP literals. A build should never need to contact the backend.
  if (':' in host || host.matches(Regex("[0-9.]+"))) {
    val address = InetAddress.getByName(host)
    val firstByte = address.address[0].toInt() and 0xff
    val uniqueLocalIpv6 = address.address.size == 16 && firstByte and 0xfe == 0xfc
    return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress || uniqueLocalIpv6
  }
  return '.' !in host || host.endsWith(".local", ignoreCase = true)
}

android {
  namespace = "com.example"
  compileSdk { version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.skip.bxqzab"
    minSdk = 24
    targetSdk = 37
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // The *web* client ID from Google Cloud, the same one the backend has. Not a secret.
    val googleClientId = providers.gradleProperty("skipGoogleClientId").getOrElse("")
    buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")

    // The map's native code is about 10 MB for each kind of processor. 32-bit x86 phones are
    // long gone. -PskipAbi=arm64-v8a makes a small build for one modern phone.
    ndk {
      abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
      providers.gradleProperty("skipAbi").orNull?.let { requested ->
        abiFilters.clear()
        abiFilters += requested.split(",")
      }
    }
  }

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
      signingConfig = signingConfigs.getByName("release")
      val url = providers.gradleProperty("skipApiUrl").getOrElse("")
      buildConfigField("String", "API_BASE_URL", "\"$url\"")
      buildConfigField("boolean", "USES_LOCAL_BACKEND", "false")
    }
    debug {
      // Override to reach a backend elsewhere, e.g. from a phone on your Wi-Fi.
      val url = debugApiUrl.get()
      buildConfigField("String", "API_BASE_URL", "\"$url\"")
      val localBackend = providers.gradleProperty("skipLocalBackend").orNull
        ?.toBooleanStrict() ?: isLocalBackend(url)
      buildConfigField("boolean", "USES_LOCAL_BACKEND", localBackend.toString())
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    isCoreLibraryDesugaringEnabled = true // java.time on Android 7
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
  val generateConfig = tasks.register<GenerateDebugNetworkConfig>("generateDebugNetworkConfig") {
    apiUrl.set(debugApiUrl)
    resourceDirectory.set(layout.buildDirectory.dir("generated/debugNetworkConfig"))
  }
  variant.sources.res?.addGeneratedSourceDirectory(generateConfig, GenerateDebugNetworkConfig::resourceDirectory)
}

// Without this a release would build fine and then be unable to reach any server.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
  val url = providers.gradleProperty("skipApiUrl").getOrElse("")
  doFirst {
    require(url.startsWith("https://") && url.endsWith("/")) {
      "Release builds need the server address: -PskipApiUrl=https://your-server/ (HTTPS, with a trailing slash)"
    }
  }
}

dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.work.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.googleid)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.maplibre)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.play.services.location)
  implementation(libs.retrofit)
  implementation(libs.timber)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.moshi.kotlin.codegen)
}
