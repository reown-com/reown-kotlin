package com.reown.sign.util

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Marks a test that asserts the correct behaviour for a bug that is not fixed yet.
 *
 * Only takes effect in a class that declares `@get:Rule val knownBugRule = KnownBugRule()`.
 * Can be put on a test method or on a whole test class.
 *
 * @param reason the bug, ideally with its ticket, e.g. "WK-123: queue stalls when the head request expires"
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class KnownBug(val reason: String)

/**
 * Inverts the result of tests annotated with [KnownBug], so CI stays green while the bug exists
 * and turns red as soon as it is fixed:
 *
 * - The test fails with an [AssertionError] (failed assertion or MockK verification): the bug is
 *   still there, and the test is reported as skipped with the reason.
 * - The test passes: the bug looks fixed, and the test fails, asking to remove [KnownBug].
 * - Any other exception: the test itself is broken, and the failure is reported as is.
 */
class KnownBugRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement {
        val knownBug = description.getAnnotation(KnownBug::class.java)
            ?: description.testClass?.getAnnotation(KnownBug::class.java)
            ?: return base

        return object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } catch (error: AssertionError) {
                    throw AssumptionViolatedException("Known bug still present: ${knownBug.reason}", error)
                }

                throw AssertionError(
                    "${description.displayName} passed, so this bug looks fixed: ${knownBug.reason}. " +
                        "Remove @KnownBug from the test."
                )
            }
        }
    }
}
