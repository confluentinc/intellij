package io.confluent.intellijplugin.e2e.harness

/**
 * Remembers, per JVM, that the sign-in page refused the test user's password, so later tests fail at once
 * instead of trying again: repeated failures lock the account for every CI run that shares it.
 */
internal object RejectedLogin {
    @Volatile
    private var rejected = false

    fun record() {
        rejected = true
    }

    fun checkNotRejected() {
        if (rejected) {
            throw AssertionError(
                "an earlier test's CCloud sign-in was refused at the password step; not retrying, since repeated " +
                    "failures lock the account",
            )
        }
    }

    internal fun reset() {
        rejected = false
    }
}
