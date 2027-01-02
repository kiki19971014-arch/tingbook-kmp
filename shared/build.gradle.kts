import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    kotlin("multiplatform")
}

android {
    namespace = "com.tingbook.shared"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// P5：仅 macOS CI 通过 -Ptingbook.iosEnabled=true 打开 iOS target 与 Darwin 引擎依赖；
// Windows 本机默认 false，配置阶段完全不加载 iOS native 工具链，P0-P4 零影响。
val iosEnabled: Boolean = providers.gradleProperty("tingbook.iosEnabled")
    .orElse("false")
    .map { it.equals("true", ignoreCase = true) }
    .get()

kotlin {
    // Windows 上先配置 androidTarget + jvm，保证 P0/P1/P2 可在本机编译与跑单元测试；
    // iOS target（iosArm64 / iosSimulatorArm64）在 P5 接入 macOS 构建环境时启用。
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    jvm()
    if (iosEnabled) {
        iosArm64 {
            binaries.framework {
                baseName = "TingBookShared"
                freeCompilerArgs += "-Xobjc-class-name=TBS"
            }
        }
        iosSimulatorArm64 {
            binaries.framework {
                baseName = "TingBookShared"
                freeCompilerArgs += "-Xobjc-class-name=TBS"
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            implementation("org.jetbrains.kotlinx:atomicfu:0.27.0")
            implementation("io.ktor:ktor-client-core:3.2.3")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
            implementation("io.github.pdvrieze.xmlutil:core:0.90.3")
        }
        androidMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.2.3")
        }
        jvmMain.dependencies {
            implementation("io.ktor:ktor-client-okhttp:3.2.3")
        }
        if (iosEnabled) {
            iosMain.dependencies {
                implementation("io.ktor:ktor-client-darwin:3.2.3")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("io.ktor:ktor-client-mock:3.2.3")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
        }
    }
}
