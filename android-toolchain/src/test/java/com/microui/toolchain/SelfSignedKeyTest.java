package com.microui.toolchain;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.security.cert.X509Certificate;

/** 自签名密钥生成 + PKCS12 回读。 */
public class SelfSignedKeyTest {

    @Test
    public void createsLoadablePkcs12() throws Exception {
        byte[] p12 = SelfSignedKey.createPkcs12("demo", "123456".toCharArray(), "Demo Key");
        assertTrue("p12 太小", p12.length > 500);

        ApkSignerV2.KeyEntry ke = ApkSignerV2.fromBytes(p12, "123456".toCharArray(),
                "demo", "123456".toCharArray());
        assertEquals("demo", ke.alias);

        X509Certificate cert = ke.cert;
        cert.verify(cert.getPublicKey());   // 自签名能通过验签
        assertTrue(cert.getSubjectX500Principal().getName().contains("CN=Demo Key"));
        assertEquals(3, cert.getVersion());
        assertTrue(cert.getNotAfter().after(cert.getNotBefore()));
    }

    @Test
    public void supportsValidityBeyond2049() throws Exception {
        java.security.KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        X509Certificate cert = SelfSignedKey.createSelfSigned(pair, "Long", 30);
        assertTrue(cert.getNotAfter().after(new java.util.Date(2524608000000L))); // 2050-01-01
    }

    @Test
    public void writesSubjectFields() throws Exception {
        java.security.KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        X509Certificate cert = SelfSignedKey.createSelfSigned(pair, "张三", 25,
                "研发部", "Zig 工作室", "深圳", "广东", "CN");
        String dn = cert.getSubjectX500Principal().getName();
        assertTrue(dn.contains("CN=张三"));
        assertTrue(dn.contains("OU=研发部"));
        assertTrue(dn.contains("O=Zig 工作室"));
        assertTrue(dn.contains("L=深圳"));
        assertTrue(dn.contains("ST=广东"));
        assertTrue(dn.contains("C=CN"));
    }

    @Test
    public void autoPicksAliasAndRejectsWrongPassword() throws Exception {        byte[] p12 = SelfSignedKey.createPkcs12("release", "abcdef".toCharArray(), "Release");
        ApkSignerV2.KeyEntry ke = ApkSignerV2.fromBytes(p12, "abcdef".toCharArray(), null, null);
        assertEquals("release", ke.alias);

        try {
            ApkSignerV2.fromBytes(p12, "wrong-pass".toCharArray(), null, null);
            fail("错误口令不应通过");
        } catch (Exception expected) {
            // 预期失败
        }
    }
}
