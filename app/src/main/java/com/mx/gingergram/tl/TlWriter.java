package com.mx.gingergram.tl;

import java.nio.charset.Charset;

public final class TlWriter {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private byte[] data;
    private int size;

    public TlWriter() { this(64); }

    public TlWriter(int capacity) { data = new byte[Math.max(1, capacity)]; }

    public int size() { return size; }

    public byte[] bytes() {
        byte[] result = new byte[size];
        System.arraycopy(data, 0, result, 0, size);
        return result;
    }

    public TlWriter putInt(int value) {
        ensure(4);
        data[size++] = (byte) value;
        data[size++] = (byte) (value >>> 8);
        data[size++] = (byte) (value >>> 16);
        data[size++] = (byte) (value >>> 24);
        return this;
    }

    public TlWriter putLong(long value) {
        putInt((int) value);
        putInt((int) (value >>> 32));
        return this;
    }

    public TlWriter putInt128(byte[] value) {
        if (value == null || value.length != 16) throw new IllegalArgumentException("int128");
        putRaw(value);
        return this;
    }

    public TlWriter putInt256(byte[] value) {
        if (value == null || value.length != 32) throw new IllegalArgumentException("int256");
        putRaw(value);
        return this;
    }

    public TlWriter putBytes(byte[] value) {
        if (value == null) throw new IllegalArgumentException("bytes");
        int length = value.length;
        if (length > 0xffffff) throw new IllegalArgumentException("bytes too large");
        if (length < 254) {
            ensure(1);
            data[size++] = (byte) length;
        } else {
            ensure(4);
            data[size++] = (byte) 254;
            data[size++] = (byte) length;
            data[size++] = (byte) (length >>> 8);
            data[size++] = (byte) (length >>> 16);
        }
        putRaw(value);
        pad4();
        return this;
    }

    public TlWriter putString(String value) {
        return putBytes(value.getBytes(UTF8));
    }

    public TlWriter putVectorCount(int count) {
        if (count < 0) throw new IllegalArgumentException("vector count");
        return putInt(0x1cb5c415).putInt(count);
    }

    public TlWriter putRaw(byte[] value) {
        ensure(value.length);
        System.arraycopy(value, 0, data, size, value.length);
        size += value.length;
        return this;
    }

    private void pad4() {
        while ((size & 3) != 0) { ensure(1); data[size++] = 0; }
    }

    private void ensure(int count) {
        int needed = size + count;
        if (needed <= data.length) return;
        int next = data.length << 1;
        while (next < needed) next <<= 1;
        byte[] copy = new byte[next];
        System.arraycopy(data, 0, copy, 0, size);
        data = copy;
    }
}
