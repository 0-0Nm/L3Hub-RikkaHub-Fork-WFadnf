package me.rerere.rikkahub.data.agentlab;
// Private Studio IPC only. No change to IAlbpBridge.
interface IE2Gate {
    byte[] step(IBinder owner, IBinder peer, String phase, in byte[] payload);
}
