package com.epona.market;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** One visit to the game: signs in, enters with a character and uses the auction house. Tells the page everything as JSON. */
final class Game extends Thread {
    interface Page { void say(String json); }
    interface Job { void run() throws IOException; }
    /** What the server refuses, in its own words. */
    static final class Refused extends IOException { Refused(String why) { super(why); } }

    static final int WORLD = 13;
    static final String SITE = "https://production.ch.decagames.com/patchserver/", VERSION = "6.17.0";
    static final int CHECK = 0, LOGIN = 10001, CHARACTERS = 12001, ZONED = 12017, BUSY = 12020, START = 13001, TWEAK = 13020, IN_ZONE = 13033, NEW_ZONE = 13005,
        BAG = 15003, CURRENCY = 15021, AUCTION = 23003;
    // what the auction house is asked, and its answers
    static final int CANCEL = 0, CREATE = 1, BID = 2, BUY = 3, SEARCH = 4, MINE = 5, FOUND = 10, OWN = 11, NOTHING = 16, OFFLINE = 18, SAFE = 19;
    static final int A_PAGE = 1000;

    final String name, secret, device;
    private final Page page;
    private final Thread before;
    private final Line line = new Line();
    private final ConcurrentLinkedQueue<Job> jobs = new ConcurrentLinkedQueue<>();
    private volatile boolean leave;
    private volatile int wanted;
    private int version = 1055, session, character, kind;
    private String who = "";

    /** @param secret the password as the game sends it (see secret()); @param character 0 to be asked which one */
    Game(String name, String secret, String device, int character, Thread before, Page page) {
        super("game");
        this.name = name; this.secret = secret; this.device = device; this.wanted = character; this.before = before; this.page = page;
    }

