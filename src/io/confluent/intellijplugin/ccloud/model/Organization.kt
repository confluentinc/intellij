package io.confluent.intellijplugin.ccloud.model

/** Represents a Confluent Cloud organization the signed-in user belongs to. */
data class Organization(
    val id: String,
    val displayName: String
)
