package com.microui.toolchain;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * apksig 端上签名封装。apksig 是纯 Java（无 JNI），同一 jar 可直接在 Android 运行。
 * targetSdk 30+ 必须有 v2；v3 顺带开启（与 apksigner 默认行为一致），v1 关闭。
 */
public final class ApkSignerV2 {

    /** 对重打包产物做 v2+v3 签名。 */
    public static void sign(File inApk, File outApk, PrivateKey key, X509Certificate cert) throws Exception {
        ApkSigner.SignerConfig cfg = new ApkSigner.SignerConfig.Builder(
                "microui", key, Collections.singletonList(cert)).build();
        List<ApkSigner.SignerConfig> signers = Collections.singletonList(cfg);
        new ApkSigner.Builder(signers)
                .setInputApk(inApk).setOutputApk(outApk)
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build().sign();
    }

    /** 用 apksig 自验，替代设备上的 apksigner verify。 */
    public static boolean verify(File apk) throws Exception {
        return new ApkVerifier.Builder(apk).build().verify().isVerified();
    }

    /** 从 PKCS12 文件加载密钥对（keytool -genkeypair -storetype PKCS12 产物）。 */
    public static KeyEntry loadPkcs12(File p12, char[] password) throws Exception {
        try (FileInputStream in = new FileInputStream(p12)) {
            return loadPkcs12(in, password, null, null);
        }
    }

    /**
     * 从 PKCS12 流加载指定别名的密钥对。
     * alias 为空时取库里第一个条目；keyPass 为空时与库口令相同。
     */
    public static KeyEntry loadPkcs12(InputStream in, char[] storePass, String alias,
                                      char[] keyPass) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try {
            ks.load(in, storePass);
        } catch (IOException e) {
            // 新版 keytool 默认用 HmacSHA256 作为 PKCS12 的 MAC，Android 平台读不了，
            // 原始异常是 “error constructing MAC ... PKCS12Key”，这里换成能看懂的提示。
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("error constructing MAC")
                    || (e.getCause() instanceof java.security.InvalidKeyException)) {
                throw new IOException("该签名文件使用了新版 PKCS12 加密（HmacSHA256），"
                        + "当前系统不支持；请转成 .jks 或在本应用里「新建」签名", e);
            }
            throw e;
        }
        String use = alias;
        if (use == null || use.isEmpty() || !ks.containsAlias(use)) {
            if (use != null && !use.isEmpty()) throw new IOException("签名别名不存在：" + use);
            Enumeration<String> all = ks.aliases();
            if (!all.hasMoreElements()) throw new IOException("签名文件里没有密钥");
            use = all.nextElement();
        }
        Key k = ks.getKey(use, keyPass != null ? keyPass : storePass);
        if (!(k instanceof PrivateKey)) throw new IOException("别名 " + use + " 不是私钥");
        java.security.cert.Certificate cert = ks.getCertificate(use);
        if (!(cert instanceof X509Certificate)) throw new IOException("别名 " + use + " 缺少证书");
        return new KeyEntry(use, (PrivateKey) k, (X509Certificate) cert);
    }

    /** 从内存字节加载密钥对（自动识别 JKS / PKCS12），供「导入签名」先校验后落盘。 */
    public static KeyEntry fromBytes(byte[] data, char[] storePass, String alias,
                                     char[] keyPass) throws Exception {
        if (data == null || data.length == 0) throw new IOException("签名文件为空");
        if (JksKeyStore.isJks(data)) {
            return JksKeyStore.read(data, storePass, alias, keyPass);
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(data)) {
            return loadPkcs12(in, storePass, alias, keyPass);
        }
    }

    public static final class KeyEntry {
        public final String alias;
        public final PrivateKey key;
        public final X509Certificate cert;

        KeyEntry(String alias, PrivateKey k, X509Certificate c) {
            this.alias = alias;
            key = k;
            cert = c;
        }
    }
}
