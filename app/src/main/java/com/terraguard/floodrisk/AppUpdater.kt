package com.terraguard.floodrisk

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val tagName: String,
    val buildNumber: Int,
    val apkUrl: String,
    val releaseNotes: String
)

/**
 * Checks GitHub Releases API (no API key needed for public repos),
 * compares build numbers against BuildConfig.VERSION_CODE, downloads
 * the new APK, and triggers the native Android Package Installer.
 */
object AppUpdater {

    private const val PREFS_NAME = "terraguard_prefs"
    private const val KEY_GITHUB_REPO = "github_repo"
    private const val DEFAULT_REPO = ""

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun getSavedRepo(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_GITHUB_REPO, DEFAULT_REPO)?.trim() ?: DEFAULT_REPO
    }

    fun saveRepo(context: Context, repo: String) {
        val clean = repo.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GITHUB_REPO, clean)
            .apply()
    }

    suspend fun checkForUpdate(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        val repo = getSavedRepo(context)
        if (repo.isEmpty() || !repo.contains("/")) return@withContext null

        val url = "https://api.github.com/repos/$repo/releases/latest"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "TerraGuard-Android")
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "")
                val notes = json.optString("body", "New version available on GitHub.")

                val remoteBuild = tag.substringAfterLast(".").toIntOrNull() ?: return@withContext null
                if (remoteBuild <= BuildConfig.VERSION_CODE) return@withContext null

                val assets = json.optJSONArray("assets") ?: return@withContext null
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "")
                        break
                    }
                }
                if (apkUrl.isNullOrEmpty()) return@withContext null

                UpdateInfo(
                    tagName = tag,
                    buildNumber = remoteBuild,
                    apkUrl = apkUrl,
                    releaseNotes = notes
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadApk(context: Context, apkUrl: String): File? = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "TerraGuard-update.apk")

        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "TerraGuard-Android")
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            if (targetFile.exists() && targetFile.length() > 100_000) targetFile else null
        } catch (_: Exception) {
            null
        }
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
