package com.twoparty.pdfreader.desktop

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.twoparty.pdfreader.sync.SyncItem
import com.twoparty.pdfreader.sync.SyncManifest
import com.twoparty.pdfreader.sync.SyncMerge
import com.twoparty.pdfreader.sync.SyncProgress
import com.twoparty.pdfreader.sync.SyncTombstone
import com.sun.net.httpserver.HttpServer
import java.awt.Desktop
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.prefs.Preferences
import javax.swing.SwingUtilities
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.pathString

data class DesktopSyncData(
    var manifest: SyncManifest,
    val localPaths: MutableMap<String, Path>,
)

class DesktopDriveSync {
    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()
    private val gson = Gson()
    private val prefs = Preferences.userRoot().node("com/twoparty/pdfreader/google-drive")
    private val dataDirectory = appDataDirectory()
    private val pdfDirectory = dataDirectory.resolve("library")
    private val stateFile = dataDirectory.resolve("sync-state.json")
    private val pathsFile = dataDirectory.resolve("local-paths.properties")
    private val clientId by lazy { readClientId() }
    private var accessToken: String? = null
    private var accessTokenExpiresAt = 0L

    init {
        Files.createDirectories(pdfDirectory)
    }

    fun isConfigured(): Boolean = clientId.isNotBlank()

    fun isSignedIn(): Boolean = !prefs.get("refreshToken", "").isNullOrBlank()

    fun signOut() {
        prefs.remove("refreshToken")
        accessToken = null
        accessTokenExpiresAt = 0L
    }

    @Synchronized
    fun load(): DesktopSyncData {
        val deviceId = getDeviceId()
        val manifest = if (Files.exists(stateFile)) {
            SyncManifest.decode(Files.readString(stateFile))
        } else {
            SyncManifest(deviceId = deviceId)
        }
        val paths = Properties()
        if (Files.exists(pathsFile)) {
            Files.newInputStream(pathsFile).use(paths::load)
        }
        val localPaths = paths.stringPropertyNames()
            .filter { it.startsWith("path.") }
            .mapNotNull { key ->
                val syncId = key.removePrefix("path.")
                val path = paths.getProperty(key)?.let(Path::of)
                if (path == null || !Files.isRegularFile(path)) null else syncId to path
            }
            .toMap()
            .toMutableMap()
        return DesktopSyncData(manifest, localPaths)
    }

    @Synchronized
    fun save(data: DesktopSyncData) {
        Files.createDirectories(dataDirectory)
        Files.writeString(stateFile, SyncManifest.encode(data.manifest))
        val paths = Properties()
        data.localPaths.forEach { (syncId, path) -> paths.setProperty("path.$syncId", path.pathString) }
        Files.newOutputStream(pathsFile).use { paths.store(it, "TwoPartyPDF local PDF paths") }
    }

    fun addPdf(file: Path): Pair<String, Path> {
        require(Files.isRegularFile(file) && file.extension.equals("pdf", ignoreCase = true)) {
            "Choose a PDF file."
        }
        val data = load()
        val absoluteSource = file.toAbsolutePath().normalize()
        data.localPaths.entries.firstOrNull { (_, path) ->
            path.toAbsolutePath().normalize() == absoluteSource
        }?.let { return it.key to it.value }

        val syncId = UUID.randomUUID().toString()
        val destination = pdfDirectory.resolve("$syncId.pdf")
        Files.copy(file, destination)
        val now = System.currentTimeMillis()
        val item = SyncItem(
            syncId = syncId,
            name = file.name,
            driveFileId = null,
            updatedAt = now,
        )
        data.manifest = data.manifest.copy(items = data.manifest.items + item)
        data.localPaths[syncId] = destination
        save(data)
        return syncId to destination
    }

