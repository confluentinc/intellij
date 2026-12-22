import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.process.ExecOperations
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.TestIdeUiTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import javax.inject.Inject

rootProject.extensions.add("gradle.version", "9.9.4")
rootProject.extensions.add("kotlin.jvmTarget", "21")
rootProject.extensions.add("kotlin.freeCompilerArgs", listOf("-Xjvm-default=all"))
rootProject.extensions.add("java.sourceCompatibility", "21")
rootProject.extensions.add("java.targetCompatibility", "21")

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm")
    kotlin("plugin.serialization") version "2.2.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
    id("io.sentry.jvm.gradle") version "5.12.1"
    id("org.openapi.generator") version "7.19.0"
    id("jacoco")
}

sentry {
    val sentryAuthToken = System.getenv("SENTRY_AUTH_TOKEN")
    includeSourceContext = !sentryAuthToken.isNullOrEmpty()
    org.set("confluent")
    projectName.set("intellij-plugin")
    authToken.set(sentryAuthToken)
}

// Generate SentryConfig.kt with embedded DSN at build time
val generateSentryConfig = tasks.register("generateSentryConfig") {
    val outputDir = layout.buildDirectory.dir("generated/sources/sentryconfig/kotlin")
    val sentryDsn = System.getenv("SENTRY_DSN") ?: ""

    outputs.dir(outputDir)
    inputs.property("sentryDsn", sentryDsn)

    doLast {
        val configFile = outputDir.get().asFile.resolve("io/confluent/intellijplugin/telemetry/SentryConfig.kt")
        configFile.parentFile.mkdirs()
        configFile.writeText(
            """
            package io.confluent.intellijplugin.telemetry

            /** Sentry configuration embedded at build time from SENTRY_DSN env var. */
            object SentryConfig {
                const val DSN = "$sentryDsn"
                val isConfigured = DSN.isNotBlank()
            }

        """.trimIndent()
        )
    }
}

// Generate SegmentConfig.kt with embedded write key at build time
val generateSegmentConfig = tasks.register("generateSegmentConfig") {
    val outputDir = layout.buildDirectory.dir("generated/sources/segmentconfig/kotlin")
    val segmentWriteKey = System.getenv("SEGMENT_WRITE_KEY") ?: ""

    outputs.dir(outputDir)
    inputs.property("segmentWriteKey", segmentWriteKey)

    doLast {
        val configFile = outputDir.get().asFile.resolve("io/confluent/intellijplugin/telemetry/SegmentConfig.kt")
        configFile.parentFile.mkdirs()
        configFile.writeText(
            """
            package io.confluent.intellijplugin.telemetry

            /** Segment configuration embedded at build time from SEGMENT_WRITE_KEY env var. */
            object SegmentConfig {
                const val WRITE_KEY = "$segmentWriteKey"
            }

        """.trimIndent()
        )
    }
}

repositories {
    intellijPlatform {
        defaultRepositories()
        snapshots()
    }

    mavenCentral()
    maven("https://oss.sonatype.org/content/repositories/snapshots/")
    maven("https://packages.confluent.io/maven/")
}

intellijPlatform {
    // plugin 2.12+ moved the sandbox to .intellijPlatform/, but collect-notices-binary.sh reads it here
    sandboxContainer = layout.buildDirectory.dir("idea-sandbox")
    // building the settings search index launches a headless IDE; CI skips it on PRs, where nothing reads it
    buildSearchableOptions = providers.gradleProperty("skipSearchableOptions").map { it != "true" }.orElse(true)
    pluginConfiguration {
        name = "Confluent"
        // plugin 2.14+ defaults sinceBuild to the bare major version, which would widen plugin.xml's range
        ideaVersion {
            sinceBuild = "261.22158"
        }
    }
}

dependencies {
    intellijPlatform {
        jetbrainsRuntime()
        intellijIdea("2026.1") { useInstaller.set(true) }

        bundledPlugin("com.intellij.modules.json")
        bundledPlugin("com.intellij.microservices.jvm")
        bundledPlugin("com.intellij.spring")
        bundledPlugin("com.intellij.spring.boot")

        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Bundled)
        testFramework(TestFrameworkType.JUnit5)
    }
    implementation(libs.moshi.kotlin)
    implementation(libs.msgpack.core)
    implementation(libs.msgpack.jackson)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kafka.clients)
    // kafka-clients 4.1+ needs jose4j for OAUTHBEARER login (DefaultJwtValidator) but does not declare it (#637)
    implementation(libs.jose4j)

    listOf(
        libs.kafka.avro.serializer,
        libs.kafka.json.schema.serializer,
        libs.kafka.protobuf.serializer,
        libs.kafka.schema.registry.client
    ).forEach {
        implementation(it) {
            exclude("org.apache.kafka", "kafka-clients")
        }
    }

    implementation(libs.aws.apache.client)
    implementation(libs.aws.sso)
    implementation(libs.aws.sts)
    implementation(libs.aws.ssooidc)
    implementation(libs.aws.mskiamauth)
    implementation("com.segment.analytics.java:analytics:3.5.2")

    implementation(libs.glue.schema.registry.serde)
    implementation(libs.generex)
    implementation("io.sentry:sentry:8.23.0")

    // tests
    testImplementation(libs.kotlin.metadata.jvm)
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.wiremock)
    // JUnit 4 runtime required due to IJPL-159134: JUnit5 Test Framework refers to JUnit4 classes
    // See: https://youtrack.jetbrains.com/issue/IJPL-159134
    testRuntimeOnly(libs.junit4)

    testUiImplementation(libs.junit.jupiter.api)
    testUiRuntimeOnly(libs.junit.jupiter.engine)
    testUiRuntimeOnly(libs.junit.platform.launcher)
    // IDE Starter's dependency injection, used to install a custom CIServer
    testUiImplementation(libs.kodein.di)
    // drives the CCloud sign-in page in headless Chromium
    testUiImplementation(libs.playwright)
}

