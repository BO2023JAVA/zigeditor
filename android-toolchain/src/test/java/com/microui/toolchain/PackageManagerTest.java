package com.microui.toolchain;

import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * 主机侧验证（JVM，无需设备）：
 *  1) 仓库索引解析；
 *  2) 标准包（meta.json + bundle/）导入 → 安装 → 卸载；
 *  3) sha256 不匹配与缺依赖时拒绝安装且不留半成品；
 *  4) （可选）真实 Ubuntu rootfs tar.gz 解包：-Drootfs.tgz=<path>。
 */
public class PackageManagerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String INDEX = "{"
            + "\"schema\":1,"
            + "\"packages\":["
            + " {\"id\":\"ubuntu-rootfs\",\"version\":\"24.04.3\",\"format\":\"tar.gz\",\"install\":\"unpack\","
            + "  \"size\":29865086,\"sha256\":\"deadbeef\",\"url\":\"ubuntu-base-24.04.3-base-arm64.tar.gz\",\"depends\":[]},"
            + " {\"id\":\"zvm\",\"version\":\"0.9.6\",\"format\":\"tar\",\"install\":\"unpack\","
            + "  \"size\":13756416,\"core\":true,\"depends\":[\"ubuntu-rootfs\"]},"
            + " {\"id\":\"demo-tool\",\"version\":\"0.1.0\",\"format\":\"zip\",\"install\":\"unpack\"}"
            + "]}";

    @Test
    public void parseIndex() throws Exception {
        List<Pkg> ps = Pkg.parseIndex(INDEX);
        assertEquals(3, ps.size());
        assertEquals("ubuntu-rootfs", ps.get(0).id);
        assertEquals("tar.gz", ps.get(0).format);
        assertEquals(29865086L, ps.get(0).size);
        assertTrue(ps.get(1).core);
        assertEquals("ubuntu-rootfs", ps.get(1).depends.get(0));
        assertFalse(ps.get(0).core);
    }

    @Test
    public void localImportInstallUninstall() throws Exception {
        PackageManager pm = new PackageManager(tmp.newFolder("files"));

        Pkg meta = new Pkg();
        meta.id = "demo-tool";
        meta.version = "0.1.0";
        meta.format = "zip";

        File zip = buildZip(meta, new String[]{"bin/demo"});
        Pkg installed = pm.importLocal(zip, null);
        assertEquals("demo-tool", installed.id);
        assertTrue(pm.isInstalled("demo-tool", "0.1.0"));

        File pkgDir = pm.packageDir("demo-tool");
        assertTrue(new File(pkgDir, "meta.json").isFile());
        assertTrue(new File(pkgDir, "bundle/bin/demo").isFile());
        JSONObject m = pm.readMeta("demo-tool");
        assertNotNull(m);
        assertEquals("0.1.0", m.getString("version"));
        assertFalse(m.optBoolean("core", false));
        assertTrue(pm.diskUsage("demo-tool") > 0);
        assertTrue(pm.listInstalled().contains("demo-tool"));
        assertTrue(pm.totalDiskUsage() >= pm.diskUsage("demo-tool"));

        pm.uninstall("demo-tool");
        assertFalse(pm.isInstalled("demo-tool", null));
        assertFalse(pkgDir.exists());
        assertNull(pm.readMeta("demo-tool"));
    }

    @Test
    public void sha256MismatchRejected() throws Exception {
        PackageManager pm = new PackageManager(tmp.newFolder("files2"));
        Pkg p = newPkg("demo-tool", "0.1.0");
        p.sha256 = "0000000000000000000000000000000000000000000000000000000000000000";
        File zip = buildZip(p, new String[]{"bin/demo"});

        try {
            pm.install(p, zip, null);
            fail("应校验失败");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("sha256"));
        }
        assertFalse(pm.isInstalled("demo-tool", null));
        assertFalse(pm.packageDir("demo-tool").exists());
    }

    @Test
    public void missingDependencyRejected() throws Exception {
        PackageManager pm = new PackageManager(tmp.newFolder("files3"));
        Pkg p = newPkg("demo-tool", "0.1.0");
        p.depends.add("ubuntu-rootfs");
        File zip = buildZip(p, new String[]{"bin/demo"});
        try {
            pm.install(p, zip, null);
            fail("缺依赖应拒绝");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("ubuntu-rootfs"));
        }
        assertFalse(pm.isInstalled("demo-tool", null));
    }

    /** 真实 Ubuntu rootfs 解包（需 -Drootfs.tgz=<24.04 arm64 tar.gz>，否则跳过）。 */
    @Test
    public void realRootfsExtract() throws Exception {
        File tgz = new File(System.getProperty("rootfs.tgz", ""));
        Assume.assumeTrue("rootfs.tgz missing", tgz.isFile());

        PackageManager pm = new PackageManager(tmp.newFolder("files4"), (link, target) -> false);
        Pkg p = newPkg("ubuntu-runtime", "24.04.3");
        p.format = "tar.gz";
        p.sha256 = PackageManager.sha256(tgz);
        pm.install(p, tgz, null);

        File root = new File(pm.packageDir("ubuntu-runtime"), "bundle");
        assertTrue(new File(root, "usr/bin/bash").isFile());
        // rootfs 里 /etc/os-release 是符号链接；JVM 侧无 symlink 能力（linker 返回 false）
        assertTrue(new File(root, "usr/lib/os-release").isFile());
        assertFalse(new File(root, "etc/os-release").exists());
        assertTrue(pm.diskUsage("ubuntu-runtime") > 80L * 1024 * 1024);
    }

    /** 标准包本地导入：根目录含 meta.json + bundle/，需 -Drootfs.pkg=<生成产物>。 */
    @Test
    public void selfDescribingImport() throws Exception {
        File pkg = new File(System.getProperty("rootfs.pkg", ""));
        Assume.assumeTrue("rootfs.pkg missing", pkg.isFile());

        PackageManager pm = new PackageManager(tmp.newFolder("files5"), (link, target) -> false);
        Pkg p = pm.importLocal(pkg, null);

        assertEquals(pkg.length(), p.size);
        assertTrue(pm.isInstalled(p.id, p.version));
        assertTrue(new File(pm.packageDir(p.id), "bundle").isDirectory());
    }

    // ------------------------------------------------------------------ helpers

    private static Pkg newPkg(String id, String ver) {
        Pkg p = new Pkg();
        p.id = id;
        p.name = id;
        p.version = ver;
        p.mode = Pkg.MODE_UNPACK;
        p.format = "zip";
        return p;
    }

    /** 生成标准包：根目录 meta.json + bundle/&lt;payload&gt;。 */
    private static File buildZip(Pkg p, String[] payload) throws Exception {
        File f = File.createTempFile("pkg-", ".zip");
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
            z.putNextEntry(new ZipEntry("meta.json"));
            z.write(p.toJson().toString().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            for (String name : payload) {
                z.putNextEntry(new ZipEntry("bundle/" + name));
                z.write(("// " + name + "\n").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return f;
    }
}
