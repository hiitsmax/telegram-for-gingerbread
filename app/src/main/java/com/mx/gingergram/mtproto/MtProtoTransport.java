package com.mx.gingergram.mtproto;

/** Minimal MTProto abridged framing. Payload sizes must be divisible by 4. */
public final class MtProtoTransport {
    private MtProtoTransport() { }

    public static byte[] frame(byte[] payload, boolean includeMagic) {
        if (payload == null) throw new IllegalArgumentException("payload");
        if ((payload.length & 3) != 0) throw new IllegalArgumentException("MTProto payload alignment");
        int words = payload.length / 4;
        if (words >= 0x7f0000) throw new IllegalArgumentException("MTProto payload too large");
        int prefix = includeMagic ? 1 : 0;
        byte[] result = new byte[prefix + (words < 0x7f ? 1 : 4) + payload.length];
        if (includeMagic) result[0] = (byte) 0xef;
        int offset = prefix;
        if (words < 0x7f) {
            result[offset] = (byte) words;
            System.arraycopy(payload, 0, result, offset + 1, payload.length);
        } else {
            result[offset] = 0x7f;
            result[offset + 1] = (byte) words;
            result[offset + 2] = (byte) (words >>> 8);
            result[offset + 3] = (byte) (words >>> 16);
            System.arraycopy(payload, 0, result, offset + 4, payload.length);
        }
        return result;
    }

}