configurations.all { exclude(group = "org.slf4j", module = "slf4j-api") }
// The IDE provides kotlin-stdlib; a bundled copy newer than the oldest supported IDE's breaks
// classes split across both loaders (e.g. kotlin.time.Duration on 2025.3) (#637)
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib") }
// Glue serde's Kotlin 1.9 scripting jar shadows the bundled Kotlin plugin's copy, which plugin 2.20+ always
// loads in tests; the shipped plugin is unaffected because it loads that jar in its own classloader
configurations.testRuntimeClasspath {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-impl-embeddable")
}

sourceSets {
    main {
        java.srcDirs(listOf("src", "gen"))
        kotlin.srcDirs(
            listOf(
                "src",
                "gen",
                layout.buildDirectory.dir("generated/sources/sentryconfig/kotlin"),
                layout.buildDirectory.dir("generated/sources/segmentconfig/kotlin"),
            )
        )
        resources.srcDirs(listOf("resources"))
    }
    test {
        java.srcDirs(listOf("test"))
        kotlin.srcDirs(listOf("test"))
        resources.srcDirs(listOf("test/resources"))
    }
    // must stay outside src/, which is the main source root
    named("testUi") {
        java.setSrcDirs(listOf("testUi"))
        kotlin.setSrcDirs(listOf("testUi"))
        resources.setSrcDirs(listOf("testUi/resources"))
    }
}

tasks.named("compileKotlin") {
    dependsOn(generateSentryConfig, generateSegmentConfig)
}

// Ensure all Sentry plugin tasks run after custom config generation
afterEvaluate {
    tasks.filter {
        (it.name.startsWith("sentry") || it.name.contains("Sentry")) &&
                it.name != "generateSentryConfig"
    }.forEach { sentryTask ->
        sentryTask.mustRunAfter(generateSentryConfig, generateSegmentConfig, "openApiGenerate", "openApiValidate")
    }
}

java {
    sourceCompatibility = JavaVersion.toVersion(ext("java.sourceCompatibility"))
    targetCompatibility = JavaVersion.toVersion(ext("java.targetCompatibility"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(ext("kotlin.jvmTarget")))
        @Suppress("UNCHECKED_CAST")
        freeCompilerArgs.addAll(rootProject.extensions["kotlin.freeCompilerArgs"] as List<String>)
    }
}

tasks.test {
    finalizedBy(tasks.jacocoTestReport, tasks.jacocoTestCoverageVerification)
}

