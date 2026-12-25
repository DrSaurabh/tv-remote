plugins { id("com.android.application") }

android {
    namespace = "app.tvremote"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.tvremote.simple"
        minSdk = 29
        targetSdk = 35          // 36 would let large screens ignore the upright layout
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "app.tvremote.Runner"
    }
    buildFeatures { buildConfig = true }
    // One debug key for all test versions, kept outside the repository, so that each installs over the last.
    val key = providers.gradleProperty("debugKey").orNull
    if (key != null) signingConfigs.getByName("debug") { storeFile = file(key) }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { isMinifyEnabled = false }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    lint { warningsAsErrors = false; abortOnError = true }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                val mirror = providers.gradleProperty("centralMirror").orNull
                if (mirror != null) {
                    it.systemProperty("robolectric.dependency.repo.url", mirror)
                    it.systemProperty("robolectric.dependency.repo.id", "mirror")
                }
                it.systemProperty("pictures", layout.buildDirectory.dir("pictures").get().asFile.path)
                it.maxHeapSize = "3g"
                it.maxParallelForks = 2
            }
        }
    }
}

dependencies {
    implementation(project(":tv"))
    testImplementation(project(":faketv"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    androidTestImplementation(project(":faketv"))
    androidTestImplementation("androidx.test:runner:1.7.0")
}
