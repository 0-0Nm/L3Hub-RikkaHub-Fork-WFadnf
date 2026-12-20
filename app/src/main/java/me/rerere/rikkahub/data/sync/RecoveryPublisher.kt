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
    fun publish(context: Context, tree: Uri, archive: File): Long {
        val root = checkTree(context, tree)
        val size = archive.length()
        require(archive.isFile && size > 0) { "恢复包不存在或为空" }
        val store = Store(context.contentResolver, tree)
        val prefs = context.getSharedPreferences("l3.local.recovery.v1", Context.MODE_PRIVATE)
        val key = tree.toString()
        val previous = prefs.getString(key, null)
        val directory = "$root/$FOLDER"
        if (!store.exists(root, FOLDER, DIR)) {
            store.create(root, FOLDER, DIR)
            check(store.exists(root, FOLDER, DIR)) { "无法确认恢复目录" }
        }

        val name = "recovery-${UUID.randomUUID()}.zip"
        check(!store.exists(directory, name, ZIP)) { "恢复包文件名冲突" }
        val target = store.create(directory, name, ZIP)
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var identity: String? = null
        var expected: String? = null
        var committing = false
        val current: Record
        try {
            check(store.exists(directory, name, ZIP)) { "无法确认新建文件" }
            // Never open with a truncating mode. Check the actual descriptor before writing.
            store.open(target, "rw").use { handle ->
                val fd = handle.fileDescriptor
                val empty = stamp(fd)
                check(empty.size == 0L) { "新文件非空，拒绝覆盖" }
                identity = empty.identity
                archive.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(count > 0 && count <= size - written) { "源恢复包长度异常" }
                        var offset = 0
                        while (offset < count) {
                            val n = Os.write(fd, buffer, offset, count - offset)
                            if (n <= 0) throw IOException("恢复包写入中断")
                            digest.update(buffer, offset, n)
                            written += n
                            offset += n
                        }
                    }
                }
                check(written == size && archive.length() == size) { "源恢复包长度变化" }
                Os.fsync(fd)
            }
            val hash = finish(digest)
            expected = hash
            val verified = store.verify(target, checkNotNull(identity), written, hash)
            current = Record(name, verified, hash)
            committing = true
            check(prefs.edit().putString(key, current.encode()).commit()) { "恢复包记录保存失败" }
        } catch (failure: Exception) {
            // A failed SharedPreferences commit can still have updated its in-memory map.
            val restored = !committing || runCatching {
                prefs.edit().putString(key, previous).commit()
            }.getOrDefault(false)
            val removed = runCatching {
                val partial = store.verify(target, checkNotNull(identity), written, expected ?: finish(digest))
                store.remove(directory, name, partial)
            }.onFailure { failure.addSuppressed(it) }.isSuccess
            if (!removed || !restored) {
                throw IOException("发布失败，旧档未动；请检查 $FOLDER/$name 和本地发布记录", failure)
            }
            throw failure
        }

        // Past the commit point, never roll back the verified new copy on a rotation error.
        if (previous != null) {
            try {
                val old = Record.decode(previous)
                check(old.name != name && old.stamp.identity != current.stamp.identity)
                if (store.exists(directory, old.name, ZIP)) {
                    val uri = store.document("$directory/${old.name}")
                    check(store.verify(uri, old.stamp.identity, old.stamp.size, old.hash) == old.stamp)
                    check(store.exists(directory, name, ZIP))
                    store.checkStamp(target, current.stamp)
                    store.remove(directory, old.name, old.stamp)
                }
            } catch (failure: Exception) {
                throw IOException("新档已校验并保存至 $FOLDER/$name；旧档身份或清理结果无法确认，请手动检查", failure)
            }
        }
        return written
    }

    private fun checkTree(context: Context, tree: Uri): String {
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

    private data class Stamp(val identity: String, val size: Long, val times: String)

    private fun stamp(fd: FileDescriptor): Stamp {
        val s = Os.fstat(fd)
        check(OsConstants.S_ISREG(s.st_mode) && s.st_nlink == 1L && s.st_ino != 0L) { "非独立普通文件" }
        return Stamp("${s.st_dev}:${s.st_ino}", s.st_size, "${s.st_mtime}:${s.st_ctime}")
    }

    private data class Record(val name: String, val stamp: Stamp, val hash: String) {
        // The exact tree URI is the preference key; folder and document ID are deterministic.
        fun encode() = "$name|${stamp.identity}|${stamp.size}|${stamp.times}|$hash"

        companion object {
            fun decode(value: String): Record {
                val fields = value.split('|')
                require(fields.size == 5 && fileName.matches(fields[0]))
                val stamp = Stamp(fields[1], fields[2].toLong(), fields[3])
                require(stamp.size > 0)
                return Record(fields[0], stamp, fields[4])
            }
        }
    }

    private fun finish(digest: MessageDigest) = Base64.encodeToString(digest.digest(), Base64.NO_WRAP)

    private class Store(val resolver: ContentResolver, val tree: Uri) {
        fun document(id: String): Uri = Docs.buildDocumentUriUsingTree(tree, id)

        fun exists(parent: String, name: String, mime: String): Boolean {
            val children = Docs.buildChildDocumentsUriUsingTree(tree, parent)
            val columns = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME,
                Docs.Document.COLUMN_MIME_TYPE)
            val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("无法读取目录")
            return cursor.use {
                var found = false
                while (it.moveToNext()) {
                    val id = it.getString(0)
                    val label = it.getString(1)
                    if (label.equals(name, true) || id.equals("$parent/$name", true)) {
                        check(!found && label == name && id == "$parent/$name" && it.getString(2) == mime) {
                            "目录成员冲突或类型不符：$name"
                        }
                        found = true
                    }
                }
                check(!it.extras.getBoolean(Docs.EXTRA_LOADING) && !it.extras.containsKey(Docs.EXTRA_ERROR)) {
                    "目录读取不完整"
                }
                found
            }
        }

        fun create(parent: String, name: String, mime: String): Uri {
            val uri = try {
                Docs.createDocument(resolver, document(parent), mime, name)
            } catch (e: Exception) {
                throw IOException("创建结果不明，请检查 $name，未尝试删除", e)
            }
            val wanted = document("$parent/$name")
            check(uri == wanted) { "创建结果不符，未尝试删除，请检查 $name 及可能的重名副本" }
            return wanted
        }

        fun open(uri: Uri, mode: String): ParcelFileDescriptor =
            resolver.openFileDescriptor(uri, mode) ?: throw IOException("无法打开恢复包")

        fun verify(uri: Uri, identity: String, size: Long, hash: String): Stamp = open(uri, "r").use {
            val fd = it.fileDescriptor
            val before = stamp(fd)
            check(before.identity == identity && before.size == size) { "恢复包身份或长度不符" }
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = Os.read(fd, buffer, 0, buffer.size)
                if (n == 0) break
                check(n > 0 && n <= size - total) { "回读长度异常" }
                md.update(buffer, 0, n)
                total += n
            }
            check(total == size && finish(md) == hash && stamp(fd) == before) { "恢复包 SHA-256 回读校验失败" }
            before
        }

        fun checkStamp(uri: Uri, expected: Stamp) {
            open(uri, "r").use { check(stamp(it.fileDescriptor) == expected) { "恢复包已变更" } }
        }

        fun remove(parent: String, name: String, expected: Stamp) {
            check(fileName.matches(name) && exists(parent, name, ZIP))
            val uri = document("$parent/$name")
            // SAF has no atomic compare-and-delete. Recheck the live descriptor immediately before deletion.
            open(uri, "r").use {
                check(stamp(it.fileDescriptor) == expected)
                check(Docs.deleteDocument(resolver, uri)) { "未能删除 $name" }
            }
        }
    }
}
