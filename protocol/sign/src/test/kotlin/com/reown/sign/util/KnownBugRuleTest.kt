package com.reown.sign.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

class KnownBugRuleTest {
    private val rule = KnownBugRule()

    private val passing = object : Statement() {
        override fun evaluate() = Unit
    }

    private val failingAssertion = object : Statement() {
        override fun evaluate() = throw AssertionError("expected 2 events but was 1")
    }

    private val crashing = object : Statement() {
        override fun evaluate() = throw IllegalStateException("broken test setup")
    }

    private fun description(vararg annotations: Annotation): Description =
        Description.createTestDescription(KnownBugRuleTest::class.java, "someTest", *annotations)

    @Test
    fun `should leave tests without KnownBug untouched`() {
        assertSame(passing, rule.apply(passing, description()))
    }

    @Test
    fun `should report a failing KnownBug test as skipped`() {
        try {
            rule.apply(failingAssertion, description(KnownBug("WK-1: queue stalls"))).evaluate()
            fail("Expected AssumptionViolatedException")
        } catch (skipped: AssumptionViolatedException) {
            assertTrue(skipped.message!!.contains("WK-1: queue stalls"))
            assertTrue(skipped.cause is AssertionError)
        }
    }

    @Test
    fun `should fail a KnownBug test that passes`() {
        try {
            rule.apply(passing, description(KnownBug("WK-1: queue stalls"))).evaluate()
            fail("Expected AssertionError")
        } catch (fixed: AssertionError) {
            assertTrue(fixed.message!!.contains("Remove @KnownBug"))
            assertTrue(fixed.message!!.contains("WK-1: queue stalls"))
        }
    }

    @Test
    fun `should propagate exceptions that are not assertion failures`() {
        try {
            rule.apply(crashing, description(KnownBug("WK-1: queue stalls"))).evaluate()
            fail("Expected IllegalStateException")
        } catch (crash: IllegalStateException) {
            assertEquals("broken test setup", crash.message)
        }
    }

    @Test
    fun `should apply KnownBug declared on the test class`() {
        val classDescription = Description.createTestDescription(AnnotatedClass::class.java, "someTest")

        try {
            rule.apply(failingAssertion, classDescription).evaluate()
            fail("Expected AssumptionViolatedException")
        } catch (skipped: AssumptionViolatedException) {
            assertTrue(skipped.message!!.contains("WK-2: class level"))
        }
    }

    @KnownBug("WK-2: class level")
    private class AnnotatedClass
}
