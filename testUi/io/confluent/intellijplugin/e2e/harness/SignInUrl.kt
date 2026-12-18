package io.confluent.intellijplugin.e2e.harness

// prod CCloud, as CCloudOAuthConfig builds it; testUi can't import plugin classes
private const val AUTHORIZE_URL = "https://login.confluent.io/oauth/authorize"

/** Whether [now] is a CCloud sign-in URL the IDE opened after [before]; the fake browser keeps its last URL. */
internal fun isNewSignInUrl(before: String?, now: String?): Boolean =
    now != null && now != before && now.startsWith(AUTHORIZE_URL)
