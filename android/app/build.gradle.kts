import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val uploadSigningFile = file(providers.environmentVariable("OFFZONE_SIGNING_PROPERTIES")
    .orElse("${System.getProperty("user.home")}/.config/offzone/credentials/android-signing.properties").get())
val uploadSigning = Properties().apply {
    if (uploadSigningFile.isFile) uploadSigningFile.inputStream().use { load(it) }
}
android {
    signingConfigs {
        create("upload") {
            storeFile = uploadSigning.getProperty("storeFile")?.let { file(it) }
            storePassword = uploadSigning.getProperty("storePassword")
            keyAlias = uploadSigning.getProperty("keyAlias")
            keyPassword = uploadSigning.getProperty("keyPassword")
            storeType = "PKCS12"
        }
    }
    namespace = "com.exchip.offzone"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.exchip.roomdns"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "3.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val firebaseApiKey = providers.gradleProperty("FIREBASE_API_KEY").orElse("").get()
        val firebaseProjectId = providers.gradleProperty("FIREBASE_PROJECT_ID").orElse("roomdns-exchip").get()
        resValue("string", "google_app_id", "1:842668693484:android:90a67f18aa795dabf212c9")
        resValue("string", "project_id", firebaseProjectId)
        if (firebaseApiKey.isNotBlank()) {
            resValue("string", "google_api_key", firebaseApiKey)
        }
        mapOf(
            "FIREBASE_API_KEY" to "", "FIREBASE_APP_ID" to "1:842668693484:android:90a67f18aa795dabf212c9",
            "FIREBASE_PROJECT_ID" to "roomdns-exchip", "GOOGLE_WEB_CLIENT_ID" to "",
            "REVENUECAT_PUBLIC_KEY" to "", "PRO_ENTITLEMENT_ID" to "offzone_pro",
            "PRO_OFFERING_ID" to "offzone_pro",
            "TERMS_URL" to "", "PRIVACY_URL" to "https://offzone.app/privacy/",
        ).forEach { (key, fallback) ->
            val value = providers.gradleProperty(key).orElse(fallback).get()
            buildConfigField("String", key, "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        }
        buildConfigField("boolean", "PRO_OFFER_READY", providers.gradleProperty("PRO_OFFER_READY").orElse("false").get())
        buildConfigField("boolean", "APPLE_SIGN_IN_ENABLED", providers.gradleProperty("APPLE_SIGN_IN_ENABLED").orElse("false").get())
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
        // Explicit applicationId is set below to match registered Firebase debug app com.exchip.offzone.debug.
        resValue("string", "google_app_id", "1:842668693484:android:b484e4679cd99a9ef212c9")
        buildConfigField("String", "FIREBASE_APP_ID", "\"1:842668693484:android:b484e4679cd99a9ef212c9\"")
    } }
}
androidComponents { onVariants(selector().withBuildType("debug")) { it.applicationId.set("com.exchip.offzone.debug") } }
val validateReleaseOfferConfig = tasks.register("validateReleaseOfferConfig") {
    val offerReady = providers.gradleProperty("PRO_OFFER_READY").orElse("false").get().toBoolean()
    val rcKey = providers.gradleProperty("REVENUECAT_PUBLIC_KEY").orElse("").get()
    val rcAltKey = providers.gradleProperty("REVENUECAT_ANDROID_API_KEY").orElse("").get()
    val googleClientId = providers.gradleProperty("GOOGLE_WEB_CLIENT_ID").orElse("").get()
    doLast {
        if (offerReady && (rcKey.isBlank() && rcAltKey.isBlank())) {
            throw GradleException("Release build blocked: PRO_OFFER_READY=true requires REVENUECAT_PUBLIC_KEY.")
        }
        if (offerReady && googleClientId.isBlank()) {
            throw GradleException("Release build blocked: PRO_OFFER_READY=true requires GOOGLE_WEB_CLIENT_ID.")
        }
    }
}
tasks.matching { it.name in setOf("preReleaseBuild", "assembleRelease", "bundleRelease", "compileReleaseKotlin") }
    .configureEach { dependsOn(validateReleaseOfferConfig) }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation(platform("com.google.firebase:firebase-bom:34.19.0"))
    implementation("com.google.firebase:firebase-analytics")
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("com.revenuecat.purchases:purchases:10.15.1")
    implementation("com.google.android.play:review-ktx:2.0.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
