package io.confluent.intellijplugin.e2e.harness

private const val AUTHORIZE_URL = "https://login.confluent.io/oauth/authorize"

/** Whether [now] is a CCloud sign-in URL the IDE opened after [before]; the fake browser keeps its last URL. */
internal fun isNewSignInUrl(before: String?, now: String?): Boolean =
    now != null && now != before && now.startsWith(AUTHORIZE_URL)

/** How many of [names] equal [name] exactly; Driver's text locators match substrings. */
internal fun countExact(names: List<String>, name: String): Int = names.count { it == name }