tasks {
    wrapper {
        gradleVersion = ext("gradle.version")
    }

    test {
        useJUnitPlatform()
        systemProperty("ccloud.callback-port", "26639")
        System.getProperty("ccloud.env")?.let { systemProperty("ccloud.env", it) }
        System.getProperty("scaffold.api.env")?.let { systemProperty("scaffold.api.env", it) }
        System.getProperty("scaffold.api.base-url")?.let { systemProperty("scaffold.api.base-url", it) }
        configure<JacocoTaskExtension> {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
    }

    runIde {
        // trust all projects opened in the sandbox IDE, bypassing the "Trust and Open Project" dialog
        systemProperty("idea.trust.all.projects", "true")

        // Pass system properties from gradle.properties or use system property flag with -D flag @see CCloudOAuthConfig
        System.getProperty("ccloud.callback-port")?.let { systemProperty("ccloud.callback-port", it) }
        System.getProperty("ccloud.env")?.let { systemProperty("ccloud.env", it) }
        System.getProperty("scaffold.api.env")?.let { systemProperty("scaffold.api.env", it) }
        System.getProperty("scaffold.api.base-url")?.let { systemProperty("scaffold.api.base-url", it) }
        // Pass Segment write key for dev telemetry testing: ./gradlew runIde -Dconfluent.intellijplugin.segment.writeKey=your_key
        System.getProperty("confluent.intellijplugin.segment.writeKey")
            ?.let { systemProperty("confluent.intellijplugin.segment.writeKey", it) }
        // Enable WebView message viewer feature flag: ./gradlew runIde -Dconfluent.intellijplugin.consumer.webview=true
        System.getProperty("confluent.intellijplugin.consumer.webview")
            ?.let { systemProperty("confluent.intellijplugin.consumer.webview", it) }

        // open a project directly, skipping the Welcome window
        // (override with: IDEA_PROJECT_PATH=/path/to/project before running `gradle runIde`)
        argumentProviders += CommandLineArgumentProvider {
            listOf(System.getenv("IDEA_PROJECT_PATH") ?: "$projectDir")
        }
    }

    named<TestIdeUiTask>("testUi") {
        val idePin = Properties().apply { file("testUi/ide.properties").reader().use { load(it) } }
        val ideVersion = idePin.getProperty("version")?.takeIf { it.isNotBlank() }
        systemProperty("e2e.ide.version", checkNotNull(ideVersion) { "testUi/ide.properties has no version" })
        // show why a test failed, its suppressed plugin errors, and the harness's [e2e] warnings
        testLogging {
            events(TestLogEvent.FAILED, TestLogEvent.SKIPPED, TestLogEvent.STANDARD_ERROR)
            exceptionFormat = TestExceptionFormat.FULL
        }
        // CI publishes the JUnit XML; SecretScan checks each test's failure text but can't reach its output
        reports.junitXml.includeSystemOutLog = false
        reports.junitXml.includeSystemErrLog = false
        // each test launches a full IDE; this JVM only drives it, so keep its heap small to leave room for it
        maxParallelForks = 1
        maxHeapSize = "512m"
        configure<JacocoTaskExtension> { isEnabled = false }
        // CI runs the harness's own tests with the unit tests, so its E2E job leaves them out
        if (providers.gradleProperty("skipE2eHarnessTests").orNull == "true") {
            filter.excludeTestsMatching("io.confluent.intellijplugin.e2e.harness.*")
        }
        // keep Playwright's Chromium download in build/, which persists across Docker runs and `clean` removes
        environment("PLAYWRIGHT_BROWSERS_PATH", layout.buildDirectory.dir("playwright-browsers").get().asFile.path)
        // CCloudLogin.installBrowser fetches only Chromium's headless shell
        environment("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")
        // Playwright's Java side reads DEBUG too, and pw:api or pw:channel would print the values a login types
        environment("DEBUG", "")
        // test a prebuilt zip instead of building one
        System.getenv("E2E_PLUGIN_ZIP")?.takeIf { it.isNotBlank() }?.let { archiveFile.set(file(it)) }
    }

    patchPluginXml {
        val releaseName = System.getenv("RELEASE_NAME")
        // if RELEASE_NAME is set (e.g. from a release job in CI), patch it in plugin.xml
        // so the resulting plugin zip has the correct version number when installed
        if (!releaseName.isNullOrEmpty()) {
            version = releaseName.removePrefix("v")
        }
    }

    jacocoTestReport {
        reports {
            xml.required = true
        }
    }

    // Skip Sentry tasks when auth token is missing
    if (System.getenv("SENTRY_AUTH_TOKEN").isNullOrEmpty()) {
        // Disable all Sentry Gradle plugin tasks that require auth token
        listOf("sentryBundleSourcesJava", "generateSentryBundleIdJava").forEach { taskName ->
            try {
                named(taskName) {
                    enabled = false
                }
            } catch (e: UnknownTaskException) {
                // Task doesn't exist, ignore
            }
        }
    }
}

fun ext(name: String): String =
    rootProject.extensions[name] as? String ?: error("Property `$name` is not defined")

openApiGenerate {
    inputSpec.set("$rootDir/openapi/scaffolding-service.openapi.yaml")
    generatorName.set("kotlin")
    outputDir.set("$rootDir/gen")
    modelPackage.set("io.confluent.intellijplugin.scaffold.model")
    globalProperties.set(
        mapOf(
            "models" to "",
            "modelDocs" to "false",
            "modelTests" to "false"
        )
    )
    configOptions.set(
        mapOf(
            "serializationLibrary" to "moshi",
            "sourceFolder" to ""
        )
    )
}

// Gradle 9 removed `Project.exec`, so task actions get `ExecOperations` injected instead
interface InjectedExecOps {
    @get:Inject
    val execOps: ExecOperations
}

// Fix kotlin.Any types caused by ambiguous allOf compositions in upstream OpenAPI spec
tasks.named("openApiGenerate") {
    outputs.dir(file("$rootDir/gen"))
    val injected = project.objects.newInstance<InjectedExecOps>()
    val root = rootDir

    doLast {
        // Apply patches to fix type issues from ambiguous OpenAPI spec
        // Patches are more maintainable and reviewable than inline string replacement
        listOf(
            "fix-pagination-metadata-types.patch",
            "fix-object-metadata-types.patch",
            "fix-template-spec-types.patch",
            "fix-template-collection-spec-types.patch"
        ).forEach { patchFile ->
            injected.execOps.exec {
                workingDir = root
                commandLine = listOf("git", "apply", "--directory=gen", "openapi/patches/$patchFile")
            }
        }
    }
}

openApiValidate {
    inputSpec.set("$rootDir/openapi/scaffolding-service.openapi.yaml")
}
