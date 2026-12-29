package com.epona.market;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Numbers and texts packed bit by bit, lowest bit first, as the game server reads and writes them. */
final class Bits {
    byte[] data;
    int length, at;

    Bits() { data = new byte[256]; }

    Bits(byte[] data, int length) { this.data = data; this.length = length; }

    static int bytes(int bits) { return (bits + 7) >> 3; }

    // ---- writing
    Bits bits(long v, int count) {
        if (bytes(length + count) > data.length) data = Arrays.copyOf(data, Math.max(data.length * 2, bytes(length + count)));
        for (int i = 0; i < count; i++, length++) if ((v >> i & 1) != 0) data[length >> 3] |= 1 << (length & 7);
        return this;
    }
    Bits raw(byte[] b) { for (byte x : b) bits(x, 8); return this; }
    Bits real(float v) { return bits(Float.floatToIntBits(v), 32); }
    /** 7 bits a byte, the highest one says that more follow. */
    Bits count(int v) { while ((v & ~0x7f) != 0) { bits(v & 0x7f | 0x80, 8); v >>>= 7; } return bits(v, 8); }
    Bits whole(int v) { return count(v << 1 ^ v >> 31); }
    Bits text(String s) { byte[] b = s.getBytes(StandardCharsets.UTF_8); return count(b.length).raw(b); }
    byte[] done() { return Arrays.copyOf(data, bytes(length)); }

    // ---- reading
    int left() { return length - at; }
    long bits(int count) {
        if (count > left()) throw new IllegalStateException("the message ended too early");
        long v = 0;
        for (int i = 0; i < count; i++, at++) v |= (long) (data[at >> 3] >> (at & 7) & 1) << i;
        return v;
    }
    int oneByte() { return (int) bits(8); }
    float real() { return Float.intBitsToFloat((int) bits(32)); }
    int count() {
        int v = 0;
        for (int shift = 0; left() >= 8; shift += 7) { int b = oneByte(); v |= (b & 0x7f) << shift; if (b < 0x80) break; }
        return v;
    }
    int whole() { int n = count(); return n >>> 1 ^ -(n & 1); }
    int[] wholes(int n) { int[] a = new int[n]; for (int i = 0; i < n; i++) a[i] = whole(); return a; }
    String text() {
        int n = count();
        if (n <= 0) return "";
        if (n > left() >> 3) { at = length; return ""; }
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) oneByte();
        return new String(b, StandardCharsets.UTF_8);
    }
}
