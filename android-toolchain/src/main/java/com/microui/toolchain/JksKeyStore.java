package com.microui.toolchain;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;

/**
 * 标准 JKS 密钥库的读写（Android 系统自带的 KeyStore 不支持 JKS，所以自己实现）。
 * <p>
 * 格式按 OpenJDK 的 JKS 实现：文件头 0xFEEDFEED、版本 2，私钥用 SHA-1 派生密钥流 XOR 后
 * 附校验和；文件末尾是「库口令 + 内容」的 SHA-1 摘要，用来校验库口令和完整性。
 * 生成的文件可以被 keytool、Android Studio、MT 管理器等直接读取。
 */
public final class JksKeyStore {

    private static final int MAGIC = 0xFEEDFEED;
    private static final int VERSION = 2;
    private static final int TAG_PRIVATE_KEY = 1;
    private static final int DIGEST_LEN = 20;

    private JksKeyStore() { }

    /** 写入只有一个私钥条目的 JKS；storePass 校验库，keyPass 保护私钥。 */
    public static byte[] write(String alias, PrivateKey key, X509Certificate cert,
                               char[] storePass, char[] keyPass) throws Exception {
        if (alias == null || alias.isEmpty()) throw new IllegalArgumentException("别名不能为空");
        byte[] protectedKey = wrap(protect(key.getEncoded(), keyPass));

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(1);
        out.writeInt(TAG_PRIVATE_KEY);
        out.writeUTF(alias);
        out.writeLong(System.currentTimeMillis());
        out.writeInt(protectedKey.length);
        out.write(protectedKey);
        byte[] certBytes = cert.getEncoded();
        out.writeInt(1);
        out.writeUTF("X.509");
        out.writeInt(certBytes.length);
        out.write(certBytes);
        out.flush();

        byte[] body = buffer.toByteArray();
        out.write(storeDigest(body, storePass));
        out.flush();
        return buffer.toByteArray();
    }

