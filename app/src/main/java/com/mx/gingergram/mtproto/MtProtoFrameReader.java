package com.mx.gingergram.mtproto;

import java.io.IOException;

/** Incremental abridged reader; accepts arbitrary TCP chunk boundaries. */
public final class MtProtoFrameReader {
    public interface Listener { void onFrame(byte[] payload); }
    private final Listener listener;
    private boolean expectMagic;
    private byte[] buffer = new byte[65540];
    private int size;

    public MtProtoFrameReader(Listener listener) { this(listener, false); }

    public MtProtoFrameReader(Listener listener, boolean expectMagic) { this.listener = listener; this.expectMagic = expectMagic; }

    public void feed(byte[] data, int offset, int length) throws IOException {
        if (data == null || offset < 0 || length < 0 || offset > data.length - length) throw new IOException("Invalid frame input");
        ensure(length); System.arraycopy(data, offset, buffer, size, length); size += length;
        while (true) {
            if (expectMagic) {
                if (size < 1) return;
                if ((buffer[0] & 255) != 0xef) throw new IOException("Invalid abridged marker");
                System.arraycopy(buffer, 1, buffer, 0, --size);
                expectMagic = false;
            }
            if (size < 1) return;
            int words; int header;
            if ((buffer[0] & 255) != 0x7f) { words = buffer[0] & 255; header = 1; }
            else { if (size < 4) return; words = (buffer[1] & 255) | ((buffer[2] & 255) << 8) | ((buffer[3] & 255) << 16); header = 4; }
            int payloadLength = words * 4;
            if (words == 0) throw new IOException("Empty abridged frame");
            if (size < header + payloadLength) return;
            byte[] payload = new byte[payloadLength];
            System.arraycopy(buffer, header, payload, 0, payloadLength);
            int consumed = header + payloadLength;
            System.arraycopy(buffer, consumed, buffer, 0, size - consumed); size -= consumed;
            listener.onFrame(payload);
        }
    }

    private void ensure(int additional) {
        int needed = size + additional;
        if (needed <= buffer.length) return;
        byte[] next = new byte[Math.max(needed, buffer.length << 1)];
        System.arraycopy(buffer, 0, next, 0, size); buffer = next;
    }
}
