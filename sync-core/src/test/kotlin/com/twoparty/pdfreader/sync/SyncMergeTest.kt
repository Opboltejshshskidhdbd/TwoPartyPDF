package com.twoparty.pdfreader.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeTest {
    @Test
    fun keepsLatestItemAndProgressAcrossDevices() {
        val merged = SyncMerge.merge(
            listOf(
                SyncManifest(
                    deviceId = "phone",
                    items = listOf(SyncItem("doc", "Old title", updatedAt = 10)),
                    progress = listOf(SyncProgress("doc", 3, 10)),
                ),
                SyncManifest(
                    deviceId = "pc",
                    items = listOf(SyncItem("doc", "New title", updatedAt = 20)),
                    progress = listOf(SyncProgress("doc", 15, 20)),
                ),
            ),
            "phone",
        )

        assertEquals("New title", merged.items.single().name)
        assertEquals(15, merged.progress.single().lastPage)
    }

    @Test
    fun deletionWinsUnlessALaterEditIsNewer() {
        val deleted = SyncMerge.merge(
            listOf(
                SyncManifest(deviceId = "phone", items = listOf(SyncItem("doc", "Book", updatedAt = 10))),
                SyncManifest(deviceId = "pc", tombstones = listOf(SyncTombstone("doc", 11))),
            ),
            "phone",
        )
        val restored = SyncMerge.merge(
            listOf(
                SyncManifest(deviceId = "phone", items = listOf(SyncItem("doc", "Book", updatedAt = 12))),
                SyncManifest(deviceId = "pc", tombstones = listOf(SyncTombstone("doc", 11))),
            ),
            "phone",
        )

        assertTrue(deleted.items.isEmpty())
        assertEquals("Book", restored.items.single().name)
    }
}
