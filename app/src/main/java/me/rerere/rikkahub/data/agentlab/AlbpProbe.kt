package me.rerere.rikkahub.data.agentlab

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.UserHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import lab.agent.bridge.v1.IAlbpBridge
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// Only explicit hold keeps the worker and both bindings after discovery.
internal object AlbpProbe {
    private const val PIN = "3b2864442355767f3d1e99ee5bbfd7289ddc798b5660e92430ec2d22fa52c29c"
    private const val LAB = AlbpClient.LAB_APPLICATION_ID
    private val worker = Executors.newSingleThreadExecutor()
    private val occupied = AtomicBoolean()

    enum class Status(val label: String) {
        ABSENT("未安装 AgentLab"),
        UNAVAILABLE("未提供可绑定的 ALBP 服务"),
        MISMATCH("身份不匹配，请核对安装来源和签名"),
        INCOMPATIBLE("协议不兼容或响应无效，需 ALBP/1 · 1-draft2"),
        RECORD("已有配对记录或未决状态，请使用配对 / 签名身份核对"),
        CANDIDATE("初始 hello 通过。检查不建立配对或授权，未验证反向握手"),
        DENIED("对端拒绝检查，未验证信任"),
        LOST("连接中断，检查结果未知"),
        TIMEOUT("检查超时，结果未知"),
        BUSY("检查尚未返回，请稍后重试"),
    }

    internal fun matches(pkg: String, owners: List<String>?, signers: List<String>?) =
        pkg == LAB && owners == listOf(LAB) && signers == listOf(PIN)

    internal fun acceptsUid(caller: Int, installed: Int, own: Int) =
        caller >= 0 && caller == installed && caller != own

    internal fun trustedCaller(context: Context, caller: Int): Boolean =
        Build.VERSION.SDK_INT >= 28 && inspect(context, null, caller) == null

    @Suppress("DEPRECATION")
    private fun inspect(context: Context, component: ComponentName?, caller: Int? = null): Status? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val pkg = try {
            pm.getPackageInfo(LAB, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            return Status.ABSENT
        }
        val app = pkg.applicationInfo ?: return Status.MISMATCH
        if (caller != null && !acceptsUid(caller, app.uid, android.os.Process.myUid())) return Status.MISMATCH
        val current = if (Build.VERSION.SDK_INT >= 28) pkg.signingInfo?.apkContentsSigners else pkg.signatures
        val hashes = current?.map { signer ->
            MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        if (pkg.sharedUserId != null || app.packageName != LAB ||
            UserHandle.getUserHandleForUid(app.uid) != android.os.Process.myUserHandle() ||
            !matches(pkg.packageName, pm.getPackagesForUid(app.uid)?.toList(), hashes)
        ) return Status.MISMATCH
        if (component == null) return if (caller != null && app.enabled) null else Status.MISMATCH
        val info = pm.resolveService(Intent().setComponent(component), 0)?.serviceInfo ?: return Status.UNAVAILABLE
        val serviceApp = info.applicationInfo ?: return Status.MISMATCH
        if (info.packageName != LAB || info.name != AlbpClient.LAB_SERVICE || serviceApp.packageName != LAB ||
            serviceApp.uid != app.uid || info.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0
        ) return Status.MISMATCH
        return if (app.enabled && serviceApp.enabled && info.enabled && info.exported) null else Status.UNAVAILABLE
    }

    internal fun hello(instance: String, exchange: (ByteArray) -> ByteArray?): Status {
        val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val request = buildJsonObject {
            put("protocol_version", "ALBP/1")
            put("profile", AlbpSchema.PROFILE)
            put("rpc_id", UUID.randomUUID().toString())
            put("method", "bridge.hello")
            put("source", "STUDIO")
            put("source_instance_id", instance)
            put("params", buildJsonObject {
                put("challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(challenge))
            })
        }
        val bytes = exchange(AlbpWire.encodeRequest(request)) ?: return Status.LOST
        val reply = try {
            AlbpWire.response(request, bytes)
        } catch (_: IllegalArgumentException) {
            return Status.INCOMPATIBLE
        }
        if ("error" in reply) return when (reply.obj("error").text("code")) {
            "UNSUPPORTED_VERSION", "UNSUPPORTED_PROFILE", "UNKNOWN_METHOD", "UNSUPPORTED_CAPABILITY" -> Status.INCOMPATIBLE
            "CALLER_UNTRUSTED", "INSTANCE_CHANGED", "PROOF_INVALID" -> Status.MISMATCH
            "BUSY", "TEMPORARILY_UNAVAILABLE" -> Status.BUSY
            else -> Status.DENIED
        }
        // A proof without a pinned transcript cannot establish trust. Contract 02 requires
        // a real pairing tuple for bridge.capabilities, including E1 method discovery.
        val result = reply.obj("result")
        return if ("proof" in result || result.text("instance_id") == instance) Status.MISMATCH else Status.CANDIDATE
    }

    suspend fun check(context: Context): Status = withContext(Dispatchers.Main.immediate) {
        try {
            withTimeoutOrNull(5000L) { connect(context.applicationContext) } ?: Status.TIMEOUT
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            Status.DENIED
        } catch (_: Exception) {
            Status.LOST
        }
    }

    suspend fun hold(app: Context, attempt: ReadOwner.Attempt) = withContext(Dispatchers.Main.immediate) {
        check(Build.VERSION.SDK_INT >= 28 && app.packageName == AlbpClient.STUDIO_APPLICATION_ID &&
            android.app.Application.getProcessName() == app.packageName && attempt.open())
        connect(app, discovery = E2Probe(app, attempt))
    }

    suspend fun capabilities(app: Context): FirstPair.View = withContext(Dispatchers.Main.immediate) {
        val context = app.applicationContext
        val failed = FirstPair.View("未确认已有配对、E2.1 双向证明或能力响应；业务关闭，未授权")
        if (Build.VERSION.SDK_INT < 28 || context.packageName != AlbpClient.STUDIO_APPLICATION_ID ||
            android.app.Application.getProcessName() != context.packageName) return@withContext failed
        val probe = E2Probe(context)
        try {
            val status = withTimeoutOrNull(75000L) { connect(context, discovery = probe) } ?: Status.TIMEOUT
            if (status == Status.CANDIDATE) probe.summary?.let { FirstPair.View(it) } ?: failed
            else FirstPair.View("${status.label}；未建立在线权限")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failed }
    }

    suspend fun pair(app: Context, approval: String?, pairedOnly: Boolean = false) =
        probePair(app, approval, pairedOnly)

    private suspend fun probePair(app: Context, approval: String?, pairedOnly: Boolean): FirstPair.View = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 28 || app.packageName != AlbpClient.STUDIO_APPLICATION_ID) {
            return@withContext FirstPair.View("需要正式版 Studio 和 Android 9 或更高版本")
        }
        val step = FirstPair(app, approval, pairedOnly)
        val status = try {
            withTimeoutOrNull(5000L) { connect(app, step) } ?: Status.TIMEOUT
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Status.LOST
        }
        if (status == Status.CANDIDATE) step.view else FirstPair.View("${status.label}。配对未核实，请重新核对状态")
    }

