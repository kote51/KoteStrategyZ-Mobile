package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.GeoCatalogRepository

/**
 * Creates the fail-closed Android catalog repository from the APK trust anchor
 * and encrypted no-backup storage. A missing publisher key disables installation.
 */
object GeoCatalogRuntime {
    fun repository(context: Context): GeoCatalogRepository = GeoCatalogRepository(
        trustedPublisherKey = GeoCatalogTrustAnchor.publisherKey(context.applicationContext),
        store = AndroidGeoCatalogSnapshotStore(context.applicationContext),
    )
}