    @Synchronized
    fun saveProgress(syncId: String, page: Int) {
        if (syncId.isBlank() || page < 1) return
        val data = load()
        val updated = SyncProgress(syncId, page, System.currentTimeMillis())
        data.manifest = data.manifest.copy(
            progress = data.manifest.progress.filterNot { it.syncId == syncId } + updated,
        )
        save(data)
    }

    fun lastPage(syncId: String?): Int =
        if (syncId == null) 1 else load().manifest.progress.firstOrNull { it.syncId == syncId }?.lastPage ?: 1

    fun sync(allowInteractiveSignIn: Boolean = false): DesktopSyncData {
        val token = getAccessToken(allowInteractiveSignIn)
        val local = load()
        val remote = listSyncManifests(token).toMutableList()
        legacyManifest(token)?.let(remote::add)
        var merged = SyncMerge.merge(remote + local.manifest, local.manifest.deviceId)

        val uploadedItems = merged.items.map { item ->
            if (item.isFolder || item.driveFileId != null) {
                item
            } else {
                val path = local.localPaths[item.syncId]
                    ?: throw IllegalStateException("Local PDF is missing: ${item.name}")
                val uploadedId = uploadPdf(token, item, path)
                item.copy(driveFileId = uploadedId, contentHash = sha256(path))
            }
        }
        merged = merged.copy(items = uploadedItems)

        val resolvedPaths = local.localPaths.toMutableMap()
        merged.items.filterNot { it.isFolder }.forEach { item ->
            val existingPath = resolvedPaths[item.syncId]
            if (existingPath == null || !Files.isRegularFile(existingPath)) {
                val output = pdfDirectory.resolve("${item.syncId}.pdf")
                downloadDriveFile(token, item.driveFileId
                    ?: throw IllegalStateException("Drive copy is missing for ${item.name}"), output)
                resolvedPaths[item.syncId] = output
            }
        }

        publishOwnManifest(token, merged)
        val concurrentChanges = load()
        val latestManifest = SyncMerge.merge(
            listOf(merged, concurrentChanges.manifest),
            merged.deviceId,
        )
        val latestPaths = (concurrentChanges.localPaths + resolvedPaths).toMutableMap()
        val latest = DesktopSyncData(latestManifest, latestPaths)
        save(latest)
        return latest
    }

    private fun listSyncManifests(token: String): List<SyncManifest> {
        val manifests = mutableListOf<SyncManifest>()
        var pageToken: String? = null
        do {
            val query = "name contains 'twopartypdf_sync_' and trashed = false"
            val params = mutableListOf(
                "q=${encode(query)}",
                "spaces=drive",
                "pageSize=1000",
                "fields=${encode("nextPageToken,files(id,name)")}",
            )
            if (pageToken != null) params += "pageToken=${encode(pageToken)}"
            val result = getJson("$DRIVE_API/files?${params.joinToString("&")}", token)
            val files = result.getAsJsonArray("files") ?: break
            files.forEach { element ->
                val file = element.asJsonObject
                val name = file.get("name")?.asString.orEmpty()
                if (!name.startsWith(SYNC_PREFIX)) return@forEach
                val fileId = file.get("id").asString
                manifests += SyncManifest.decode(downloadText(token, fileId))
            }
            pageToken = result.get("nextPageToken")?.takeUnless { it.isJsonNull }?.asString
        } while (pageToken != null)
        return manifests
    }