    static String secret(String password) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte b : MessageDigest.getInstance("MD5").digest(("S6D34dFb!" + password).getBytes(StandardCharsets.UTF_8))) s.append(String.format("%02X", b));
            return s.toString();
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    // ---- for the page
    void signOut() { leave = true; }
    void pick(int id) { wanted = id; }
    void refresh() { jobs.add(this::everything); }
    void mine() { jobs.add(this::own); }
    void buy(int id) { act("buy", id, new Bits().whole(BUY).whole(id), true, 6, 14); }
    void bid(int id, int gold) { act("bid", id, new Bits().whole(BID).whole(id), true, 5, 14, gold); }
    void cancel(int id) { act("cancel", id, new Bits().whole(CANCEL).whole(id), false, 2, 13); }
    void sell(int slot, int item, int count, int charges, int time, int bid, int buyout) {
        act("sell", slot, new Bits().whole(CREATE).whole(item).whole(slot).whole(count).whole(charges).whole(time), true, 0, 15, bid, buyout);
    }

    /** Sent once and never again by itself: gold is involved. */
    private void act(String what, int id, Bits m, boolean named, int good, int bad, int... rest) {
        jobs.add(() -> {
            boolean ok = false; String text;
            try {
                if (named) m.whole(character);
                for (int v : rest) m.whole(v);
                send(AUCTION, m, true);
                Bits r = answer(15, good, bad, what.equals("bid") ? 6 : good, OFFLINE, SAFE);
                ok = kind == good || kind == 6;
                text = r.text();
            } catch (Refused e) { text = "No answer from the server. Look in the game whether it went through before you try again."; }
            say("done", "\"what\":" + q(what) + ",\"id\":" + id + ",\"ok\":" + ok + ",\"text\":" + q(text));
            if (ok && !what.equals("buy") && !what.equals("bid")) own();
        });
    }

    @Override public void run() {
        String why = "";
        try {
            if (before != null) before.join(5000);
            state("signing", "");
            enter();
            state("in", who);
            everything();
            own();
            while (!leave) {
                Job j = jobs.poll();
                if (j != null) j.run(); else look(null, 0.2);
            }
        } catch (Exception e) {
            why = e instanceof java.net.UnknownHostException ? "No connection" : e instanceof IOException && e.getMessage() != null ? e.getMessage() : "Something went wrong (" + e + ")";
        }
        try { if (line.open && session != 0 && character != 0) { send(BUSY, new Bits().bits(0, 8), true); line.pump(200); } } catch (IOException e) { /* leaving anyway */ }
        line.close();
        state("out", leave ? "" : why);
    }

    // ---- signing in
    private void enter() throws IOException {
        String[] world = world();
        line.connect(world[0], Integer.parseInt(world[1]));
        ask(CHECK, new Bits().whole(1).whole(101), CHECK + 1, false, 30, "connecting");
        Bits r = ask(LOGIN, login(name, secret, device, version), LOGIN + 1, false, 45, "signing in");
        if (r.oneByte() != 1) { String why = r.text().trim(); throw new Refused(why.isEmpty() ? "The server refused the sign-in" : why); }
        session = (int) r.bits(32);
        r = ask(CHARACTERS, null, CHARACTERS + 1, true, 45, "getting your characters");
        if (r.oneByte() != 1) throw new Refused(r.text());
        r.count();
        int count = r.count(), only = 0; r.whole();
        StringBuilder all = new StringBuilder();
        java.util.Map<Integer, String> names = new java.util.HashMap<>();
        for (int i = 0; i < count; i++) {
            int[] c = new int[2]; String n = person(r, c);
            names.put(c[0], n); only = c[0];
            all.append(i > 0 ? "," : "").append('[').append(c[0]).append(',').append(q(n)).append(',').append(c[1]).append(']');
        }
        if (names.isEmpty()) throw new Refused("There is no character on this account in Epona");
        if (names.size() == 1) wanted = only;
        if (!names.containsKey(wanted)) { wanted = 0; say("choose", "\"all\":[" + all + "]"); }
        while (!names.containsKey(wanted)) { if (leave) throw new IOException(""); look(null, 0.1); }
        who = names.get(wanted);
        state("signing", who);
        ask(TWEAK, null, TWEAK + 1, true, 45, "loading " + who);
        r = ask(START, new Bits().text(who).whole(0).count(wanted).whole(0).text("uuid"), START + 1, true, 90, "entering with " + who);
        if (r.oneByte() != 1) throw new Refused(r.text());
        character = wanted;
        start(r);
        send(IN_ZONE, null, true);
        boolean zone = false, all2 = false;
        for (double end = line.now() + 90; !zone || !all2; ) {
            int[] got = new int[1];
            if (look(got, end - line.now()) == null) throw new Refused("The game did not finish loading " + who);
            if (got[0] == NEW_ZONE) zone = true;
            if (got[0] == ZONED) all2 = true;
        }
        send(BUSY, new Bits().bits(1, 8), true);
        for (double end = line.now() + 2; line.now() < end; ) look(null, 0.1);
    }
    static Bits login(String name, String secret, String device, int version) {
        return new Bits().text(name).text(secret).bits(1, 8).text("Android,0,Android,Android").whole(143).text("B3F59AA4E1719CB9088BAF884B10B54C")
            .text(device).text("").text("EN_UK").whole(version).text("GB").text(VERSION).count(0);
    }
    /** Where the world is; the server's list also says which version it wants. */
    private String[] world() throws IOException {
        for (int i = 0; i < 2; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(SITE + "worldlist.aspx?uname=" + URLEncoder.encode(name, "UTF-8") + "&regt=0&cver=" + version).openConnection();
            c.setConnectTimeout(10000); c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "UnityPlayer/6000.3.27f2 (UnityWebRequest/1.0)");
            java.util.List<String> l = new java.util.ArrayList<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                for (String s; (s = r.readLine()) != null; ) if (!s.trim().isEmpty()) l.add(s.trim());
            }
            if (l.size() < 5 || !l.get(0).equals("ok")) throw new IOException("The game server is not ready");
            for (String s : l.subList(5, l.size())) { String[] f = s.split(","); if (f.length >= 8 && f[0].equals("" + WORLD)) return new String[]{f[7].isEmpty() ? f[2] : f[7], f[3]}; }
            String[] f = l.get(1).split(",");
            int least = f.length > 1 ? Integer.parseInt(f[1].trim()) : 0;
            if (least <= version) break;
            version = least;
        }
        throw new IOException("Epona is not available right now");
    }
    /** @param c gets the id and the level */
    static String person(Bits r, int[] c) {
        c[0] = r.count(); r.count(); r.whole();
        String n = r.text();
        r.count(); r.text(); r.wholes(8); r.real(); r.bits(24); r.wholes(26);
        c[1] = r.whole();
        r.wholes(3); r.real(); r.wholes(4);
        return n;
    }
    private void start(Bits r) {
        int platinum = r.whole(); r.whole();
        person(r, new int[2]);
        r.real(); r.whole(); r.real(); pairs(r);
        for (int n = r.whole(); n > 0; n--) { r.wholes(3); r.real(); }
        if (r.oneByte() != 1) throw new IllegalStateException("unknown character sheet");
        r.wholes(18); pairs(r); r.real(); r.whole(); r.real(); r.real(); pairs(r); pairs(r); pairs(r); r.wholes(4); r.real();
        int gold = r.whole();
        for (int i = 0; i < 25; i++) slot(r);
        say("gold", "\"platinum\":" + platinum);
        bag(gold, r);
    }
    private static void pairs(Bits r) { for (int n = r.whole(); n > 0; n--) r.wholes(2); }
    private static int[] slot(Bits r) { int[] a = r.wholes(3); return new int[]{a[0], a[1], a[2], r.oneByte(), r.whole(), r.oneByte()}; }
    /** [place, item, count, bound, charges] of everything in the bag. */
    private void bag(int gold, Bits r) {
        StringBuilder s = new StringBuilder();
        int n = r.whole();
        if (n < 0 || n > 5000) throw new IllegalStateException("unknown bag");
        for (; n > 0; n--) {
            int[] a = slot(r);
            if (a[1] > 0) s.append(s.length() > 0 ? "," : "").append('[').append(a[0]).append(',').append(a[1]).append(',').append(Math.max(1, a[2])).append(',').append(a[3] == 1 ? 1 : 0).append(',').append(a[4]).append(']');
        }
        say("bag", "\"gold\":" + gold + ",\"bag\":[" + s + "]");
    }

    // ---- the auction house
    private void everything() throws IOException {
        StringBuilder s = new StringBuilder();
        Set<Integer> seen = new HashSet<>();
        for (int p = 1; p < 100 && !leave; p++) {
            send(AUCTION, new Bits().whole(SEARCH).whole(0).text("  ").whole(0).whole(0).whole(-1).whole(-1).whole(p).whole(A_PAGE), true);
            Bits r;
            try { r = answer(15, FOUND, NOTHING); } catch (Refused e) { say("note", "\"text\":\"The auction house did not answer\""); return; }
            if (kind == NOTHING) break;
            if (listings(r, s, seen) < A_PAGE) break;
            for (double end = line.now() + 0.9; line.now() < end; ) look(null, 0.1);
        }
        say("rows", "\"at\":" + System.currentTimeMillis() / 1000 + ",\"rows\":[" + s + "]");
    }
    private void own() throws IOException {
        StringBuilder s = new StringBuilder();
        Set<Integer> seen = new HashSet<>();
        int used = 0, extra = 0;
        for (int p = 1; p < 20 && !leave; p++) {
            send(AUCTION, new Bits().whole(MINE).whole(character).whole(p).whole(A_PAGE), true);
            Bits r;
            try { r = answer(15, OWN, NOTHING); } catch (Refused e) { say("note", "\"text\":\"The auction house did not answer\""); return; }
            int n = kind == OWN ? listings(r, s, seen) : 0;
            if (p == 1 || n > 0) { used = r.whole(); extra = r.whole(); }
            if (n < A_PAGE) break;
        }
        say("mine", "\"used\":" + used + ",\"most\":" + Math.min(30, 5 + extra) + ",\"rows\":[" + s + "]");
    }
    /** [item, count, end, seller, bid, buyout, bidder, id] of each, as the page has them from the website, and the id. */
    private static int listings(Bits r, StringBuilder s, Set<Integer> seen) {
        r.whole();
        int n = r.whole();
        for (int i = 0; i < n; i++) {
            int id = r.whole(), item = r.whole(), count = r.whole();
            long end = System.currentTimeMillis() / 1000 + seconds(r.text());
            String seller = r.text(); int bid = r.whole(); String bidder = r.text(); int buyout = r.whole();
            if (!seen.add(id)) continue;
            s.append(s.length() > 0 ? "," : "").append('[').append(item).append(',').append(count).append(',').append(end).append(',').append(q(seller)).append(',')
                .append(bid).append(',').append(Math.max(0, buyout)).append(',').append(q(bidder.equals("NONE") ? "" : bidder)).append(',').append(id).append(']');
        }
        return n;
    }
    /** "1.02:03:04.5" is 1 day, 2 hours, 3 minutes and 4 seconds. */
    static long seconds(String t) {
        t = t.trim();
        if (t.startsWith("-")) return 0;
        String[] p = t.split(":");
        if (p.length != 3) return 0;
        try {
            int dot = p[0].indexOf('.');
            long hours = dot < 0 ? Long.parseLong(p[0]) : Long.parseLong(p[0].substring(0, dot)) * 24 + Long.parseLong(p[0].substring(dot + 1));
            return hours * 3600 + Long.parseLong(p[1]) * 60 + (long) Double.parseDouble(p[2]);
        } catch (NumberFormatException e) { return 0; }
    }
    /** The next answer of the auction house of one of these kinds; the player hears of all others. */
    private Bits answer(double wait, int... kinds) throws IOException {
        for (double end = line.now() + wait; ; ) {
            int[] got = new int[1];
            Bits r = look(got, end - line.now());
            if (r == null) throw new Refused("No answer");
            if (got[0] != AUCTION) continue;
            int at = r.at;
            kind = r.whole();
            for (int k : kinds) if (k == kind) return r;
            r.at = at;
            news(r);
        }
    }
    private void news(Bits r) { int k = r.whole(); if (k != FOUND && k != OWN && k != 12 && k != NOTHING) say("note", "\"text\":" + q(r.text())); }

    // ---- messages
    Bits message(int code, Bits body, boolean signed) {
        Bits m = new Bits().count(code);
        if (signed && session != 0) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("SomeSecretSingKey".getBytes(StandardCharsets.US_ASCII)), "HmacSHA256"));
                m.raw(mac.doFinal(((session & 0xffffffffL) + ":" + code).getBytes(StandardCharsets.US_ASCII))).bits(session, 32);
            } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
        }
        if (body != null) for (body.at = 0; body.left() > 0; ) m.bits(body.bits(1), 1);
        return m;
    }
    /** Only the numbers of the messages, to find out where a sign-in got stuck. */
    static java.util.function.Consumer<String> log = x -> { };
    private void send(int code, Bits body, boolean signed) throws IOException { log.accept("> " + code); line.send(message(code, body, signed)); }
    private Bits ask(int code, Bits body, int wanted, boolean signed, double wait, String step) throws IOException {
        send(code, body, signed);
        for (double end = line.now() + wait; ; ) {
            int[] got = new int[1];
            Bits r = look(got, end - line.now());
            if (r == null) throw new Refused("The game server did not answer while " + step);
            if (got[0] == wanted) return r;
        }
    }
    /** The next message, or nothing in that time. Without a place for its code it is only for what always matters: gold, bag, news. */
    private Bits look(int[] code, double wait) throws IOException {
        for (double end = line.now() + Math.max(0, wait); ; ) {
            Bits r = line.arrived.poll();
            if (r == null) {
                if (!line.open) throw new IOException(line.ended == null || line.ended.isEmpty() ? "The connection was lost" : line.ended);
                double left = end - line.now();
                if (left <= 0) return null;
                line.pump((int) Math.min(200, left * 1000));
                continue;
            }
            int flag = r.oneByte(), sid = flag == 1 ? (int) r.bits(32) : 0, c = r.count();
            if (flag == 1 && session != 0 && sid != session) continue;
            if (character == 0 || code != null) log.accept("< " + c + " " + (r.length >> 3));
            int at = r.at;
            if (c == BAG) bag(r.whole(), r);
            else if (c == CURRENCY) { if (r.oneByte() == 1) say("gold", "\"platinum\":" + r.whole()); }
            r.at = at;
            if (code != null) { code[0] = c; return r; }
            if (c == AUCTION) news(r);
        }
    }

    // ---- to the page
    private void state(String s, String text) { say("state", "\"state\":" + q(s) + ",\"text\":" + q(text)); }
    private void say(String on, String rest) { page.say("{\"on\":\"" + on + "\"," + rest + "}"); }
    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) if (c < 32 || c == '"' || c == '\\' || c == '<' || c > 126) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
        return b.append('"').toString();
    }
}
