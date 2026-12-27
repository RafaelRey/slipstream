package io.github.cfraz89.slipstream

import androidx.compose.runtime.snapshots.Snapshot

/** Compose state created inside a snapshot, so any thread may be first to touch it, mid-composition too. */
fun <T> shared(create: () -> T): T = Snapshot.global { Snapshot.withMutableSnapshot(create) }