    private fun legacyManifest(token: String): SyncManifest? {
        val query = "name = '$LEGACY_BACKUP_NAME' and trashed = false"
        val response = getJson("$DRIVE_API/files?q=${encode(query)}&spaces=drive&fields=files(id,name)", token)
        val files = response.getAsJsonArray("files") ?: return null
        if (files.isEmpty) return null
        val root = JsonParser.parseString(downloadText(token, files[0].asJsonObject.get("id").asString)).asJsonObject
        val oldItems = root.getAsJsonArray("items") ?: root.getAsJsonArray("library") ?: return null
        val ids = oldItems.associate { item ->
            val obj = item.asJsonObject
            obj.get("id").asInt to (
                obj.get("syncId")?.takeUnless { it.isJsonNull }?.asString
                    ?: obj.get("driveFileId")?.takeUnless { it.isJsonNull }?.asString?.let { "legacy-pdf:$it" }
                    ?: "legacy-item:${obj.get("id").asInt}"
                )
        }
        val items = oldItems.mapNotNull { element ->
            val obj = element.asJsonObject
            val driveFileId = obj.get("driveFileId")?.takeUnless { it.isJsonNull }?.asString
            val isFolder = obj.get("path")?.isJsonNull == true
            if (!isFolder && driveFileId.isNullOrBlank()) return@mapNotNull null
            val id = obj.get("id").asInt
            SyncItem(
                syncId = ids.getValue(id),
                name = obj.get("name").asString,
                isFolder = isFolder,
                parentSyncId = ids[obj.get("parentId")?.asInt ?: 0],
                driveFileId = driveFileId?.takeIf { it.isNotBlank() },
                updatedAt = obj.get("updatedAt")?.asLong ?: root.get("exportedAt")?.asLong ?: 1L,
            )
        }
        val history = root.getAsJsonArray("history")?.mapNotNull { element ->
            val obj = element.asJsonObject
            val syncId = ids[obj.get("itemId")?.asInt ?: 0] ?: return@mapNotNull null
            SyncProgress(syncId, obj.get("lastPage")?.asInt ?: 1, obj.get("timestamp")?.asLong ?: 1L)
        }.orEmpty()
        return SyncManifest(deviceId = "legacy-backup", items = items, progress = history)
    }

    private fun publishOwnManifest(token: String, manifest: SyncManifest) {
        val name = "$SYNC_PREFIX${manifest.deviceId}.json"
        val query = "name = '$name' and trashed = false"
        val response = getJson("$DRIVE_API/files?q=${encode(query)}&spaces=drive&fields=files(id)", token)
        val files = response.getAsJsonArray("files")
        val fileId = files?.firstOrNull()?.asJsonObject?.get("id")?.asString
        val payload = SyncManifest.encode(manifest)
        if (fileId == null) {
            uploadJson(token, name, payload)
        } else {
            val request = HttpRequest.newBuilder(URI("$UPLOAD_API/files/$fileId?uploadType=media"))
                .timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json; charset=UTF-8")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(payload))
                .build()
            sendChecked(request)
        }
    }

    private fun uploadJson(token: String, name: String, payload: String) {
        val boundary = "TwoPartyPDF-${UUID.randomUUID()}"
        val metadata = gson.toJson(mapOf("name" to name, "mimeType" to "application/json"))
        val body = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            "$metadata\r\n--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            "$payload\r\n--$boundary--\r\n"
        val request = HttpRequest.newBuilder(URI("$UPLOAD_API/files?uploadType=multipart&fields=id"))
            .timeout(Duration.ofMinutes(2))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "multipart/related; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        sendChecked(request)
    }

    private fun uploadPdf(token: String, item: SyncItem, file: Path): String {
        val size = Files.size(file)
        require(size > 0) { "PDF is empty: ${item.name}" }
        val metadata = gson.toJson(
            mapOf(
                "name" to "TwoPartyPDF ${item.syncId} - ${item.name}",
                "mimeType" to "application/pdf",
                "appProperties" to mapOf("twoPartySyncId" to item.syncId),
            )
        )
        val initiation = HttpRequest.newBuilder(URI("$UPLOAD_API/files?uploadType=resumable&fields=id"))
            .timeout(Duration.ofMinutes(2))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("X-Upload-Content-Type", "application/pdf")
            .header("X-Upload-Content-Length", size.toString())
            .POST(HttpRequest.BodyPublishers.ofString(metadata))
            .build()
        val response = sendChecked(initiation)
        val session = response.headers().firstValue("Location")
            .orElseThrow { IllegalStateException("Drive did not start a PDF upload.") }
        val upload = HttpRequest.newBuilder(URI(session))
            .timeout(Duration.ofMinutes(10))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/pdf")
            .header("Content-Range", "bytes 0-${size - 1}/$size")
            .PUT(HttpRequest.BodyPublishers.ofFile(file))
            .build()
        val result = JsonParser.parseString(sendChecked(upload).body()).asJsonObject
        return result.get("id")?.asString
            ?: throw IllegalStateException("Drive uploaded the PDF without returning its file ID.")
    }

