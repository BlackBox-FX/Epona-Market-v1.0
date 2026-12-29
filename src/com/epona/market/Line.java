package com.epona.market;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The connection to the game server: messages over UDP that arrive in order and are sent again until they are confirmed. */
final class Line {
    static final int PING = 129, PONG = 130, CONNECT = 131, ANSWER = 132, ESTABLISHED = 133, ACK = 134, DISCONNECT = 135;
    static final int ORDERED = 67, SEQUENCED = 35, UNORDERED = 34, NUMBERS = 1024, WINDOW = 64, HEAD = 5, MOST = 1408;
    static final String APP = "Chat";

    static final class Sent { byte[] packet; int number, times; double when; }
    static final class Piece { byte[] data; int bits; boolean part; }
    static final class Whole { byte[] data; boolean[] have; int missing; }
    /** What arrives on one channel. */
    static final class In { int next; final boolean[] early = new boolean[WINDOW]; final Piece[] held = new Piece[WINDOW]; }

    private final long start = System.nanoTime(), id = new SecureRandom().nextLong();
    private DatagramSocket socket;
    private InetAddress host;
    private int port;
    private final byte[] buffer = new byte[65536];
    final ArrayDeque<Bits> arrived = new ArrayDeque<>();
    boolean open;
    String ended;

    // ---- sending: only the one ordered channel
    private int first, next;
    private final Sent[] stored = new Sent[WINDOW];
    private final boolean[] confirmed = new boolean[NUMBERS];
    private final ArrayDeque<Bits> queued = new ArrayDeque<>();
    private final Map<Integer, In> channels = new HashMap<>();
    private final Map<Integer, Whole> wholes = new HashMap<>();
    private final List<int[]> acks = new ArrayList<>();
    private double pinged, limit, trip = -1;
    private int ping;

    double now() { return (System.nanoTime() - start) / 1e9; }
    static int from(int number, int expected) { return (number - expected + NUMBERS + NUMBERS / 2) % NUMBERS - NUMBERS / 2; }
    double again() { return 0.025 + (trip <= 0 ? 0.1 : trip) * 2.1; }

    static byte[] packet(int kind, int number, Bits m) {
        byte[] body = m.done(), all = new byte[HEAD + body.length];
        all[0] = (byte) kind; all[1] = (byte) (number << 1); all[2] = (byte) (number >> 7); all[3] = (byte) m.length; all[4] = (byte) (m.length >> 8);
        System.arraycopy(body, 0, all, HEAD, body.length);
        return all;
    }
    private void put(byte[] packet) {
        try { socket.send(new DatagramPacket(packet, packet.length, host, port)); } catch (IOException e) { /* sent again later */ }
    }

    void connect(String name, int port) throws IOException {
        host = InetAddress.getByName(name); this.port = port;
        socket = new DatagramSocket();
        socket.setReceiveBufferSize(1 << 20);
        for (int i = 0; i < 5 && !open && ended == null; i++) {
            put(packet(CONNECT, 0, new Bits().text(APP).bits(id, 64).real((float) now())));
            for (double end = now() + 3; now() < end && !open && ended == null; ) pump(100);
        }
        if (!open) throw new IOException(ended == null || ended.isEmpty() ? "The game server does not answer" : ended);
    }

    void close() {
        if (socket == null) return;
        if (open) put(packet(DISCONNECT, 0, new Bits().text("bye")));
        open = false;
        socket.close();
    }

    void send(Bits m) throws IOException {
        if (!open) throw new IOException(ended == null ? "Not connected" : ended);
        if (HEAD + Bits.bytes(m.length) > MOST) throw new IOException("The message is too long");
        queued.add(m);
        sendQueued();
    }
    private void sendQueued() {
        double now = now();
        for (Sent s : stored) if (s != null && now - s.when > again()) { s.when = now; s.times++; put(s.packet); }
        while (!queued.isEmpty() && (next + NUMBERS - first) % NUMBERS < WINDOW) {
            Sent s = new Sent(); s.number = next; s.when = now; s.times = 1; s.packet = packet(ORDERED, next, queued.poll());
            stored[next % WINDOW] = s; next = (next + 1) % NUMBERS;
            put(s.packet);
        }
    }
    private void confirm(int number) {
        number %= NUMBERS;
        int place = from(number, first);
        if (place < 0 || from(number, next) >= 0) return;
        confirmed[number] = true;
        while (confirmed[first] && first != next) { confirmed[first] = false; stored[first % WINDOW] = null; first = (first + 1) % NUMBERS; }
    }

