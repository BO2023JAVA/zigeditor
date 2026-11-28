package com.microui.toolchain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * 端上生成自签名密钥并导出 PKCS12（.p12），给项目自定义 APK 签名用。
 * <p>
 * Android 上没有 keytool，也不引入 BouncyCastle（体积太大），
 * 所以这里手写最小 X.509 v3 证书的 DER 编码：RSA 2048 + SHA256withRSA，
 * 主题/颁发者都是 CN，有效期 20 年，无扩展项。
 */
public final class SelfSignedKey {

    private static final int RSA_BITS = 2048;
    private static final int VALID_YEARS = 20;

    private SelfSignedKey() { }

    /** 生成 RSA 密钥对（端上可选 2048 / 4096 位）。 */
    public static KeyPair generateKeyPair(int bits) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(bits);
        return gen.generateKeyPair();
    }

    /** 生成 PKCS12 字节流：别名、密钥口令与库口令相同，CN 用别名。 */
    public static byte[] createPkcs12(String alias, char[] password, String commonName) throws Exception {
        if (alias == null || alias.trim().isEmpty()) throw new IllegalArgumentException("别名不能为空");
        if (password == null || password.length < 6) throw new IllegalArgumentException("口令至少 6 位");

        KeyPair pair = generateKeyPair(RSA_BITS);
        X509Certificate cert = createSelfSigned(pair, commonName == null || commonName.isEmpty()
                ? alias : commonName);

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(alias, pair.getPrivate(), password,
                new java.security.cert.Certificate[]{cert});
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ks.store(out, password);
        return out.toByteArray();
    }

    /** 用给定密钥对签发自签名证书。 */
    public static X509Certificate createSelfSigned(KeyPair pair, String commonName) throws Exception {
        return createSelfSigned(pair, commonName, VALID_YEARS);
    }

    /** 同上，可指定有效年数。 */
    public static X509Certificate createSelfSigned(KeyPair pair, String commonName, int validYears)
            throws Exception {
        return createSelfSigned(pair, commonName, validYears, null, null, null, null, null);
    }

    /**
     * 同上，可填写证书主题（和 MT 管理器的「更多选项」一致）：
     * 组织单位 OU、组织名称 O、城市 L、省份 ST、国家代码 C。
     */
    public static X509Certificate createSelfSigned(KeyPair pair, String commonName, int validYears,
                                                   String organizationUnit, String organization,
                                                   String locality, String state, String country)
            throws Exception {
        int years = Math.max(1, Math.min(100, validYears));
        Date notBefore = new Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1));
        Date notAfter = new Date(System.currentTimeMillis()
                + TimeUnit.DAYS.toMillis(365L * years));

        byte[] alg = algorithm();
        byte[] name = name(commonName, organizationUnit, organization, locality, state, country);
        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))),          // version v3
                integer(new BigInteger(64, new SecureRandom()).add(BigInteger.ONE)),
                alg,
                name,
                seq(time(notBefore), time(notAfter)),
                name,
                pair.getPublic().getEncoded());                     // SubjectPublicKeyInfo

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(tbs);
        byte[] signature = signer.sign();

        byte[] cert = seq(tbs, alg, tlv(0x03, cat(new byte[]{0}, signature)));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(cert));
    }

    // ---------------------------------------------------------------- DER 编码

    private static byte[] algorithm() {
        return seq(oid("1.2.840.113549.1.1.11"), tlv(0x05, new byte[0]));
    }

    /** Name：SEQUENCE { SET { SEQUENCE { OID, 值 } } ... }，顺序与 keytool 一致。 */
    private static byte[] name(String commonName, String organizationUnit, String organization,
                               String locality, String state, String country) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        appendRdn(body, "2.5.4.3", commonName, 0x0C);      // CN
        appendRdn(body, "2.5.4.11", organizationUnit, 0x0C); // OU
        appendRdn(body, "2.5.4.10", organization, 0x0C);   // O
        appendRdn(body, "2.5.4.7", locality, 0x0C);        // L
        appendRdn(body, "2.5.4.8", state, 0x0C);           // ST
        appendRdn(body, "2.5.4.6", country, 0x13);         // C（PrintableString）
        return seq(body.toByteArray());
    }

    private static void appendRdn(ByteArrayOutputStream out, String dottedOid, String value, int tag) {
        if (value == null || value.trim().isEmpty()) return;
        byte[] attr = seq(oid(dottedOid), tlv(tag, value.trim().getBytes(StandardCharsets.UTF_8)));
        byte[] set = tlv(0x31, attr);
        out.write(set, 0, set.length);
    }

    /** UTCTime 只能表示 1950-2049，超出时改用 GeneralizedTime。 */
    private static byte[] time(Date date) {
        SimpleDateFormat year = new SimpleDateFormat("yyyy", Locale.US);
        year.setTimeZone(TimeZone.getTimeZone("UTC"));
        if (Integer.parseInt(year.format(date)) < 2050) {
            SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return tlv(0x17, f.format(date).getBytes(StandardCharsets.US_ASCII));
        }
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x18, f.format(date).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] integer(BigInteger v) {
        return tlv(0x02, v.toByteArray());
    }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            byte[] chunk = base128(Long.parseLong(parts[i]));
            body.write(chunk, 0, chunk.length);
        }
        return tlv(0x06, body.toByteArray());
    }

    /** 大整数按 7 位分组、除末字节外最高位置 1。 */
    private static byte[] base128(long value) {
        int groups = 1;
        for (long t = value; t >= 128; t >>= 7) groups++;
        byte[] out = new byte[groups];
        for (int i = groups - 1; i >= 0; i--) {
            out[i] = (byte) (value & 0x7F);
            if (i != groups - 1) out[i] |= (byte) 0x80;
            value >>= 7;
        }
        return out;
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, cat(parts));
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        writeLength(out, content.length);
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static void writeLength(ByteArrayOutputStream out, int len) {
        if (len < 0x80) {
            out.write(len);
            return;
        }
        int bytes = 0;
        for (int t = len; t > 0; t >>= 8) bytes++;
        out.write(0x80 | bytes);
        for (int i = bytes - 1; i >= 0; i--) out.write((len >> (8 * i)) & 0xFF);
    }
}
