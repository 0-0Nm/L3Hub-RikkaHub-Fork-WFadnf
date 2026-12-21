package me.rerere.rikkahub.data.sync

import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.booleanOrNull
import me.rerere.rikkahub.data.model.FloatingBubbleIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.migration.SettingsJsonMigrator
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.SQLiteConfiguration
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.MediaCreationFiles
import me.rerere.rikkahub.utils.AppLanguage
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Shared archive format and restore lifecycle for local, WebDAV and S3 backups. */
class BackupManager(
    private val context: Context,
    private val database: AppDatabase,
    private val settingsStore: SettingsStore,
    private val json: Json,
) {
    private val restoreMutex = Mutex()

    suspend fun createBackup(includeDatabase: Boolean, includeFiles: Boolean): File =
        buildArchive(includeDatabase, includeFiles, null)

    internal suspend fun buildArchive(includeDatabase: Boolean, includeFiles: Boolean, proof: RecoveryProof?): File = withContext(Dispatchers.IO) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        proof?.stage = "创建私有工作区"
        val work = BackupWork.directory(context.noBackupFilesDir)
        val archive = File.createTempFile("backup_${timestamp}_", ".zip", work)
        val staging = try { Files.createTempDirectory(work.toPath(), "stage-").toFile() }
        catch (e: Throwable) { archive.delete(); throw e }
        val meter = PackMeter()
        try {
            val settings = settingsStore.awaitLoaded()
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val iconFile = bubbleFile(context, settings.displaySetting.floatingBubbleIcon)
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("settings.json"))
                val settingsJson = json.encodeSettings(
                    settings = settings,
                    launchCount = settingsStore.launchCountFlow.first(),
                    appLanguageTag = AppLanguage.currentTag(context),
                    newOnStart = prefs.getBoolean(NEW_ON_START, true),
                    lastChat = proof?.chat ?: if (includeDatabase) validBackupChat(prefs.getString(LAST_CHAT, null)) else null,
                )
                zip.write(settingsJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                if (includeDatabase) {
                    val snapshot = File(staging, SQLiteConfiguration.DATABASE_NAME)
                    proof?.stage = "创建数据库快照"
                    BackupTasks.phase("创建数据库快照")
                    DatabaseBackup.createSnapshot(database.openHelper.writableDatabase, snapshot)
                    if (proof != null) {
                        proof.validate(context, snapshot)
                        zip.putNextEntry(ZipEntry("recovery/manifest.txt"))
                        zip.write(proof.manifest(context).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    BackupTasks.phase("压缩数据库")
                    addFile(zip, snapshot, DatabaseBackup.ARCHIVE_DATABASE, meter)
                    if (proof != null) snapshot.delete() // staging only; release space before attachments
                }
                // Only the selected appearance resource, never the entire private directory.
                if (iconFile != null && iconFile.isFile && iconFile.length() > 0) {
                    addFile(zip, iconFile, ICON_ENTRY, meter)
                }
                if (includeFiles) {
                    for (folder in ATTACHMENT_FOLDERS) {
                        val directory = File(context.filesDir, folder)
                        val files = if (folder in NESTED_ATTACHMENT_FOLDERS) {
                            directory.walkTopDown().asSequence()
                        } else {
                            directory.listFiles().orEmpty().asSequence()
                        }
                        for (file in files.filter { it.isFile }) {
                            currentCoroutineContext().ensureActive()
                            // A media result still being downloaded is incomplete and gets renamed when it finishes.
                            if (folder == FileFolders.MEDIA_CREATION &&
                                file.name.endsWith(MediaCreationFiles.PARTIAL_SUFFIX)
                            ) {
                                continue
                            }
                            val relative = file.relativeTo(directory).invariantSeparatorsPath
                            PendingRestore.resolveInside(directory, relative)
                            if (proof != null && file.length() >= 1024 * 1024) {
                                proof.stage = "检查附件空间"
                                checkRecoverySpace(context.noBackupFilesDir.usableSpace, file.length())
                                proof.stage = "打包附件"
                            }
                            addFile(zip, file, "$folder/$relative", meter)
                        }
                    }
                }
            }
            meter.report(force = true)
            proof?.stage = "压缩完成后核对临时文件"
            BackupWork.requireArchive(archive)
            archive
        } catch (e: Throwable) {
            archive.delete()
            throw e
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun stageRestore(archive: File, includeDatabase: Boolean, includeFiles: Boolean) =
        withContext(Dispatchers.IO) {
            restoreMutex.withLock {
                val restore = pendingRestore(context)
                val staging = restore.createStagingDirectory()
                try {
                    val payload = File(staging, "payload")
                    val stagedDatabase = File(payload, "database/${SQLiteConfiguration.DATABASE_NAME}")
                    val stagedWal = File(stagedDatabase.path + "-wal")
                    val stagedIcon = File(staging, "appearance-icon")
                    val seen = mutableSetOf<String>()
                    var restoredEntries = 0
                    ZipFile(archive).use { zip ->
                        for (entry in zip.entries()) {
                            currentCoroutineContext().ensureActive()
                            if (entry.isDirectory) continue
                            val target = when (entry.name) {
                                "settings.json" -> File(staging, "settings.json")
                                ICON_ENTRY -> stagedIcon
                                DatabaseBackup.ARCHIVE_DATABASE -> if (includeDatabase) stagedDatabase else null
                                DatabaseBackup.WAL -> if (includeDatabase) stagedWal else null
                                DatabaseBackup.SHM -> null // Rebuilt by SQLite; never restore shared-memory state.
                                else -> if (includeFiles && isAttachment(entry.name)) {
                                    PendingRestore.resolveInside(File(payload, "files"), entry.name)
                                } else {
                                    null
                                }
                            } ?: continue
                            require(seen.add(entry.name)) { "Duplicate backup entry: ${entry.name}" }
                            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs()) {
                                "Cannot create backup staging directory"
                            }
                            zip.getInputStream(entry).use { input ->
                                FileOutputStream(target).use { output ->
                                    input.copyTo(output)
                                    output.fd.sync()
                                }
                            }
                            restoredEntries++
                        }
                    }
                    require(restoredEntries > 0) { "No selected data found in the backup" }
                    require(!stagedWal.exists() || stagedDatabase.exists()) { "Backup WAL has no matching database" }
                    val settingsFile = File(staging, "settings.json")
                    require(!stagedIcon.exists() || settingsFile.exists()) { "Orphan appearance icon" }
                    val fields = if (settingsFile.exists()) json.parseToJsonElement(settingsFile.readText()).jsonObject else null
                    val newOnStart = (fields?.get(NEW_ON_START) as? JsonPrimitive)?.booleanOrNull
                    var lastChat: String? = null
                    if (stagedDatabase.exists()) {
                        DatabaseBackup.normalize(context, stagedDatabase)
                        // Reject unsupported schemas before publishing; run supported old migrations on the copy.
                        val room = AppDatabaseFactory.create(context, stagedDatabase.absolutePath)
                        try {
                            // 附件是绝对路径，换包名后指向原应用私有目录，这里改写到当前应用
                            BackupPaths.rewriteDatabase(room.openHelper.writableDatabase, context.filesDir)
                            // 换设备/换包名后 Keystore 密钥不同，清掉解不开的 SSH 凭据
                            SshCredentialSanitizer.dropUnreadable(room.openHelper.writableDatabase)
                            val candidate = validBackupChat((fields?.get(LAST_CHAT) as? JsonPrimitive)?.contentOrNull)
                            lastChat = if (candidate != null && room.conversationDao().existsById(candidate)) candidate else ""
                            DatabaseBackup.checkpoint(room.openHelper.writableDatabase)
                        } finally {
                            room.close()
                        }
                        DatabaseBackup.removeSidecars(stagedDatabase)
                    }

                    if (settingsFile.exists()) {
                        val migrated = SettingsJsonMigrator.migrate(settingsFile.readText())
                        val rewritten = BackupPaths.rewrite(migrated, context.filesDir)
                        var settings = json.decodeFromString<Settings>(rewritten)
                        val incoming = settings.displaySetting.floatingBubbleIcon
                        if (incoming is FloatingBubbleIcon.Image) {
                            val selected = if (stagedIcon.isFile && stagedIcon.length() > 0) {
                                val relative = "${FileFolders.BUBBLE_ICON}/${java.util.UUID.randomUUID()}.img"
                                val target = PendingRestore.resolveInside(File(payload, "files"), relative)
                                check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                                Files.move(stagedIcon.toPath(), target.toPath())
                                FloatingBubbleIcon.Image(Uri.fromFile(File(context.filesDir, relative)).toString())
                            } else {
                                val existing = settingsStore.awaitLoaded().displaySetting.floatingBubbleIcon
                                when {
                                    usableBubble(context, incoming) -> incoming
                                    existing !is FloatingBubbleIcon.Image || usableBubble(context, existing) -> existing
                                    else -> FloatingBubbleIcon.AppLogo
                                }
                            }
                            settings = settings.copy(displaySetting = settings.displaySetting.copy(floatingBubbleIcon = selected))
                        }
                        require(!settings.init) { "Backup contains uninitialized settings" }
                        // Persist the migrated value once, including generated IDs, for restart/retry consistency.
                        PendingRestore.writeDurably(
                            settingsFile,
                            json.encodeSettings(
                                settings = settings,
                                launchCount = json.launchCountOf(rewritten),
                                appLanguageTag = json.appLanguageTagOf(rewritten).orEmpty(),
                                newOnStart = newOnStart,
                                lastChat = lastChat,
                            )
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    restore.publish(staging)
                } finally {
                    staging.deleteRecursively()
                }
            }
        }

    private fun isAttachment(name: String): Boolean {
        val folder = name.substringBefore('/')
        if (folder !in ATTACHMENT_FOLDERS || '/' !in name) return false
        val relative = name.substringAfter('/')
        require(relative.isNotBlank()) { "Invalid backup attachment: $name" }
        require(folder in NESTED_ATTACHMENT_FOLDERS || '/' !in relative) { "Invalid backup attachment: $name" }
        return true
    }

    private class PackMeter {
        val buffer = ByteArray(65536)
        var bytes = 0L
        var files = 0
        private var last = 0L
        fun report(force: Boolean = false) {
            val now = System.nanoTime()
            if (force || last == 0L || now - last >= 200_000_000L) {
                last = now
                BackupTasks.phase("压缩中 · 已处理 ${bytes / 1048576} MiB · $files 个文件")
            }
        }
    }

    private fun addFile(zip: ZipOutputStream, file: File, name: String, meter: PackMeter) {
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { input ->
            val buffer = meter.buffer
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                check(read > 0)
                zip.write(buffer, 0, read)
                meter.bytes += read
                meter.report()
            }
        }
        meter.files++
        zip.closeEntry()
    }

    companion object {
        // 备份只收白名单里的这些目录。workspaces/（工作区文件）和 drafts/（流式草稿）都是运行时状态，
        // 换个进程/设备恢复出来没有意义，所以不列在这里，也就不会被打包
        private val ATTACHMENT_FOLDERS = listOf(
            FileFolders.UPLOAD,
            FileFolders.AVATARS,
            FileFolders.BACKGROUNDS,
            FileFolders.IMAGES,
            FileFolders.SKILLS,
            FileFolders.FONTS,
            FileFolders.MEDIA_CREATION,
        )

        /** Backed up with their subdirectories; the other folders only contain top-level files. */
        private val NESTED_ATTACHMENT_FOLDERS = setOf(FileFolders.SKILLS, FileFolders.MEDIA_CREATION)

        // 启动次数不在 Settings 里，备份文件里仍放在 settings.json 的这个字段，和旧备份保持一致
        private const val PREFS = "rikkahub.preferences"
        private const val NEW_ON_START = "create_new_conversation_on_start"
        private const val LAST_CHAT = "lastConversationId"
        private const val ICON_ENTRY = "appearance/bubble_icon"

        private fun bubbleFile(context: Context, icon: FloatingBubbleIcon): File? {
            if (icon !is FloatingBubbleIcon.Image) return null
            val uri = Uri.parse(icon.url)
            if (uri.scheme != "file" || !uri.authority.isNullOrEmpty()) return null
            val dir = File(context.filesDir, FileFolders.BUBBLE_ICON)
            val file = File(uri.path ?: return null)
            return file.takeIf { it.parentFile == dir && it.canonicalFile.parentFile == dir.canonicalFile &&
                dir.canonicalFile.parentFile == context.filesDir.canonicalFile }
        }

        private fun usableBubble(context: Context, icon: FloatingBubbleIcon): Boolean =
            bubbleFile(context, icon)?.let { it.isFile && it.length() > 0 } == true

        private const val LAUNCH_COUNT_KEY = "launchCount"
        // L3Hub 的语言选择存在 SharedPreferences 里，不随 Settings 走，备份时单独带上
        private const val APP_LANGUAGE_KEY = "appLanguageTag"

        private fun Json.encodeSettings(
            settings: Settings,
            launchCount: Int,
            appLanguageTag: String,
            newOnStart: Boolean?,
            lastChat: String?,
        ): String {
            val fields = (encodeToJsonElement(settings).jsonObject + (LAUNCH_COUNT_KEY to JsonPrimitive(launchCount)))
                .toMutableMap()
            if (appLanguageTag.isNotBlank()) {
                fields[APP_LANGUAGE_KEY] = JsonPrimitive(appLanguageTag)
            }
            newOnStart?.let { fields[NEW_ON_START] = JsonPrimitive(it) }
            lastChat?.let { fields[LAST_CHAT] = JsonPrimitive(it) }
            return encodeToString(JsonObject(fields))
        }

        // 更早的备份没有这个字段，按 0 恢复，和它还在 Settings 里时的默认值一致
        private fun Json.launchCountOf(settingsJson: String): Int =
            parseToJsonElement(settingsJson).jsonObject[LAUNCH_COUNT_KEY]?.jsonPrimitive?.intOrNull ?: 0

        private fun Json.appLanguageTagOf(settingsJson: String): String? =
            parseToJsonElement(settingsJson).jsonObject[APP_LANGUAGE_KEY]
                ?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        private fun pendingRestore(context: Context) = PendingRestore(
            root = File(context.noBackupFilesDir, "backup-restore"),
            databaseFile = context.getDatabasePath(SQLiteConfiguration.DATABASE_NAME),
            filesDir = context.filesDir,
        )

        /** Must finish before Koin, Room, SettingsStore or any background consumers are initialized. */
        suspend fun applyPendingRestore(context: Context, json: Json): Boolean = withContext(Dispatchers.IO) {
            pendingRestore(context).apply { settingsJson ->
                SettingsStore.restoreBeforeInitialization(
                    context = context,
                    settings = json.decodeFromString<Settings>(settingsJson),
                    launchCount = json.launchCountOf(settingsJson),
                )
                val fields = json.parseToJsonElement(settingsJson).jsonObject
                val startup = (fields[NEW_ON_START] as? JsonPrimitive)?.booleanOrNull
                val last = (fields[LAST_CHAT] as? JsonPrimitive)?.contentOrNull
                if (startup != null || last != null) {
                    val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    startup?.let { edit.putBoolean(NEW_ON_START, it) }
                    if (last != null) edit.putString(LAST_CHAT, validBackupChat(last))
                    check(edit.commit()) { "Cannot restore startup preferences" }
                }
                json.appLanguageTagOf(settingsJson)?.let { tag -> AppLanguage.setTag(context, tag) }
            }
        }
    }
}

internal fun validBackupChat(raw: String?): String? = raw?.takeIf { value ->
    value.length == 36 && runCatching { java.util.UUID.fromString(value).toString() == value }.getOrDefault(false)
}