    // ---- receiving
    /** Waits up to that many milliseconds for something, and looks after the connection. */
    void pump(int wait) throws IOException {
        try {
            socket.setSoTimeout(Math.max(1, wait));
            for (int i = 0; i < 500; i++) {
                DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                socket.receive(p);
                if (p.getPort() == port && p.getAddress().equals(host)) read(p.getLength());
                socket.setSoTimeout(1);
            }
        } catch (SocketTimeoutException e) { /* nothing more */ }
        if (open) {
            sendQueued();
            double now = now();
            if (now - pinged > 4) ping();
            if (now > limit) { open = false; ended = "The connection was lost"; }
        }
        for (int from = 0; from < acks.size(); from += 400) {
            Bits m = new Bits();
            for (int[] a : acks.subList(from, Math.min(acks.size(), from + 400))) m.bits(a[0], 8).bits(a[1], 16);
            put(packet(ACK, 0, m));
        }
        acks.clear();
    }
    private void ping() { ping = ping + 1 & 0xff; pinged = now(); put(packet(PING, 0, new Bits().bits(ping, 8))); }

    private void read(int size) {
        for (int p = 0; size - p >= HEAD; ) {
            int kind = buffer[p] & 0xff, low = buffer[p + 1] & 0xff, number = low >> 1 | (buffer[p + 2] & 0xff) << 7;
            int bits = buffer[p + 3] & 0xff | (buffer[p + 4] & 0xff) << 8, bytes = Bits.bytes(bits);
            p += HEAD;
            if (size - p < bytes) return;
            byte[] body = new byte[bytes];
            System.arraycopy(buffer, p, body, 0, bytes);
            p += bytes;
            if (kind >= 128) library(kind, new Bits(body, bits));
            else if (open && kind > 0) {
                Piece m = new Piece(); m.data = body; m.bits = bits; m.part = (low & 1) == 1;
                take(kind, number, m);
            }
        }
    }
    private void library(int kind, Bits m) {
        if (kind == DISCONNECT) { open = false; ended = m.text(); }
        else if (kind == ANSWER) {
            if (!open) {
                if (!APP.equals(m.text())) return;
                open = true; limit = now() + 50;
                ping();
            }
            put(packet(ESTABLISHED, 0, new Bits().real((float) now())));
        } else if (!open) return;
        else if (kind == ACK) while (m.left() >= 24) { int channel = m.oneByte(), number = (int) m.bits(16); if (channel == ORDERED) confirm(number); }
        else if (kind == PING) put(packet(PONG, 0, new Bits().bits(m.oneByte(), 8).real((float) now())));
        else if (kind == PONG && m.oneByte() == ping) {
            double t = now() - pinged;
            limit = now() + 25;
            trip = trip < 0 ? t : trip * 0.7 + t * 0.3;
        }
    }
    private void take(int kind, int number, Piece m) {
        if (kind < UNORDERED) { release(m); return; }
        acks.add(new int[]{kind, number});
        In c = channels.get(kind);
        if (c == null) channels.put(kind, c = new In());
        int place = from(number, c.next);
        if (place < 0 || place >= WINDOW) return;
        if (kind >= SEQUENCED && kind < ORDERED) { c.next = (number + 1) % NUMBERS; release(m); return; }
        int slot = number % WINDOW;
        if (c.early[slot]) return;
        c.early[slot] = true;
        if (kind == UNORDERED) release(m); else c.held[slot] = m;
        for (; c.early[slot = c.next % WINDOW]; c.next = (c.next + 1) % NUMBERS) {
            c.early[slot] = false;
            if (c.held[slot] != null) { release(c.held[slot]); c.held[slot] = null; }
        }
    }
    /** A message is complete, or one part of a long one. */
    private void release(Piece m) {
        Bits b = new Bits(m.data, m.data.length * 8);
        if (!m.part) { b.length = m.bits; arrived.add(b); return; }
        int group = b.count(), bits = b.count(), size = b.count(), number = b.count(), bytes = Bits.bytes(bits);
        if (group <= 0 || bits <= 0 || size <= 0 || bytes > 1 << 25 || number < 0 || number >= (bytes + size - 1) / size) return;
        Whole w = wholes.get(group);
        if (w == null) { w = new Whole(); w.data = new byte[bytes]; w.missing = (bytes + size - 1) / size; w.have = new boolean[w.missing]; wholes.put(group, w); }
        if (number >= w.have.length || w.have[number]) return;
        int from = b.at >> 3;
        System.arraycopy(m.data, from, w.data, number * size, Math.min(m.data.length - from, w.data.length - number * size));
        w.have[number] = true;
        if (--w.missing == 0) { wholes.remove(group); arrived.add(new Bits(w.data, bits)); }
    }
}
