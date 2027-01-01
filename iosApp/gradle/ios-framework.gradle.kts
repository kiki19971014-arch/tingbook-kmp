import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

// 仅 macOS CI 通过 -Ptingbook.iosEnabled=true 时由 shared/build.gradle.kts 应用。
// baseName 与 -Xobjc-class-name 必须与 iosApp Swift 源码中的 TingBookShared / TBS 前缀一致。
kotlin {
    listOf("iosArm64", "iosSimulatorArm64").forEach { targetName ->
        (targets.getByName(targetName) as KotlinNativeTarget).binaries.framework {
            baseName = "TingBookShared"
            freeCompilerArgs += "-Xobjc-class-name=TBS"
        }
    }
}
