package io.confluent.intellijplugin.e2e.harness

import io.confluent.intellijplugin.e2e.tags.SuiteTag
import org.junit.jupiter.api.Tag
import org.junit.platform.commons.support.AnnotationSupport
import org.junit.platform.commons.support.ReflectionSupport
import org.junit.platform.engine.discovery.DiscoverySelectors.selectPackage
import org.junit.platform.engine.discovery.PackageNameFilter.excludePackageNames
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder.request
import org.junit.platform.launcher.core.LauncherFactory

/** Checks the JUnit tags on the UI tests (see "Tagging UI tests" in CONTRIBUTING.md). */
object UiTestTags {
    private val HARNESS_PACKAGE = UiTestTags::class.java.packageName
    private val UI_TEST_PACKAGE = HARNESS_PACKAGE.substringBeforeLast('.')

    /** The tag names of the annotations marked [SuiteTag]. */
    fun suiteTags(): Set<String> =
        ReflectionSupport.findAllClassesInPackage(
            SuiteTag::class.java.packageName,
            { AnnotationSupport.isAnnotated(it, SuiteTag::class.java) },
            { true },
        ).mapNotNull { AnnotationSupport.findAnnotation(it, Tag::class.java).orElse(null)?.value }.toSet()

    /**
     * Each UI test's `Class.method` name (the class relative to the UI test package) and tags, as JUnit
     * discovers them, so they match what a tag expression selects. Leaves out the harness's own tests.
     */
    fun uiTests(): Map<String, Set<String>> {
        // discovery only; without auto-registered listeners, nothing on the classpath reacts to it
        val launcher = LauncherFactory.create(
            LauncherConfig.builder()
                .enableLauncherSessionListenerAutoRegistration(false)
                .enableLauncherDiscoveryListenerAutoRegistration(false)
                .enableTestExecutionListenerAutoRegistration(false)
                .enablePostDiscoveryFilterAutoRegistration(false)
                .build(),
        )
        val plan = launcher.discover(
            request().selectors(selectPackage(UI_TEST_PACKAGE)).filters(excludePackageNames(HARNESS_PACKAGE)).build(),
        )
        // a MethodSource covers @Test and the test templates (@ParameterizedTest, @RepeatedTest, @TestFactory)
        return plan.roots.flatMap(plan::getDescendants).mapNotNull { test ->
            val source = test.source.orElse(null) as? MethodSource ?: return@mapNotNull null
            "${source.className.removePrefix("$UI_TEST_PACKAGE.")}.${source.methodName}" to test.tags.map { it.name }.toSet()
        }.toMap()
    }

    /** One line per test in [tests] that doesn't have exactly one of [suiteTags]. */
    fun problems(tests: Map<String, Set<String>>, suiteTags: Set<String>): List<String> =
        tests.mapNotNull { (test, tags) ->
            val suites = tags.filter { it in suiteTags }.sorted()
            when (suites.size) {
                1 -> null
                0 -> "$test has no suite tag"
                else -> "$test has ${suites.size} suite tags: ${suites.joinToString()}"
            }
        }
}
