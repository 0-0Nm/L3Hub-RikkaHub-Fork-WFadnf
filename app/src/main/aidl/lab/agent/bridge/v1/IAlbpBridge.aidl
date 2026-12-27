package lab.agent.bridge.v1;
// ALBP/1 draft1. Frozen method order. UTF-8 JSON, no FD or Parcelable.
interface IAlbpBridge {
    byte[] exchange(in byte[] request);
}