    /** 读取 JKS 中指定别名（为空取第一个私钥条目）的密钥与证书。 */
    public static ApkSignerV2.KeyEntry read(byte[] data, char[] storePass, String alias,
                                            char[] keyPass) throws Exception {
        if (data == null || data.length < 32) throw new IOException("签名文件为空");
        if (!verifyStoreDigest(data, storePass)) {
            throw new IOException("密钥库密码错误或文件已损坏");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readInt() != MAGIC) throw new IOException("不是 JKS 密钥库");
            if (in.readInt() != VERSION) throw new IOException("不支持的 JKS 版本");
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int tag = in.readInt();
                String name = in.readUTF();
                in.readLong();   // 创建时间
                if (tag == TAG_PRIVATE_KEY) {
                    byte[] protectedKey = new byte[in.readInt()];
                    in.readFully(protectedKey);
                    int chain = in.readInt();
                    X509Certificate cert = null;
                    for (int j = 0; j < chain; j++) {
                        in.readUTF();                 // 证书类型
                        byte[] encoded = new byte[in.readInt()];
                        in.readFully(encoded);
                        if (cert == null) cert = parseCert(encoded);
                    }
                    if (alias == null || alias.isEmpty() || alias.equals(name)) {
                        if (cert == null) throw new IOException("别名 " + name + " 没有证书");
                        return new ApkSignerV2.KeyEntry(name,
                                recoverKey(unwrap(protectedKey), keyPass), cert);
                    }
                } else {
                    in.readUTF();                     // 证书类型
                    byte[] encoded = new byte[in.readInt()];
                    in.readFully(encoded);
                }
            }
        }
        throw new IOException(alias == null || alias.isEmpty() ? "密钥库里没有私钥"
                : "签名别名不存在：" + alias);
    }

    /** 判断字节流是否为 JKS（文件头 0xFEEDFEED）。 */
    public static boolean isJks(byte[] data) {
        return data != null && data.length > 4
                && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xED
                && (data[2] & 0xFF) == 0xFE && (data[3] & 0xFF) == 0xED;
    }

    // ------------------------------------------------------------ 私钥保护

    /** 现代 JKS 把 KeyProtector 结果包进 EncryptedPrivateKeyInfo（OID 为 JAVASOFT_JDKKeyProtector）。 */
    private static byte[] wrap(byte[] legacy) {
        return seq(seq(oid("1.3.6.1.4.1.42.2.17.1.1")), tlv(0x04, legacy));
    }

    /** 兼容两种存法：新的 DER 包装，以及旧版「盐 + 密文 + 校验和」裸数据。 */
    private static byte[] unwrap(byte[] blob) {
        if (blob.length < 2 || (blob[0] & 0xFF) != 0x30) return blob;
        try {
            int[] pos = {0};
            byte[] body = readDer(blob, pos);
            int[] p = {0};
            readDer(body, p);                                  // AlgorithmIdentifier
            if (p[0] >= body.length || (body[p[0]] & 0xFF) != 0x04) return blob;
            return readDer(body, p);                           // OCTET STRING 内容
        } catch (Exception e) {
            return blob;
        }
    }

    /** 读出 DER 一个元素的内容并移动游标。 */
    private static byte[] readDer(byte[] data, int[] pos) {
        int p = pos[0];
        p++;                                        // tag
        int len = data[p++] & 0xFF;
        if ((len & 0x80) != 0) {
            int n = len & 0x7F;
            len = 0;
            for (int i = 0; i < n; i++) len = (len << 8) | (data[p++] & 0xFF);
        }
        pos[0] = p + len;
        return Arrays.copyOfRange(data, p, p + len);
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, cat(parts));
    }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long value = Long.parseLong(parts[i]);
            int groups = 1;
            for (long t = value; t >= 128; t >>= 7) groups++;
            byte[] chunk = new byte[groups];
            for (int j = groups - 1; j >= 0; j--) {
                chunk[j] = (byte) (value & 0x7F);
                if (j != groups - 1) chunk[j] |= (byte) 0x80;
                value >>= 7;
            }
            body.write(chunk, 0, chunk.length);
        }
        return tlv(0x06, body.toByteArray());
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (content.length < 0x80) {
            out.write(content.length);
        } else {
            int bytes = 0;
            for (int t = content.length; t > 0; t >>= 8) bytes++;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) out.write((content.length >> (8 * i)) & 0xFF);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] protect(byte[] plain, char[] password) throws Exception {
        byte[] pwd = passBytes(password);
        byte[] salt = new byte[DIGEST_LEN];
        new SecureRandom().nextBytes(salt);

        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(pwd);
        sha.update(salt);
        byte[] digest = sha.digest();

        byte[] encrypted = new byte[plain.length];
        for (int i = 0; i < plain.length; i++) {
            if (i > 0 && i % DIGEST_LEN == 0) {
                sha.update(pwd);
                sha.update(digest);
                digest = sha.digest();
            }
            encrypted[i] = (byte) (plain[i] ^ digest[i % DIGEST_LEN]);
        }

        sha.update(pwd);
        sha.update(plain);
        byte[] check = sha.digest();

        byte[] out = new byte[salt.length + encrypted.length + check.length];
        System.arraycopy(salt, 0, out, 0, salt.length);
        System.arraycopy(encrypted, 0, out, salt.length, encrypted.length);
        System.arraycopy(check, 0, out, salt.length + encrypted.length, check.length);
        return out;
    }

    private static PrivateKey recoverKey(byte[] data, char[] password) throws Exception {
        if (data.length < DIGEST_LEN * 2) throw new IOException("私钥数据损坏");
        byte[] salt = Arrays.copyOfRange(data, 0, DIGEST_LEN);
        byte[] encrypted = Arrays.copyOfRange(data, DIGEST_LEN, data.length - DIGEST_LEN);
        byte[] check = Arrays.copyOfRange(data, data.length - DIGEST_LEN, data.length);
        byte[] pwd = passBytes(password);

        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(pwd);
        sha.update(salt);
        byte[] digest = sha.digest();

        byte[] plain = new byte[encrypted.length];
        for (int i = 0; i < encrypted.length; i++) {
            if (i > 0 && i % DIGEST_LEN == 0) {
                sha.update(pwd);
                sha.update(digest);
                digest = sha.digest();
            }
            plain[i] = (byte) (encrypted[i] ^ digest[i % DIGEST_LEN]);
        }

        sha.update(pwd);
        sha.update(plain);
        if (!Arrays.equals(sha.digest(), check)) {
            throw new IOException("密钥密码错误");
        }
        return toPrivateKey(plain);
    }

    private static PrivateKey toPrivateKey(byte[] pkcs8) throws IOException {
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(pkcs8);
        for (String algorithm : new String[]{"RSA", "EC", "DSA"}) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            } catch (Exception ignored) {
                // 换下一个算法
            }
        }
        throw new IOException("不支持的私钥算法");
    }

    // ------------------------------------------------------------ 文件摘要

    /** JKS 的防篡改摘要额外混入的固定字符串（与 OpenJDK 一致）。 */
    private static final byte[] DIGEST_SALT = "Mighty Aphrodite".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private static byte[] storeDigest(byte[] body, char[] storePass) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(passBytes(storePass));
        sha.update(DIGEST_SALT);
        sha.update(body);
        return sha.digest();
    }

    private static boolean verifyStoreDigest(byte[] data, char[] storePass) throws Exception {
        int end = data.length - DIGEST_LEN;
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(passBytes(storePass));
        sha.update(DIGEST_SALT);
        sha.update(data, 0, end);
        return Arrays.equals(sha.digest(), Arrays.copyOfRange(data, end, data.length));
    }

    private static byte[] passBytes(char[] password) {
        if (password == null) return new byte[0];
        byte[] out = new byte[password.length * 2];
        for (int i = 0; i < password.length; i++) {
            out[i * 2] = (byte) (password[i] >> 8);
            out[i * 2 + 1] = (byte) password[i];
        }
        return out;
    }

    private static X509Certificate parseCert(byte[] encoded) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
    }
}
