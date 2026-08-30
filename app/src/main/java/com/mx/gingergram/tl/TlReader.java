package com.mx.gingergram.tl;

import java.io.IOException;
import java.nio.charset.Charset;

public final class TlReader {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final byte[] data;
    private final int limit;
    private int offset;

    public TlReader(byte[] data) { this(data, 0, data == null ? -1 : data.length); }

    public TlReader(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0 || offset > data.length || length > data.length - offset)
            throw new IllegalArgumentException("range");
        this.data = data;
        this.offset = offset;
        this.limit = offset + length;
    }

    public int position() { return offset; }
    public int remaining() { return limit - offset; }

    public int getInt() throws IOException {
        require(4);
        int value = (data[offset] & 255) | ((data[offset + 1] & 255) << 8)
                | ((data[offset + 2] & 255) << 16) | (data[offset + 3] << 24);
        offset += 4;
        return value;
    }

    public long getLong() throws IOException {
        return (getInt() & 0xffffffffL) | ((long) getInt() << 32);
    }

    public byte[] getBytes() throws IOException {
        return getBytes(0xffffff);
    }

    public byte[] getBytes(int maxLength) throws IOException {
        if (maxLength < 0) throw new IllegalArgumentException("maxLength");
        int length = getBytesLength();
        if (length > maxLength) throw new IOException("TL bytes limit");
        require(length);
        byte[] value = new byte[length];
        System.arraycopy(data, offset, value, 0, length);
        finishBytes(length);
        return value;
    }

    public String getString() throws IOException { return getStringPrefix(Integer.MAX_VALUE); }

    public String getStringPrefix(int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes");
        int length = getBytesLength();
        require(length);
        String value = new String(data, offset, Math.min(length, maxBytes), UTF8);
        finishBytes(length);
        return value;
    }

    public void skipBytes() throws IOException {
        int length = getBytesLength();
        require(length);
        finishBytes(length);
    }

    public byte[] getRaw(int length) throws IOException {
        require(length);
        byte[] value = new byte[length];
        System.arraycopy(data, offset, value, 0, length);
        offset += length;
        return value;
    }

    public byte[] getInt128() throws IOException { return getRaw(16); }
    public byte[] getInt256() throws IOException { return getRaw(32); }

    public int getVectorCount() throws IOException {
        if (getInt() != 0x1cb5c415) throw new IOException("TL vector constructor");
        int count = getInt();
        if (count < 0) throw new IOException("TL vector count");
        return count;
    }

    private int getBytesLength() throws IOException {
        int marker = getUnsignedByte();
        if (marker < 254) return marker;
        if (marker == 255) throw new IOException("TL invalid bytes marker");
        return getUnsignedByte() | (getUnsignedByte() << 8) | (getUnsignedByte() << 16);
    }

    private void finishBytes(int length) throws IOException {
        offset += length;
        while ((offset & 3) != 0) { require(1); offset++; }
    }

    private int getUnsignedByte() throws IOException { require(1); return data[offset++] & 255; }

    private void require(int count) throws IOException {
        if (count < 0 || offset > limit - count) throw new IOException("TL truncated");
    }
}
