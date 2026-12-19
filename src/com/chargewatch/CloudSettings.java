package com.chargewatch;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

final class CloudSettings {
    static final String ID = "cloud_id", SECRET = "cloud_secret_enc", WEST = "cloud_west", ON = "cloud_on";
    /** «Управление через облако»: manual commands through Tuya when the LAN is unavailable. Off unless the owner turns it on. */
    static final String CONTROL = "cloud_control";
    private static final String ALIAS = "tesla-cat-tuya-v1";

    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        return gen.generateKey();
    }

    static String encrypt(String secret) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        return Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + "."
                + Base64.encodeToString(c.doFinal(secret.getBytes(UTF_8)), Base64.NO_WRAP);
    }

    static String decrypt(Context context) throws Exception {
        String[] parts = Prefs.str(context, SECRET).split("[.]");
        if (parts.length != 2) throw new IllegalStateException();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), UTF_8);
    }
}
