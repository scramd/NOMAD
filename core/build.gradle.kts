plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.JETBRAINS)
    }
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)
    implementation(libs.core.coroutines)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.core.compress)
    implementation(libs.core.xz)
    implementation(libs.core.sevenzip)
    runtimeOnly(libs.core.sevenzip.platforms)
    implementation(libs.core.jsoup)
    implementation(libs.core.commonmark)
    implementation(libs.core.commonmark.tables)
    implementation(libs.core.commonmark.strikethrough)
    implementation(libs.core.commonmark.autolink)
    testImplementation(kotlin("test"))
    testImplementation(libs.core.coroutines.test)
}

// Deliberately separate from unit tests; set NOMAD_HOME to ~/nomad-sandbox/home.
tasks.register<JavaExec>("realRegistryCheck") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("nomad.core.io.real.IntegrationCheckKt")
    javaLauncher.set(
        javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(25))
            vendor.set(JvmVendorSpec.JETBRAINS)
        }
    )
    if (providers.gradleProperty("takeover").isPresent) args("--takeover")
}

apply(plugin = "com.diffplug.spotless")

configure<com.diffplug.gradle.spotless.SpotlessExtension> {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
    kotlin {
        target("src/**/*.kt")
        ktfmt("0.58").kotlinlangStyle()
    }
    kotlinGradle {
        target("build.gradle.kts")
        ktfmt("0.58").kotlinlangStyle()
    }
}

// Exhaustive interruption runs are explicit; ordinary tests retain focused fault cases.
val crashTests =
    listOf(
        "nomad.core.LoaderRecoveryMatrixTest.*",
        "nomad.core.LoaderOwnershipV2Test.crashMatrixWithHandChanges",
        "nomad.core.LoaderOwnershipRegressionTest.crashMatrix",
        "nomad.core.LoaderOwnershipRegressionTest.crashesDuringRecoveryReplayPromotionEvidence",
        "nomad.core.DoorstopRepairOrderTest.independentEditorMatrix",
        "nomad.core.EntryAttackTest.fineGrainedSwapCrashMatrix",
        "nomad.core.LoaderPartialPlacementTest.reviewEveryPerFileCrashKeepsPreexistingPlayerFiles",
        "nomad.core.ReviewProbeTest.storePromotionRollsBackAtEveryMutationBoundary",
        "nomad.core.ReviewProbeTest.configTransitionRollsBackWithPlugins",
        "nomad.core.ReviewProbeTest.interruptedAdoptionIsRepeatableWithoutGameMutation",
    )

// Keep machine-dependent time budgets out of the ordinary correctness checks.
val performanceTests =
    listOf(
        "nomad.core.ReviewRegressionTest.library300Benchmark",
        "nomad.core.Review6ProbeTest.switchCostWithLargeStore",
        "nomad.core.Review6ProbeTest.explicitTakeoverCostWithLargeStore",
    )

tasks.test {
    inputs.property(
        "otherVolume",
        providers.environmentVariable("NOMAD_TEST_OTHER_VOLUME").orElse(""),
    )
    filter { (crashTests + performanceTests).forEach { excludeTestsMatching(it) } }
    testLogging.events("failed", "skipped")
}

tasks.register<Test>("performanceTests") {
    description = "Measures Library, profile switching and takeover with large collections"
    group = "verification"
    mustRunAfter(tasks.test, "crashTests")
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { performanceTests.forEach { includeTestsMatching(it) } }
    testLogging.showStandardStreams = true
}

tasks.register<Test>("crashTests") {
    description = "Runs exhaustive disk interruption and recovery matrices"
    group = "verification"
    // The normal suite runs a process with the game's name. Keep it out of recovery checks.
    mustRunAfter(tasks.test)
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { crashTests.forEach { includeTestsMatching(it) } }
}

// Preserve the existing entry point for callers.
tasks.register("loaderRecoveryMatrix") { dependsOn("crashTests") }
