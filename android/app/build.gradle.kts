import java.io.File
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

val keystoreProps = Properties().apply {
  val f = rootProject.file("keystore.properties")
  if (f.exists()) f.inputStream().use(::load)
}
fun signingProp(key: String, env: String): String? =
  (keystoreProps.getProperty(key) ?: System.getenv(env))?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingProp("storeFile", "PAIRUP_KEYSTORE_PATH")
  ?.let { path -> File(path).takeIf { it.isAbsolute } ?: rootProject.file(path) }
val releaseStorePassword = signingProp("storePassword", "PAIRUP_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "PAIRUP_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "PAIRUP_KEY_PASSWORD")
val hasReleaseSigning = releaseStoreFile != null && releaseStoreFile.exists() &&
  releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null

android {
  namespace = "com.pairup.app"
  compileSdk = 36
  defaultConfig {
    applicationId = "com.pairup.app"
    minSdk = 26
    targetSdk = 36
    versionCode = 310
    versionName = "2.1.0"
  }

  signingConfigs {
    if (hasReleaseSigning) {
      create("release") {
        storeFile = releaseStoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      // R8 strips unused code and icons: keeps the APK a few MB.
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Use the shared release keystore when configured (android/keystore.properties or PAIRUP_KEYSTORE_* env vars).
      signingConfig = if (hasReleaseSigning) {
        signingConfigs.getByName("release")
      } else {
        logger.warn("PairUp: No release keystore configured; signing release build with debug key.")
        signingConfigs.getByName("debug")
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }
  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
  lint {
    checkReleaseBuilds = false
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.camerax.camera2)
  implementation(libs.camerax.lifecycle)
  implementation(libs.camerax.view)
  implementation(libs.zxing.core)
  testImplementation("junit:junit:4.13.2")
  debugImplementation(libs.androidx.compose.ui.tooling)
}
