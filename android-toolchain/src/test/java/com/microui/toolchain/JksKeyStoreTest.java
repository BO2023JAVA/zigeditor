package com.microui.toolchain;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

/** JKS 读写：用 JDK 自带 JKS 实现做对照，保证生成的文件是标准格式。 */
public class JksKeyStoreTest {

    @Test
    public void writtenJksCanBeOpenedByJdk() throws Exception {
        KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        X509Certificate cert = SelfSignedKey.createSelfSigned(pair, "jks-demo", 25);
        byte[] jks = JksKeyStore.write("demo", pair.getPrivate(), cert,
                "store123".toCharArray(), "key123".toCharArray());
        assertTrue(JksKeyStore.isJks(jks));

        KeyStore ks = KeyStore.getInstance("JKS");
        ks.load(new ByteArrayInputStream(jks), "store123".toCharArray());
        assertTrue(ks.containsAlias("demo"));
        Key key = ks.getKey("demo", "key123".toCharArray());
        assertNotNull(key);
        assertArrayEquals(pair.getPrivate().getEncoded(), key.getEncoded());
        assertEquals(cert, ks.getCertificate("demo"));
    }

    @Test
    public void readsJdkWrittenJks() throws Exception {
        KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        X509Certificate cert = SelfSignedKey.createSelfSigned(pair, "jdk-demo", 25);
        KeyStore ks = KeyStore.getInstance("JKS");
        ks.load(null, null);
        ks.setKeyEntry("alias1", pair.getPrivate(), "store123".toCharArray(),
                new Certificate[]{cert});
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ks.store(out, "store123".toCharArray());

        ApkSignerV2.KeyEntry entry = ApkSignerV2.fromBytes(out.toByteArray(),
                "store123".toCharArray(), "alias1", "store123".toCharArray());
        assertEquals("alias1", entry.alias);
        assertArrayEquals(pair.getPrivate().getEncoded(), entry.key.getEncoded());
    }

    @Test
    public void rejectsWrongPasswords() throws Exception {
        KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        X509Certificate cert = SelfSignedKey.createSelfSigned(pair, "jks", 25);
        byte[] jks = JksKeyStore.write("a", pair.getPrivate(), cert,
                "store123".toCharArray(), "key123".toCharArray());

        try {
            ApkSignerV2.fromBytes(jks, "bad-pass".toCharArray(), "a", "key123".toCharArray());
            fail("错误的库口令不应通过");
        } catch (Exception expected) {
            // 预期
        }
        try {
            ApkSignerV2.fromBytes(jks, "store123".toCharArray(), "a", "bad-pass".toCharArray());
            fail("错误的密钥口令不应通过");
        } catch (Exception expected) {
            // 预期
        }
    }
}
