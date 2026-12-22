package io.confluent.intellijplugin.e2e.harness

/**
 * Remembers, per JVM, that the sign-in page refused the test user's email or password, so later tests fail at once
 * instead of trying again: repeated failures lock the account for every CI run that shares it.
 */
internal object RejectedLogin {
    @Volatile
    var rejected = false
        private set

    fun record() {
        rejected = true
    }

    fun checkNotRejected() {
        if (rejected) {
            throw AssertionError(
                "an earlier test's CCloud sign-in was refused (wrong email or password); not retrying, since " +
                    "repeated failures lock the account",
            )
        }
    }

    // harness tests share the JVM with UI tests on a local run, so they put back the state they saved
    fun restore(saved: Boolean) {
        rejected = saved
    }
}
