package com.grd.l3hub.studio.bridge

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.os.*
import lab.agent.bridge.v1.IAlbpBridge
import me.rerere.rikkahub.data.agentlab.*

class AlbpService : Service() {
    private companion object {
        val hello = InitialHello()
    }

    override fun onBind(intent: Intent): IBinder? {
        if (Build.VERSION.SDK_INT < 28 || packageName != AlbpClient.STUDIO_APPLICATION_ID ||
            Application.getProcessName() != "$packageName:albp" ||
            intent.component != ComponentName(packageName, "$packageName.bridge.AlbpService")
        ) return null
        return endpoint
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
                hello.reply(request ?: byteArrayOf(), SystemClock.elapsedRealtime()) {
                    AlbpInstallation.instance(this@AlbpService)
                }
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }
}
