package com.vietreader.tts.data.cloud

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class DriveFileMeta(
    val id: String,
    val name: String,
    val modifiedTime: String,
    val size: Long
)

class DriveHttpException(
    val statusCode: Int,
    val errorBody: String?,
    message: String
) : IllegalStateException(message)

/**
 * Handles seamless one-tap background synchronization with Google Drive using
 * the Google Drive REST API v3 and Google Play Services Auth.
 * Backups and book binaries are stored privately in the application's hidden `appDataFolder`.
 */
class GoogleDriveSyncManager(private val context: Context) {

    companion object {
        private const val TAG = "GoogleDriveSyncMgr"
        const val BACKUP_FILENAME = "wordwave_backup.json"
        private const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val OAUTH_SCOPE_STRING = "oauth2:$DRIVE_APPDATA_SCOPE"
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val TEXT_READ_TIMEOUT_MS = 25_000
        private const val BINARY_READ_TIMEOUT_MS = 60_000
        private const val MAX_TEXT_DOWNLOAD_BYTES = 10 * 1024 * 1024
    }

    private fun encodePathSegment(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8192)
        val baos = ByteArrayOutputStream()
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("Dữ liệu sao lưu vượt quá giới hạn cho phép (${maxBytes / (1024 * 1024)} MB).")
                }
                baos.write(buffer, 0, read)
            }
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private val gso: GoogleSignInOptions = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
        .requestEmail()
        .requestProfile()
        .requestScopes(Scope(DRIVE_APPDATA_SCOPE))
        .build()

    private val signInClient: GoogleSignInClient = GoogleSignIn.getClient(context, gso)

    fun getSignedInAccount(): GoogleSignInAccount? {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return null
        val hasAppData = GoogleSignIn.hasPermissions(account, Scope(DRIVE_APPDATA_SCOPE))
        return if (hasAppData) account else null
    }

    fun getSignInIntent(): Intent {
        return signInClient.signInIntent
    }

    fun handleSignInResult(data: Intent?): Result<GoogleSignInAccount> {
        return runCatching {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            task.getResult(ApiException::class.java)
        }
    }

    fun signOut(onComplete: () -> Unit = {}) {
        signInClient.signOut().addOnCompleteListener {
            onComplete()
        }
    }

    suspend fun <T> withDriveToken(block: (token: String) -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            val account = getSignedInAccount()
                ?: throw IllegalStateException("Chưa đăng nhập hoặc chưa cấp quyền Google Drive.")
            val androidAccount = account.account
                ?: throw IllegalStateException("Không tìm thấy thông tin tài khoản Google trên thiết bị.")

            var token = fetchOAuthToken(androidAccount)
            try {
                Result.success(block(token))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UserRecoverableAuthException) {
                Result.failure(e)
            } catch (e: DriveHttpException) {
                if (e.statusCode == 401) {
                    Log.w(TAG, "Drive returned 401, clearing token and retrying once")
                    GoogleAuthUtil.clearToken(context, token)
                    token = fetchOAuthToken(androidAccount)
                    try {
                        Result.success(block(token))
                    } catch (retryErr: DriveHttpException) {
                        Result.failure(mapDriveHttpException(retryErr))
                    }
                } else {
                    Result.failure(mapDriveHttpException(e))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (recoverable: UserRecoverableAuthException) {
            Result.failure(recoverable)
        } catch (e: Exception) {
            Log.w(TAG, "Drive operation failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    suspend fun uploadBackupToDrive(backupJson: String): Result<String> {
        return withDriveToken { token ->
            val existing = findBackupFiles(token)
            val fileId = uploadJsonToAppData(
                token = token,
                fileName = BACKUP_FILENAME,
                json = backupJson,
                existingFileId = existing.firstOrNull()?.id
            )
            if (existing.size > 1) {
                existing.drop(1).forEach { stale ->
                    deleteFileBestEffort(token, stale.id)
                }
            }
            fileId
        }
    }

    suspend fun downloadBackupFromDrive(): Result<String> {
        return withDriveToken { token ->
            val files = findBackupFiles(token)
            val target = files.firstOrNull()
                ?: throw IllegalStateException("Không tìm thấy bản sao lưu nào trên Google Drive của tài khoản này.")
            downloadTextFile(token, target.id)
        }
    }

    private fun fetchOAuthToken(account: android.accounts.Account): String {
        return GoogleAuthUtil.getToken(context, account, OAUTH_SCOPE_STRING)
    }

    fun listAppDataFiles(token: String, query: String? = null, maxPages: Int = 10): List<DriveFileMeta> {
        val allFiles = mutableListOf<DriveFileMeta>()
        var pageToken: String? = null
        var pageCount = 0

        while (pageCount < maxPages) {
            pageCount++
            val baseQuery = if (query.isNullOrBlank()) "trashed = false" else query
            val encodedQuery = URLEncoder.encode(baseQuery, "UTF-8")
            val pageParam = if (!pageToken.isNullOrBlank()) {
                "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}"
            } else {
                ""
            }
            val urlStr = "https://www.googleapis.com/drive/v3/files" +
                "?spaces=appDataFolder" +
                "&q=$encodedQuery" +
                "&orderBy=${URLEncoder.encode("modifiedTime desc", "UTF-8")}" +
                "&pageSize=100" +
                "&fields=${URLEncoder.encode("nextPageToken,files(id,name,modifiedTime,size)", "UTF-8")}" +
                pageParam

            val conn = (URL(urlStr).openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "GET"
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = TEXT_READ_TIMEOUT_MS

                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = readErrorBody(conn)
                    throw DriveHttpException(code, err, "Lỗi truy vấn danh sách Drive ($code): $err")
                }

                val responseText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(responseText)
                val files = root.optJSONArray("files")
                if (files != null) {
                    for (i in 0 until files.length()) {
                        val obj = files.getJSONObject(i)
                        val id = obj.optString("id")
                        val name = obj.optString("name")
                        if (id.isNotBlank() && name.isNotBlank()) {
                            allFiles.add(
                                DriveFileMeta(
                                    id = id,
                                    name = name,
                                    modifiedTime = obj.optString("modifiedTime"),
                                    size = obj.optString("size", "0").toLongOrNull() ?: 0L
                                )
                            )
                        }
                    }
                }
                pageToken = root.optString("nextPageToken").takeIf { it.isNotBlank() }
                if (pageToken == null) break
            } finally {
                conn.disconnect()
            }
        }
        return allFiles
    }

    fun findBackupFiles(token: String): List<DriveFileMeta> {
        val query = "name = '$BACKUP_FILENAME' and trashed = false"
        return listAppDataFiles(token = token, query = query, maxPages = 2)
    }

    fun uploadJsonToAppData(
        token: String,
        fileName: String,
        json: String,
        existingFileId: String?
    ): String {
        val contentBytes = json.toByteArray(Charsets.UTF_8)
        if (!existingFileId.isNullOrBlank()) {
            val encodedId = encodePathSegment(existingFileId)
            val urlStr = "https://www.googleapis.com/upload/drive/v3/files/$encodedId?uploadType=media"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = TEXT_READ_TIMEOUT_MS

                conn.setFixedLengthStreamingMode(contentBytes.size)
                conn.outputStream.use { it.write(contentBytes) }

                val code = conn.responseCode
                if (code in 200..299) {
                    return existingFileId
                }
                val err = readErrorBody(conn)
                throw DriveHttpException(code, err, "Lỗi cập nhật tệp trên Google Drive ($code): $err")
            } finally {
                conn.disconnect()
            }
        } else {
            val boundary = "=======WordwaveDriveBoundary" + System.currentTimeMillis() + "======="
            val urlStr = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = TEXT_READ_TIMEOUT_MS

                val metadataJson = JSONObject().apply {
                    put("name", fileName)
                    put("mimeType", "application/json")
                    put("parents", JSONArray().apply { put("appDataFolder") })
                }.toString()

                val lineEnd = "\r\n"
                val twoDashes = "--"
                val bodyHeader = buildString {
                    append(twoDashes).append(boundary).append(lineEnd)
                    append("Content-Type: application/json; charset=UTF-8").append(lineEnd).append(lineEnd)
                    append(metadataJson).append(lineEnd)
                    append(twoDashes).append(boundary).append(lineEnd)
                    append("Content-Type: application/json; charset=UTF-8").append(lineEnd).append(lineEnd)
                }.toByteArray(Charsets.UTF_8)
                val bodyFooter = (lineEnd + twoDashes + boundary + twoDashes + lineEnd).toByteArray(Charsets.UTF_8)

                val totalLength = bodyHeader.size.toLong() + contentBytes.size.toLong() + bodyFooter.size.toLong()
                conn.setFixedLengthStreamingMode(totalLength)

                conn.outputStream.use { out ->
                    out.write(bodyHeader)
                    out.write(contentBytes)
                    out.write(bodyFooter)
                    out.flush()
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val fileObj = JSONObject(resp)
                    return fileObj.optString("id")
                }
                val err = readErrorBody(conn)
                throw DriveHttpException(code, err, "Lỗi tạo bản sao lưu trên Google Drive ($code): $err")
            } finally {
                conn.disconnect()
            }
        }
    }

    fun uploadBinaryFileToAppData(
        token: String,
        fileName: String,
        mimeType: String,
        sourceFile: File,
        existingFileId: String? = null
    ): String {
        val fileLength = sourceFile.length()
        if (!existingFileId.isNullOrBlank()) {
            val encodedId = encodePathSegment(existingFileId)
            val urlStr = "https://www.googleapis.com/upload/drive/v3/files/$encodedId?uploadType=media"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", mimeType)
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = BINARY_READ_TIMEOUT_MS
                conn.setFixedLengthStreamingMode(fileLength)

                conn.outputStream.use { out ->
                    streamFileToOutput(sourceFile, out)
                    out.flush()
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    return existingFileId
                }
                val err = readErrorBody(conn)
                throw DriveHttpException(code, err, "Lỗi cập nhật tệp sách lên Google Drive ($code): $err")
            } finally {
                conn.disconnect()
            }
        } else {
            val boundary = "=======WordwaveBookBoundary" + System.currentTimeMillis() + "======="
            val urlStr = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = BINARY_READ_TIMEOUT_MS

                val metadataJson = JSONObject().apply {
                    put("name", fileName)
                    put("mimeType", mimeType)
                    put("parents", JSONArray().apply { put("appDataFolder") })
                }.toString()

                val lineEnd = "\r\n"
                val twoDashes = "--"
                val bodyHeader = buildString {
                    append(twoDashes).append(boundary).append(lineEnd)
                    append("Content-Type: application/json; charset=UTF-8").append(lineEnd).append(lineEnd)
                    append(metadataJson).append(lineEnd)
                    append(twoDashes).append(boundary).append(lineEnd)
                    append("Content-Type: ").append(mimeType).append(lineEnd).append(lineEnd)
                }.toByteArray(Charsets.UTF_8)
                val bodyFooter = (lineEnd + twoDashes + boundary + twoDashes + lineEnd).toByteArray(Charsets.UTF_8)

                val totalLength = bodyHeader.size.toLong() + fileLength + bodyFooter.size.toLong()
                conn.setFixedLengthStreamingMode(totalLength)

                conn.outputStream.use { out ->
                    out.write(bodyHeader)
                    streamFileToOutput(sourceFile, out)
                    out.write(bodyFooter)
                    out.flush()
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val resp = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val fileObj = JSONObject(resp)
                    return fileObj.optString("id")
                }
                val err = readErrorBody(conn)
                throw DriveHttpException(code, err, "Lỗi tải tệp sách lên Google Drive ($code): $err")
            } finally {
                conn.disconnect()
            }
        }
    }

    fun downloadTextFile(token: String, fileId: String): String {
        val encodedId = encodePathSegment(fileId)
        val urlStr = "https://www.googleapis.com/drive/v3/files/$encodedId?alt=media"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = TEXT_READ_TIMEOUT_MS

            val code = conn.responseCode
            if (code in 200..299) {
                return readBoundedUtf8(conn.inputStream, MAX_TEXT_DOWNLOAD_BYTES)
            }
            val err = readErrorBody(conn)
            throw DriveHttpException(code, err, "Lỗi tải bản sao lưu từ Google Drive ($code): $err")
        } finally {
            conn.disconnect()
        }
    }

    fun downloadBinaryFileToDisk(token: String, fileId: String, destFile: File) {
        val parentDir = destFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tmpFile = File(parentDir, "${destFile.name}.${UUID.randomUUID()}.tmp")
        val backupFile = File(parentDir, "${destFile.name}.${UUID.randomUUID()}.bak")
        val encodedId = encodePathSegment(fileId)
        val urlStr = "https://www.googleapis.com/drive/v3/files/$encodedId?alt=media"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection)
        var succeeded = false
        var backedUpExisting = false
        try {
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = BINARY_READ_TIMEOUT_MS

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = readErrorBody(conn)
                throw DriveHttpException(code, err, "Lỗi tải tệp sách từ Google Drive ($code): $err")
            }

            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }

            if (destFile.exists()) {
                if (backupFile.exists()) backupFile.delete()
                if (destFile.renameTo(backupFile)) {
                    backedUpExisting = true
                }
            }
            if (!tmpFile.renameTo(destFile)) {
                FileInputStream(tmpFile).use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output, bufferSize = STREAM_BUFFER_SIZE)
                    }
                }
                tmpFile.delete()
            }
            if (backedUpExisting && backupFile.exists()) {
                backupFile.delete()
            }
            succeeded = true
        } finally {
            conn.disconnect()
            if (!succeeded) {
                if (tmpFile.exists()) tmpFile.delete()
                if (backedUpExisting && backupFile.exists() && !destFile.exists()) {
                    backupFile.renameTo(destFile)
                }
            }
        }
    }

    fun deleteFileBestEffort(token: String, fileId: String) {
        val encodedId = encodePathSegment(fileId)
        val urlStr = "https://www.googleapis.com/drive/v3/files/$encodedId"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "DELETE"
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = TEXT_READ_TIMEOUT_MS
            val code = conn.responseCode
            if (code !in 200..299 && code != 404) {
                Log.w(TAG, "Best-effort delete $fileId returned $code")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed deleting Drive file $fileId: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun streamFileToOutput(sourceFile: File, output: java.io.OutputStream) {
        FileInputStream(sourceFile).use { input ->
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
            }
        }
    }

    private fun readErrorBody(conn: HttpURLConnection): String {
        return runCatching {
            conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        }.getOrElse { "" }
    }

    private fun mapDriveHttpException(e: DriveHttpException): IllegalStateException {
        val msg = when (e.statusCode) {
            401, 403 -> "Không có quyền truy cập Google Drive (${e.statusCode}). Vui lòng đăng xuất và đăng nhập lại tài khoản Google."
            404 -> "Không tìm thấy dữ liệu trên Google Drive (404)."
            429 -> "Google Drive đang giới hạn tần suất truy cập (429). Vui lòng thử lại sau ít phút."
            in 500..599 -> "Máy chủ Google Drive đang tạm gián đoạn (${e.statusCode}). Vui lòng thử lại sau."
            else -> e.message ?: "Lỗi kết nối Google Drive (${e.statusCode})."
        }
        return IllegalStateException(msg, e)
    }
}
