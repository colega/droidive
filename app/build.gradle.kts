plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.droidive.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.droidive.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:protocol"))
    implementation(project(":core:security"))
    implementation(project(":core:storage"))
    implementation(project(":runtime:audio"))
    implementation(project(":runtime:openai"))
    implementation(project(":runtime:perception"))
    implementation(project(":runtime:execution"))
    implementation(project(":runtime:memory"))
    implementation(project(":runtime:session"))
    implementation(project(":feature:setup"))
    implementation(project(":feature:conversation"))
    implementation(project(":feature:history"))
    implementation(project(":feature:memory"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

tasks.register("verifyMigrations") {
    group = "verification"
    description = "Room migration verification is executed by the instrumentation test MigrationTest."
    doLast {
        logger.lifecycle("Run connectedDebugAndroidTest for migration verification.")
    }
}

tasks.register("verifyEmulatorScenarios") {
    group = "verification"
    description = "Emulator scenarios require a configured emulator with helper APKs installed."
    doLast {
        logger.lifecycle("Run connectedDebugAndroidTest with helper apps provisioned.")
    }
}

tasks.register("verifyPublicArtifacts") {
    group = "verification"
    description = "Checks tracked project sources for likely secrets and forbidden scope markers."
    doLast {
        val forbidden = listOf("sk-" + "proj-", "BEGIN PRIVATE KEY", "openrouter.ai", "com.tencent.mm")
        val roots = listOf(rootProject.file("app/src"), rootProject.file("core"), rootProject.file("runtime"), rootProject.file("feature"), rootProject.file("testapps"), rootProject.file("verification"))
        var failures = 0
        roots.filter { it.exists() }.forEach { root ->
            root.walkTopDown().filter { it.isFile && (it.extension in setOf("kt", "kts", "xml", "json", "md", "txt")) }.forEach { file ->
                val text = file.readText()
                forbidden.forEach { marker ->
                    if (text.contains(marker)) {
                        logger.error("Public-artifact check failed: ${file.relativeTo(rootProject.projectDir)} contains a forbidden marker.")
                        failures++
                    }
                }
            }
        }
        if (failures > 0) throw GradleException("Public artifact verification failed with $failures finding(s).")
    }
}
