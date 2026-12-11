package com.rge.ai.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class HfModelSummary(
    val id: String,
    val downloads: Long,
    val likes: Int,
    val pipelineTag: String?,
)

data class HfGgufFile(
    val fileName: String,
    val sizeBytes: Long,
)

data class DownloadedLocalModel(
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
)

/**
 * Searches Hugging Face Hub for GGUF-quantized local models, inspects `.gguf` files,
 * and downloads them atomically into the app's local `models/` directory.
 */
class HuggingFaceModelRepository internal constructor(
    private val modelsDir: File,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    constructor(modelsDir: File) : this(modelsDir, DEFAULT_BASE_URL, defaultHttpClient())
    suspend fun searchGgufModels(query: String = "", limit: Int = 20): List<HfModelSummary> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = buildString {
                append(baseUrl.trimEnd('/'))
                append("/api/models?filter=gguf&sort=downloads&direction=-1&limit=")
                append(limit.coerceIn(1, 50))
                if (encoded.isNotEmpty()) {
                    append("&search=").append(encoded)
                }
            }
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .build()

            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Hugging Face search failed (HTTP ${resp.code})")
                }
                resp.body?.string().orEmpty()
            }

            val arr = json.parseToJsonElement(body).jsonArray
            arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                HfModelSummary(
                    id = id,
                    downloads = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L,
                    likes = obj["likes"]?.jsonPrimitive?.intOrNull ?: 0,
                    pipelineTag = obj["pipeline_tag"]?.jsonPrimitive?.contentOrNull,
                )
            }
        }

    suspend fun fetchGgufFiles(repoId: String): List<HfGgufFile> = withContext(Dispatchers.IO) {
        val cleanRepo = repoId.trim().trim('/')
        val url = "${baseUrl.trimEnd('/')}/api/models/$cleanRepo?blobs=true"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()

        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Failed to fetch files for $cleanRepo (HTTP ${resp.code})")
            }
            resp.body?.string().orEmpty()
        }

        val root = json.parseToJsonElement(body) as? JsonObject ?: return@withContext emptyList()
        val siblings = root["siblings"] as? JsonArray ?: return@withContext emptyList()
        siblings.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj["rfilename"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (!name.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
            HfGgufFile(fileName = name, sizeBytes = size)
        }.sortedBy { it.sizeBytes }
    }

    suspend fun downloadGgufModel(
        repoId: String,
        fileName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        val safeName = fileName.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "model.gguf" }
        val finalFile = File(modelsDir, safeName)
        val partFile = File(modelsDir, "$safeName.part")

        val cleanRepo = repoId.trim().trim('/')
        val cleanFile = fileName.trim().trimStart('/')
        val url = "${baseUrl.trimEnd('/')}/$cleanRepo/resolve/main/$cleanFile"
        val req = Request.Builder()
            .url(url)
            .get()
            .build()

        try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw IllegalStateException("Empty download body")
                val total = body.contentLength()
                val buf = ByteArray(64 * 1024)
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                        output.fd.sync()
                    }
                }
            }

            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            finalFile
        } catch (ex: Exception) {
            partFile.delete()
            throw ex
        }
    }

    fun listDownloadedModels(): List<DownloadedLocalModel> {
        if (!modelsDir.exists()) return emptyList()
        return modelsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                DownloadedLocalModel(
                    fileName = it.name,
                    filePath = it.absolutePath,
                    sizeBytes = it.length(),
                )
            }
            .orEmpty()
    }

    fun deleteDownloadedModel(fileName: String): Boolean {
        val target = File(modelsDir, fileName.substringAfterLast('/'))
        return target.exists() && target.delete()
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://huggingface.co"
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
