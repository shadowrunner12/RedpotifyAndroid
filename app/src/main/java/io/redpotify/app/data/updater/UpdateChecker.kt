package io.redpotify.app.data.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.redpotify.app.BuildConfig
import io.redpotify.app.domain.model.ReleaseAssetInfo
import io.redpotify.app.domain.model.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

sealed interface InstallTriggerResult {
    data object InstallerOpened : InstallTriggerResult
    data object NeedsUnknownSourcesPermission : InstallTriggerResult
    data class Failed(val reason: String) : InstallTriggerResult
}

/**
 * Core in-app updater using the app's unified OkHttpClient (respecting RedpotifyDns & proxy):
 * 1. Fetches latest GitHub Release from `shadowrunner12/RedpotifyAndroid`.
 * 2. Selects best matching APK for device ABI (`arm64-v8a` -> `universal`).
 * 3. Downloads APK with progress callbacks and verifies SHA-256 against `SHA256SUMS.txt`.
 * 4. Opens the Android system installer (requesting Install Unknown Apps permission when needed).
 */
class UpdateChecker(
    private val okHttpClientProvider: () -> OkHttpClient,
    private val latestReleaseApiUrl: String = DEFAULT_LATEST_RELEASE_API,
    private val currentVersionProvider: () -> String = { BuildConfig.VERSION_NAME.removeSuffix("-debug") },
    private val supportedAbisProvider: () -> Array<String> = { Build.SUPPORTED_ABIS }
) {
    companion object {
        const val DEFAULT_LATEST_RELEASE_API =
            "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"

        fun isNewerVersion(candidate: String, current: String): Boolean {
            val a = candidate.removePrefix("v").substringBefore("-")
                .split(".").mapNotNull { it.filter(Char::isDigit).toIntOrNull() }
            val b = current.removePrefix("v").substringBefore("-")
                .split(".").mapNotNull { it.filter(Char::isDigit).toIntOrNull() }
            val maxLen = maxOf(a.size, b.size)
            for (i in 0 until maxLen) {
                val av = a.getOrElse(i) { 0 }
                val bv = b.getOrElse(i) { 0 }
                if (av != bv) return av > bv
            }
            return false
        }

        fun selectAssetForAbis(
            assets: List<ReleaseAssetInfo>,
            supportedAbis: Array<String>
        ): ReleaseAssetInfo? {
            val apks = assets.filter {
                it.name.endsWith(".apk", ignoreCase = true) &&
                    !it.name.contains("unsigned", ignoreCase = true) &&
                    !it.name.endsWith("-debug.apk", ignoreCase = true)
            }
            if (apks.isEmpty()) return null
            if (supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }) {
                apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }?.let { return it }
            }
            apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }?.let { return it }
            return apks.firstOrNull()
        }

        fun parseSha256Sums(text: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split(Regex("""\s+"""), limit = 2)
                if (parts.size == 2) {
                    val hash = parts[0].lowercase()
                    val fileName = parts[1].removePrefix("*").substringAfterLast("/")
                    if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }) {
                        map[fileName] = hash
                    }
                }
            }
            return map
        }

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    suspend fun checkForUpdates(): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val client = okHttpClientProvider()
            val req = Request.Builder()
                .url(latestReleaseApiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Redpotify-Android/${BuildConfig.VERSION_NAME}")
                .build()

            val releaseJson = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub API returned HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                Json.parseToJsonElement(body) as? JsonObject ?: error("Malformed GitHub release JSON")
            }

            val tagName = releaseJson["tag_name"]?.jsonPrimitive?.contentOrNull
                ?: error("Missing tag_name in release")
            val latestClean = tagName.removePrefix("v")
            val currentClean = currentVersionProvider().removePrefix("v")
            val changelog = releaseJson["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val htmlUrl = releaseJson["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val assetsArray = releaseJson["assets"] as? JsonArray
            val allAssets = assetsArray?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val digest = obj["digest"]?.jsonPrimitive?.contentOrNull
                    ?.removePrefix("sha256:")?.takeIf { it.length == 64 }
                ReleaseAssetInfo(name = name, downloadUrl = url, sizeBytes = size, sha256 = digest)
            }.orEmpty()

            val selectedAsset = selectAssetForAbis(allAssets, supportedAbisProvider())
            var expectedSha256 = selectedAsset?.sha256

            if (expectedSha256 == null && selectedAsset != null) {
                val sumsAsset = allAssets.firstOrNull {
                    it.name.equals("SHA256SUMS.txt", ignoreCase = true) ||
                        it.name.endsWith(".sha256", ignoreCase = true)
                }
                if (sumsAsset != null) {
                    val sumsText = runCatching {
                        val sReq = Request.Builder().url(sumsAsset.downloadUrl).build()
                        client.newCall(sReq).execute().use { r ->
                            if (r.isSuccessful) r.body?.string().orEmpty() else ""
                        }
                    }.getOrDefault("")
                    expectedSha256 = parseSha256Sums(sumsText)[selectedAsset.name]
                }
            }

            UpdateInfo(
                currentVersion = currentClean,
                latestVersion = latestClean,
                tagName = tagName,
                updateAvailable = isNewerVersion(latestClean, currentClean),
                changelog = changelog,
                releaseUrl = htmlUrl,
                selectedAsset = selectedAsset,
                expectedSha256 = expectedSha256
            )
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        update: UpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val asset = update.selectedAsset ?: error("No compatible APK asset found in release ${update.tagName}")
            val expectedHash = update.expectedSha256
                ?: error("Missing SHA-256 checksum for ${asset.name}; refusing unverified install")

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean older downloaded APKs
            updatesDir.listFiles()?.forEach { it.delete() }
            val outFile = File(updatesDir, asset.name)

            val client = okHttpClientProvider()
            val req = Request.Builder()
                .url(asset.downloadUrl)
                .header("User-Agent", "Redpotify-Android/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed with HTTP ${resp.code}")
                val body = resp.body ?: error("Empty APK response body")
                val total = body.contentLength().takeIf { it > 0 } ?: asset.sizeBytes
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }

            val actualHash = computeFileSha256(outFile)
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                outFile.delete()
                error("SHA-256 verification failed! Expected $expectedHash but got $actualHash")
            }
            onProgress(1f)
            outFile
        }
    }

    fun launchSystemInstaller(context: Context, apkFile: File): InstallTriggerResult {
        if (!apkFile.exists()) return InstallTriggerResult.Failed("APK file missing")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return InstallTriggerResult.NeedsUnknownSourcesPermission
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            InstallTriggerResult.InstallerOpened
        }.getOrElse {
            InstallTriggerResult.Failed(it.message ?: "Could not open installer")
        }
    }
}
