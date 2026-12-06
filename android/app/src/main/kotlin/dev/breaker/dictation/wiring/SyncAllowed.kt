package dev.breaker.dictation.wiring

import android.content.pm.ApplicationInfo

/**
 * The release switch for sync: true only once the project owner has signed off the Phase 19 gate
 * (`docs/04-build-order.md`, "Gates and releases": encryption by default). It is false: no release
 * build turns sync on before then, and the gate row lists what is still missing. Flipping it is
 * that sign-off, in one place; [SyncAllowedTest] pins it at false until the gate row says passed.
 */
internal const val SYNC_RELEASE_GATE_PASSED: Boolean = false

/** One pure decision: is sync allowed in this build.
 *
 * Reads the runtime debuggable flag (ApplicationInfo.FLAG_DEBUGGABLE), never the
 * manifest attribute (ManifestGateTest refuses android:debuggable). Plain JVM:
 * an Int in, a Boolean out. Tests pass raw flag ints.
 *
 * applicationInfo.flags on the Application holds FLAG_DEBUGGABLE (2) exactly
 * when the build is debuggable; any other value means release. A debuggable build
 * may always sync; a release build only when [releaseGatePassed], which is
 * [SYNC_RELEASE_GATE_PASSED] unless a test passes another value. When sync is on,
 * the app always gives the queue the record keys port, so every push is sealed. */
internal fun syncAllowed(flags: Int, releaseGatePassed: Boolean = SYNC_RELEASE_GATE_PASSED): Boolean =
    (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 || releaseGatePassed
