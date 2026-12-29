package com.epona.market;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** What stays on this device: a number for the device, and the sign-in if the player wants that, locked with a key only this app can use. */
final class Keep {
    private static final String KEY = "sign-in", STORE = "AndroidKeyStore";
    private final SharedPreferences p;

    Keep(Context c) { p = c.getSharedPreferences("keep", Context.MODE_PRIVATE); }

    String device() {
        String d = p.getString("device", null);
        if (d == null) p.edit().putString("device", d = UUID.randomUUID().toString()).apply();
        return d;
    }
    private static SecretKey key() throws Exception {
        KeyStore s = KeyStore.getInstance(STORE);
        s.load(null);
        SecretKey k = (SecretKey) s.getKey(KEY, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        g.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
    void save(String name, String secret) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] b = c.doFinal((name + "\n" + secret).getBytes(StandardCharsets.UTF_8));
            p.edit().putString("a", Base64.encodeToString(c.getIV(), 0)).putString("b", Base64.encodeToString(b, 0)).apply();
        } catch (Exception e) { forget(); }
    }
    /** Name and secret, or nothing. */
    String[] saved() {
        if (!p.contains("b")) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p.getString("a", ""), 0)));
            return new String(c.doFinal(Base64.decode(p.getString("b", ""), 0)), StandardCharsets.UTF_8).split("\n", 2);
        } catch (Exception e) { forget(); return null; }
    }
    void forget() { p.edit().remove("a").remove("b").apply(); }
}
