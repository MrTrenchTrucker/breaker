package dev.breaker.server.syncapi.db

import dev.breaker.server.syncapi.accounts.UsernameRules

/** Migration 13: replaces signin_attempts with one row per (name, address key). The row with address key '' is the name row. */
internal object SchemaV13 {
    private val dropSigninAttempts: String =
        "DROP TABLE signin_attempts"

    private val createSigninAttempts: String =
        "CREATE TABLE signin_attempts (" +
            "  username_lower TEXT NOT NULL " +
            "CHECK (length(username_lower) BETWEEN 1 AND ${UsernameRules.MAX_LENGTH} AND username_lower = lower(username_lower)), " +
            "  address_key TEXT NOT NULL DEFAULT '' CHECK (length(address_key) <= 64), " +
            "  wrong_count INTEGER NOT NULL DEFAULT 0 CHECK (wrong_count >= 0), " +
            "  locked_until_ms INTEGER NOT NULL DEFAULT 0 CHECK (locked_until_ms >= 0), " +
            "  last_attempt_ms INTEGER NOT NULL CHECK (last_attempt_ms >= 0), " +
            "  PRIMARY KEY (username_lower, address_key))"

    val MIGRATION: Migration = Migration(
        13,
        listOf(dropSigninAttempts, createSigninAttempts),
    )
}
