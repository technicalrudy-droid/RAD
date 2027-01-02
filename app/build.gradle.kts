import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

val localProps = Properties().apply {
  val propsFile = rootProject.file("local.properties")
  if (propsFile.isFile) {
    propsFile.inputStream().use { load(it) }
  }
}

fun localProp(key: String, default: String = ""): String =
  (localProps.getProperty(key) ?: System.getenv(key) ?: default).trim()

fun String.asBuildConfigString(): String =
  "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
  namespace = "com.rad.app"
  compileSdk = 35
  defaultConfig {
    applicationId = "com.rad.app"
    minSdk = 26
    targetSdk = 35
    versionCode = 2
    versionName = "2.0"

    buildConfigField("String", "EVENT_PSK", localProp("EVENT_PSK").asBuildConfigString())
    buildConfigField("String", "MQTT_HOST", localProp("MQTT_HOST").asBuildConfigString())
    buildConfigField(
      "int",
      "MQTT_PORT",
      (localProp("MQTT_PORT", "8883").toIntOrNull() ?: 8883).toString(),
    )
    buildConfigField("String", "MQTT_USERNAME", localProp("MQTT_USERNAME").asBuildConfigString())
    buildConfigField("String", "MQTT_PASSWORD", localProp("MQTT_PASSWORD").asBuildConfigString())
    buildConfigField(
      "String",
      "MQTT_TOPIC_PREFIX",
      localProp("MQTT_TOPIC_PREFIX", "rad").asBuildConfigString(),
    )
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  implementation(project(":core-protocol"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.play.services.nearby)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  debugImplementation(libs.androidx.compose.ui.tooling)

  testImplementation(libs.junit)
}
