package me.rerere.rikkahub.data.sync

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract as Docs
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Blocking, process-local single writer. The caller owns the source archive. */
internal object RecoveryPublisher {
    private const val AUTHORITY = "com.android.externalstorage.documents"
    private const val FOLDER = "L3-Studio-Recovery"
    private const val ZIP = "application/zip"
    private const val DIR = Docs.Document.MIME_TYPE_DIR
    private val fileName = Regex("""recovery-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.zip""")

    @Synchronized
    fun publish(context: Context, tree: Uri, archive: File, stage: (String) -> Unit): Long {
        stage("检查目录授权")
        val root = checkTree(context, tree)
        val size = archive.length()
        BackupWork.requireArchive(archive)
        if (root.startsWith("primary:")) {
            stage("检查目标空间")
            checkRecoverySpace(context.noBackupFilesDir.usableSpace, size)
        }
        val resolver = context.contentResolver
        val store = Store(resolver, tree)
        val prefs = context.getSharedPreferences("studio.verified.recovery.v2", Context.MODE_PRIVATE)
        val key = tree.toString()
        val previous = prefs.getString(key, null)
        stage("定位恢复目录")
        val folder = store.find(root, FOLDER, true) ?: store.create(root, FOLDER, DIR)
        val directory = Docs.getDocumentId(folder)
        stage("创建 ZIP")
        val name = "recovery-${UUID.randomUUID()}.zip"
        val target = store.create(directory, name, ZIP)
        val digest = MessageDigest.getInstance("SHA-256")
        stage("写入 ZIP")
        checkNotNull(resolver.openOutputStream(target, "w")).use { out ->
            val length = java.security.DigestInputStream(archive.inputStream(), digest).use { input ->
                copyMeasured(input, out, size) { pct, bytes -> BackupTasks.transfer("写入 ZIP", pct, bytes, size) }
            }
            check(length == size)
            out.flush()
        }
        val hash = finish(digest)
        stage("回读 ZIP")
        check(store.matches(target, size, hash) { pct, bytes -> BackupTasks.transfer("回读校验", pct, bytes, size) })
        stage("登记恢复点")
        check(prefs.edit().putString(key, "$name|$size|$hash").commit())
        if (previous != null) {
            stage("核对旧档")
            try {
                val fields = previous.split('|')
                check(fields.size == 3 && fileName.matches(fields[0]) && fields[0] != name)
                val old = store.find(directory, fields[0], false)
                if (old != null) {
                    check(old != target && store.matches(old, fields[1].toLong(), fields[2]))
                    check(store.find(directory, name, false) == target && store.matches(target, size, hash))
                    check(store.find(directory, fields[0], false) == old)
                    check(Docs.deleteDocument(resolver, old))
                }
            } catch (e: Exception) {
                throw IOException("新档已校验，旧档未确认", e)
            }
        }
        return size
    }

    fun checkTree(context: Context, tree: Uri): String {
        require(tree.scheme == "content" && tree.authority == AUTHORITY &&
            tree.pathSegments.size == 2 && tree.pathSegments.first() == "tree"
        ) { "请选择本机外部存储中的文件夹" }
        val id = Docs.getTreeDocumentId(tree)
        val path = id.substringAfter(':', "")
        require(tree == Docs.buildTreeDocumentUri(AUTHORITY, id) &&
            id.substringBefore(':').matches(Regex("[A-Za-z0-9_-]+")) &&
            path.split('/').all { it.isNotBlank() && it != "." && it != ".." } &&
            path.none { it == ':' || it == '\\' || it.isISOControl() }
        ) { "禁止使用存储根目录或无效路径" }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        check(context.checkUriPermission(tree, Process.myPid(), Process.myUid(), flags) ==
            PackageManager.PERMISSION_GRANTED) { "请重新选择并授权读写目录" }
        val doc = Docs.buildDocumentUriUsingTree(tree, id)
        check(context.contentResolver.getType(doc) == DIR) { "授权目录不可用" }
        return id
    }

    private fun finish(digest: MessageDigest) = Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
    private class Store(val resolver: ContentResolver, val tree: Uri) {
        fun find(parent: String, name: String, directory: Boolean): Uri? {
            val children = Docs.buildChildDocumentsUriUsingTree(tree, parent)
            val cols = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME, Docs.Document.COLUMN_MIME_TYPE)
            return checkNotNull(resolver.query(children, cols, null, null, null)).use { cursor ->
                var match: Uri? = null
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) != name) continue
                    val id = cursor.getString(0)
                    require(match == null && id == "$parent/$name" && (cursor.getString(2) == DIR) == directory)
                    match = Docs.buildDocumentUriUsingTree(tree, id)
                }
                check(!cursor.extras.getBoolean(Docs.EXTRA_LOADING) && !cursor.extras.containsKey(Docs.EXTRA_ERROR))
                match
            }
        }
        fun create(parent: String, name: String, mime: String): Uri {
            val parentUri = Docs.buildDocumentUriUsingTree(tree, parent)
            val actual = checkNotNull(Docs.createDocument(resolver, parentUri, mime, name))
            check(actual.scheme == tree.scheme && actual.authority == tree.authority &&
                Docs.getTreeDocumentId(actual) == Docs.getTreeDocumentId(tree) && Docs.getDocumentId(actual) == "$parent/$name")
            return actual
        }
        fun matches(uri: Uri, size: Long, hash: String, progress: (Int, Long) -> Unit = { _, _ -> }): Boolean {
            val md = MessageDigest.getInstance("SHA-256")
            val total = java.security.DigestInputStream(checkNotNull(resolver.openInputStream(uri)), md).use {
                copyMeasured(it, null, size, progress)
            }
            return total == size && finish(md) == hash
        }
    }
}
