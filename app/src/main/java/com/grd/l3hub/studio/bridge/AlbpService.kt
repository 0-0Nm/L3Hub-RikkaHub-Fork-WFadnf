package com.grd.l3hub.studio.bridge

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.os.*
import lab.agent.bridge.v1.IAlbpBridge
import kotlinx.coroutines.*
import me.rerere.rikkahub.data.agentlab.*

class AlbpService : Service() {
    private companion object {
        val hello = InitialHello()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private var nextProbe = 0L

        @Synchronized
        fun schedule(app: Application) {
            val now = SystemClock.elapsedRealtime()
            if (now < nextProbe) return
            nextProbe = now + 120_000L // Bound reciprocal probes; no cached trust.
            scope.launch { AlbpProbe.pair(app, null, pairedOnly = true) }
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        if (Build.VERSION.SDK_INT < 28 || packageName != AlbpClient.STUDIO_APPLICATION_ID ||
            Application.getProcessName() != "$packageName:albp" ||
            intent.component != ComponentName(packageName, "$packageName.bridge.AlbpService")
        ) return null
        return endpoint
    }

    override fun onUnbind(intent: Intent?): Boolean {
        E2Gate.reverseLost()
        return false
    }

    override fun onDestroy() {
        E2Gate.reverseLost()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelfResult(startId)
        return START_NOT_STICKY
    }

    private val endpoint = object : IAlbpBridge.Stub() {
        private fun authenticate() {
            val caller = Binder.getCallingUid()
            val trusted = try {
                AlbpProbe.trustedCaller(this@AlbpService, caller)
            } catch (_: Exception) {
                false
            }
            if (!trusted) throw SecurityException("CALLER_UNTRUSTED")
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            authenticate()
            if (code != IBinder.INTERFACE_TRANSACTION && code != IBinder.FIRST_CALL_TRANSACTION) return false
            if (flags and IBinder.FLAG_ONEWAY != 0 || data.hasFileDescriptors() || data.dataSize() > 65536 + 1024) {
                throw SecurityException("Invalid frame")
            }
            if (code == IBinder.FIRST_CALL_TRANSACTION) {
                // Check byte[] framing even on older Stubs without enforceNoDataAvail.
                val start = data.dataPosition()
                data.enforceInterface(AlbpClient.DESCRIPTOR)
                if (data.dataAvail() < 4) throw SecurityException("Invalid frame")
                val length = data.readInt()
                if (length !in 0..65536 || data.dataAvail() != ((length + 3) and -4)) {
                    throw SecurityException("Invalid length")
                }
                data.setDataPosition(start)
            }
            return super.onTransact(code, data, reply, flags)
        }

        override fun exchange(request: ByteArray?): ByteArray {
            authenticate()
            val token = Binder.clearCallingIdentity()
            return try {
                E2Gate.receive(application, request ?: byteArrayOf())?.let { return it }
                hello.reply(request ?: byteArrayOf(), SystemClock.elapsedRealtime(), paired = { q ->
                    FirstPair(application, null).incoming(q).also { body ->
                        if ("state" in body && body.text("state") == "REVOKED") E2Gate.clear()
                        if ("proof" in body) schedule(application)
                    }
                }) {
                    FirstPair(application, null).initialInstance()
                }
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }
}
