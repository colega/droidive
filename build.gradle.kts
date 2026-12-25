import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

subprojects {
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
    tasks.withType<JavaCompile>().configureEach {
        sourceCompatibility = "17"
        targetCompatibility = "17"
    }
}

tasks.register("verifyOffline") {
    group = "verification"
    description = "Runs all credential-free JVM verification suites."
    dependsOn(
        ":core:domain:test",
        ":core:protocol:test",
        ":core:testing:test",
        ":runtime:openai:test",
        ":runtime:execution:test",
        ":runtime:memory:test",
        ":runtime:session:test",
    )
}

tasks.register("verifyPublicArtifacts") {
    group = "verification"
    description = "Checks project-authored sources for secrets and excluded scope markers."
    dependsOn(":app:verifyPublicArtifacts")
}

tasks.register("verifyMigrations") {
    group = "verification"
    description = "Runs Room migration verification on a configured device or emulator."
    dependsOn(":app:verifyMigrations")
}

tasks.register("verifyAudioSimulation") {
    group = "verification"
    description = "Runs deterministic PCM and audio-state simulation tests."
    dependsOn(":runtime:audio:testDebugUnitTest")
}

tasks.register("verifyVoiceContracts") {
    group = "verification"
    description = "Runs voice protocol fixture and fake delegation tests."
    dependsOn(":runtime:openai:test", ":runtime:session:test")
}

tasks.register("verifyCostLedger") {
    group = "verification"
    description = "Runs billing, usage reconciliation, and cost ledger fixtures."
    dependsOn(":core:domain:test")
}

tasks.register("verifyPerception") {
    group = "verification"
    description = "Runs accessibility snapshot and sanitization tests."
    dependsOn(":core:protocol:test")
}

tasks.register("verifyExecution") {
    group = "verification"
    description = "Runs policy, task state machine, cancellation, and recovery tests."
    dependsOn(":runtime:execution:test")
}

tasks.register("verifyMemory") {
    group = "verification"
    description = "Runs memory extraction, retrieval, conflict, and deletion tests."
    dependsOn(":runtime:memory:test")
}

tasks.register("verifyEmulatorScenarios") {
    group = "verification"
    description = "Runs cross-application scenarios on a configured emulator."
    dependsOn(":app:verifyEmulatorScenarios")
}