    private suspend fun connect(app: Context, step: FirstPair? = null, discovery: E2Probe? = null): Status {
        if (occupied.get()) return Status.BUSY
        val target = ComponentName(LAB, AlbpClient.LAB_SERVICE)
        withContext(Dispatchers.IO) { inspect(app, target) }?.let { return it }
        val result = CompletableDeferred<Status>()
        val started = AtomicBoolean()
        val installed = withContext(Dispatchers.IO) {
            app.packageManager.getPackageInfo(LAB, 0).lastUpdateTime
        }
        var lease: OnlineCheck? = null
        fun lost(status: Status) {
            discovery?.hold?.stop()
            lease?.close()
            result.complete(status)
        }
        discovery?.lost = { lost(Status.LOST) }
        val connection = object : ServiceConnection {
            override fun onNullBinding(name: ComponentName) { lost(Status.UNAVAILABLE) }
            override fun onBindingDied(name: ComponentName) { lost(Status.LOST) }
            override fun onServiceDisconnected(name: ComponentName) { lost(Status.LOST) }
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (!result.isActive) return
                if (!started.compareAndSet(false, true)) return lost(Status.LOST)
                if (name != target) {
                    result.complete(Status.MISMATCH)
                    return
                }
                // A synchronous Binder call cannot be forcibly interrupted. Bound outstanding
                // calls to one; cancellation unbinds independently and discards late replies.
                if (!occupied.compareAndSet(false, true)) {
                    result.complete(Status.BUSY)
                    return
                }
                fun live() = result.isActive && binder.isBinderAlive && inspect(app, target) == null &&
                    installed == app.packageManager.getPackageInfo(LAB, 0).lastUpdateTime &&
                    binder.isBinderAlive && result.isActive
                val online = OnlineCheck { live() }
                lease = online
                worker.execute {
                    try {
                        val status = inspect(app, target) ?: when {
                            !result.isActive || !binder.isBinderAlive -> Status.LOST
                            binder.interfaceDescriptor != AlbpClient.DESCRIPTOR -> Status.INCOMPATIBLE
                            !result.isActive -> Status.LOST
                            else -> {
                                val send: (ByteArray) -> ByteArray? = { bytes ->
                                    if (live())
                                        IAlbpBridge.Stub.asInterface(binder).exchange(bytes)?.takeIf {
                                            live()
                                        } else null
                                }
                                if (discovery != null) {
                                    discovery.run(binder, online, send) { lost(Status.TIMEOUT) }
                                    Status.CANDIDATE
                                } else if (step == null) {
                                    val local = try {
                                        FirstPair(app, null).initialInstance()
                                    } catch (_: AlbpFault) {
                                        result.complete(Status.RECORD)
                                        return@execute
                                    }
                                    hello(local, send)
                                } else {
                                    step.run(send, online)
                                    Status.CANDIDATE
                                }
                            }
                        }
                        result.complete(if (binder.isBinderAlive) status else Status.LOST)
                    } catch (_: SecurityException) {
                        result.complete(Status.DENIED)
                    } catch (_: Exception) {
                        result.complete(Status.LOST)
                    } finally {
                        online.close()
                        occupied.set(false)
                    }
                }
            }
        }
        try {
            if (discovery != null && !discovery.bind()) return Status.UNAVAILABLE
            if (discovery?.hold?.open() == false) return Status.LOST
            if (!app.bindService(Intent().setComponent(target), connection, Context.BIND_AUTO_CREATE)) return Status.UNAVAILABLE
            return result.await()
        } finally {
            lease?.close()
            result.cancel()
            discovery?.unbind()
            // Android may retain the dispatcher even for a failed bind.
            try { app.unbindService(connection) } catch (_: IllegalArgumentException) { /* not registered */ }
        }
    }
}
