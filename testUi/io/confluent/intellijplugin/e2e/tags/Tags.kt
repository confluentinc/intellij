package io.confluent.intellijplugin.e2e.tags

import org.junit.jupiter.api.Tag

/** Marks a tag annotation as a suite tag: the feature a UI test covers. Each UI test has exactly one. */
@Target(AnnotationTarget.ANNOTATION_CLASS)
annotation class SuiteTag

/** A quick check of a core flow, worth running on every PR. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Tag("smoke")
annotation class Smoke

/** The Confluent tool window. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@SuiteTag
@Tag("tool-window")
annotation class ToolWindow
