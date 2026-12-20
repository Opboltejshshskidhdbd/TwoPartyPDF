package com.twoparty.pdfreader.sync

import com.google.gson.Gson
import com.google.gson.JsonParseException

data class SyncManifest(
    val version: Int = CURRENT_VERSION,
    val deviceId: String,
    val items: List<SyncItem> = emptyList(),
    val progress: List<SyncProgress> = emptyList(),
    val tombstones: List<SyncTombstone> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
        private val gson = Gson()

        @JvmStatic
        fun encode(manifest: SyncManifest): String = gson.toJson(manifest)

        @JvmStatic
        fun decode(json: String): SyncManifest {
            val manifest = try {
                gson.fromJson(json, SyncManifest::class.java)
            } catch (error: JsonParseException) {
                throw IllegalArgumentException("Invalid TwoPartyPDF sync manifest", error)
            } ?: throw IllegalArgumentException("Empty TwoPartyPDF sync manifest")

            require(manifest.version == CURRENT_VERSION) { "Unsupported sync manifest version" }
            require(manifest.deviceId.isNotBlank()) { "Sync manifest has no device ID" }
            require(manifest.items.all { it.syncId.isNotBlank() && it.name.isNotBlank() }) {
                "Sync manifest contains an invalid library item"
            }
            require(manifest.progress.all { it.syncId.isNotBlank() && it.lastPage > 0 }) {
                "Sync manifest contains invalid reading progress"
            }
            require(manifest.tombstones.all { it.syncId.isNotBlank() && it.deletedAt > 0 }) {
                "Sync manifest contains an invalid deletion marker"
            }
            return manifest
        }

        @JvmStatic
        fun mergeJson(manifests: List<String>, deviceId: String): String =
            encode(SyncMerge.merge(manifests.map(::decode), deviceId))
    }
}

data class SyncItem(
    val syncId: String,
    val name: String,
    val isFolder: Boolean = false,
    val parentSyncId: String? = null,
    val driveFileId: String? = null,
    val contentHash: String? = null,
    val updatedAt: Long,
)

data class SyncProgress(
    val syncId: String,
    val lastPage: Int,
    val updatedAt: Long,
)

data class SyncTombstone(
    val syncId: String,
    val deletedAt: Long,
)

object SyncMerge {
    fun merge(manifests: List<SyncManifest>, deviceId: String): SyncManifest {
        require(deviceId.isNotBlank()) { "Device ID is required" }

        val tombstones = manifests
            .flatMap { it.tombstones }
            .groupBy { it.syncId }
            .mapValues { (_, entries) -> entries.maxBy { it.deletedAt } }

        val items = manifests
            .flatMap { manifest -> manifest.items.map { manifest.deviceId to it } }
            .groupBy { (_, item) -> item.syncId }
            .mapNotNull { (syncId, entries) ->
                val latest = entries.maxWithOrNull(
                    compareBy<Pair<String, SyncItem>> { it.second.updatedAt }
                        .thenBy { it.first }
                )?.second ?: return@mapNotNull null
                val deletedAt = tombstones[syncId]?.deletedAt
                if (deletedAt != null && deletedAt >= latest.updatedAt) null else latest
            }
            .sortedBy { it.syncId }

        val progress = manifests
            .flatMap { manifest -> manifest.progress.map { manifest.deviceId to it } }
            .groupBy { (_, entry) -> entry.syncId }
            .map { (_, entries) ->
                entries.maxWith(
                    compareBy<Pair<String, SyncProgress>> { it.second.updatedAt }
                        .thenBy { it.first }
                ).second
            }
            .filter { entry -> items.any { it.syncId == entry.syncId } }
            .sortedBy { it.syncId }

        return SyncManifest(
            deviceId = deviceId,
            items = items,
            progress = progress,
            tombstones = tombstones.values.sortedBy { it.syncId },
        )
    }
}
