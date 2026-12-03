package com.microui.zigeditor.terminal;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 给 zvm 用的本地镜像列表：只放测过速度快的镜像，避免官方社区列表随机到慢源。
 * 列表来自 assets/zvm-mirrors.txt，方便后续直接改文件更新。
 * zvm 会校验 Zig 官方签名，并且会自动把 ziglang.org 作为最后一个兜底源。
 */
final class ZvmMirrorServer {

    /** 读取配置失败时的兜底列表。 */
    private static final String DEFAULT_MIRRORS =
            "https://zig.linus.dev/zig\n"
            + "https://zig.vortan.dev/zig\n";

    private static volatile String mirrors;
    private static ServerSocket server;
    private static int port = -1;

    private ZvmMirrorServer() { }

    /** 启动（或复用）本地列表服务，返回可传给 `zvm mirrorlist` 的 URL。 */
    static synchronized String url(Context context) {
        if (mirrors == null) mirrors = load(context);
        if (server == null || server.isClosed()) {
            try {
                ServerSocket ss = new ServerSocket(0, 8,
                        InetAddress.getByName("127.0.0.1"));
                port = ss.getLocalPort();
                server = ss;
                Thread t = new Thread(() -> serve(ss), "zvm-mirrors");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                return null;
            }
        }
        return "http://127.0.0.1:" + port + "/mirrors.txt";
    }

    /** 从 assets/zvm-mirrors.txt 读取，忽略空行和注释；没有有效条目时用默认列表。 */
    private static String load(Context context) {
        StringBuilder sb = new StringBuilder();
        try (InputStream in = context.getAssets().open("zvm-mirrors.txt");
             BufferedReader r = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return sb.length() == 0 ? DEFAULT_MIRRORS : sb.toString();
    }

    private static void serve(ServerSocket ss) {
        while (!ss.isClosed()) {
            try (Socket s = ss.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        s.getInputStream(), StandardCharsets.US_ASCII));
                String line;
                while ((line = in.readLine()) != null && !line.isEmpty()) { }
                byte[] body = mirrors.getBytes(StandardCharsets.UTF_8);
                String header = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
                        + "Content-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n";
                OutputStream out = s.getOutputStream();
                out.write(header.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            } catch (Exception ignored) {
            }
        }
    }
}