    private fun downloadDriveFile(token: String, fileId: String, output: Path) {
        Files.createDirectories(output.parent)
        val request = HttpRequest.newBuilder(URI("$DRIVE_API/files/$fileId?alt=media"))
            .timeout(Duration.ofMinutes(10))
            .header("Authorization", "Bearer $token")
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofFile(output))
        if (response.statusCode() !in 200..299) {
            Files.deleteIfExists(output)
            throw IllegalStateException("Drive PDF download failed (HTTP ${response.statusCode()}).")
        }
        require(Files.size(output) > 0) { "Drive returned an empty PDF." }
    }

    private fun downloadText(token: String, fileId: String): String {
        val request = HttpRequest.newBuilder(URI("$DRIVE_API/files/$fileId?alt=media"))
            .timeout(Duration.ofMinutes(2))
            .header("Authorization", "Bearer $token")
            .GET()
            .build()
        return sendChecked(request).body()
    }

    private fun getJson(url: String, token: String): JsonObject {
        val request = HttpRequest.newBuilder(URI(url))
            .timeout(Duration.ofMinutes(2))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .GET()
            .build()
        return JsonParser.parseString(sendChecked(request).body()).asJsonObject
    }

    private fun sendChecked(request: HttpRequest): HttpResponse<String> {
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            val details = runCatching {
                JsonParser.parseString(response.body()).asJsonObject
                    .getAsJsonObject("error")?.get("message")?.asString
            }.getOrNull()
            throw IllegalStateException(
                "Google request failed (HTTP ${response.statusCode()}): ${details ?: response.body()}"
            )
        }
        return response
    }

    @Synchronized
    private fun getAccessToken(allowInteractiveSignIn: Boolean): String {
        if (accessToken != null && accessTokenExpiresAt > System.currentTimeMillis() + 60_000) {
            return accessToken!!
        }
        val refreshToken = prefs.get("refreshToken", "")
        if (refreshToken.isNotBlank()) {
            try {
                val form = form(
                    "client_id" to clientId,
                    "refresh_token" to refreshToken,
                    "grant_type" to "refresh_token",
                )
                val request = HttpRequest.newBuilder(URI(TOKEN_ENDPOINT))
                    .timeout(Duration.ofMinutes(1))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build()
                val result = parseToken(sendChecked(request).body())
                accessToken = result.first
                accessTokenExpiresAt = result.second
                return result.first
            } catch (error: Exception) {
                val invalidGrant = error.message?.contains("invalid_grant", ignoreCase = true) == true
                        || error.message?.contains("HTTP 400", ignoreCase = true) == true
                if (!invalidGrant) throw error
                prefs.remove("refreshToken")
                accessToken = null
                accessTokenExpiresAt = 0L
                if (!allowInteractiveSignIn) {
                    throw IllegalStateException("Google session expired. Click Sync with Drive to sign in again.", error)
                }
            }
        }
        check(allowInteractiveSignIn) { "Sign in to Google Drive to sync this device." }
        val result = authorize()
        accessToken = result.first
        accessTokenExpiresAt = result.second
        return result.first
    }

    private fun authorize(): Pair<String, Long> {
        check(isConfigured()) {
            "Windows Drive sync is not configured. Add a Desktop OAuth client ID to this build."
        }
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        val state = randomUrlSafe(32)
        val verifier = randomUrlSafe(64)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        )
        val callback = CompletableFuture<String>()
        val port = server.address.port
        val redirectUri = "http://localhost:$port/"
        server.createContext("/") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
                .split('&')
                .mapNotNull { part ->
                    val pieces = part.split('=', limit = 2)
                    if (pieces.size == 2) URLDecoder.decode(pieces[0], StandardCharsets.UTF_8) to
                        URLDecoder.decode(pieces[1], StandardCharsets.UTF_8) else null
                }.toMap()
            val code = query["code"]
            val error = query["error"]
            if (query["state"] != state) {
                callback.completeExceptionally(IllegalStateException("Google sign-in state did not match."))
            } else if (!error.isNullOrBlank()) {
                callback.completeExceptionally(IllegalStateException("Google sign-in failed: $error"))
            } else if (!code.isNullOrBlank()) {
                callback.complete(code)
            } else {
                callback.completeExceptionally(IllegalStateException("Google returned no sign-in code."))
            }
            val html = "<html><body>You can close this window and return to TwoPartyPDF.</body></html>"
                .toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html; charset=UTF-8")
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.start()
        try {
            val authUri = URI(
                "$AUTH_ENDPOINT?${form(
                    "client_id" to clientId,
                    "redirect_uri" to redirectUri,
                    "response_type" to "code",
                    "scope" to DRIVE_SCOPE,
                    "access_type" to "offline",
                    "prompt" to "consent select_account",
                    "state" to state,
                    "code_challenge" to challenge,
                    "code_challenge_method" to "S256",
                )}"
            )
            check(Desktop.isDesktopSupported()) { "This computer cannot open a browser for Google sign-in." }
            Desktop.getDesktop().browse(authUri)
            val code = callback.get(5, TimeUnit.MINUTES)
            val form = form(
                "client_id" to clientId,
                "code" to code,
                "code_verifier" to verifier,
                "grant_type" to "authorization_code",
                "redirect_uri" to redirectUri,
            )
            val request = HttpRequest.newBuilder(URI(TOKEN_ENDPOINT))
                .timeout(Duration.ofMinutes(1))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build()
            val tokenResponse = sendChecked(request).body()
            val result = parseToken(tokenResponse)
            val body = JsonParser.parseString(tokenResponse).asJsonObject
            body.get("refresh_token")?.takeUnless { it.isJsonNull }?.asString?.let {
                prefs.put("refreshToken", it)
            }
            return result
        } finally {
            server.stop(0)
        }
    }

    private fun parseToken(json: String): Pair<String, Long> {
        val body = JsonParser.parseString(json).asJsonObject
        val token = body.get("access_token")?.asString
            ?: throw IllegalStateException("Google returned no access token.")
        val expiresIn = body.get("expires_in")?.asLong ?: 3600L
        return token to (System.currentTimeMillis() + expiresIn * 1000)
    }

    private fun readClientId(): String {
        val properties = Properties()
        DesktopDriveSync::class.java.getResourceAsStream("/google-oauth.properties")?.use(properties::load)
        return properties.getProperty("clientId").orEmpty().trim()
    }

    private fun getDeviceId(): String {
        val saved = prefs.get("deviceId", "")
        if (saved.isNotBlank()) return saved
        val created = UUID.randomUUID().toString()
        prefs.put("deviceId", created)
        return created
    }

    private fun appDataDirectory(): Path {
        val appData = System.getenv("APPDATA")
        return if (!appData.isNullOrBlank()) {
            Path.of(appData, "TwoPartyPDF")
        } else {
            Path.of(System.getProperty("user.home"), ".twopartypdf")
        }
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun randomUrlSafe(size: Int): String {
        val bytes = ByteArray(size)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun form(vararg fields: Pair<String, String>): String =
        fields.joinToString("&") { "${encode(it.first)}=${encode(it.second)}" }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    companion object {
        private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val DRIVE_API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val SYNC_PREFIX = "twopartypdf_sync_"
        private const val LEGACY_BACKUP_NAME = "twopartypdf_library_backup.json"
    }
}
