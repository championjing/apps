package com.champ.usbwebcam;

import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 极简 HTTP 服务：把 MediaCodec 输出的 Annex-B 裸 H.264 直接写进响应体。
 * 没有 TS 分包、没有 188 字节缓冲，从结构上杜绝越界崩溃。
 * 支持多客户端；写失败立即摘除；队列满时丢最旧帧，不阻塞编码器。
 */
public class H264Server {
    private static final String TAG = "H264Server";

    private static final byte[] HEADER = (
            "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: video/h264\r\n"
                    + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                    + "Pragma: no-cache\r\n"
                    + "Connection: close\r\n"
                    + "\r\n").getBytes(StandardCharsets.US_ASCII);

    private static final class Client {
        final Socket socket;
        final OutputStream out;
        volatile boolean dead;

        Client(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }
    }

    private final ServerSocket listener;
    private final List<Client> clients = new CopyOnWriteArrayList<>();
    private static final int QUEUE_SIZE = 4;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(QUEUE_SIZE);
    private final Thread acceptThread;
    private final Thread dispatchThread;
    private volatile byte[] codecConfig;
    private volatile Runnable keyFrameRequester;
    private volatile boolean running = true;

    H264Server(int port) throws IOException {
        listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress("0.0.0.0", port), 16);

        acceptThread = new Thread(this::acceptLoop, "h264-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();

        dispatchThread = new Thread(this::dispatchLoop, "h264-dispatch");
        dispatchThread.setDaemon(true);
        dispatchThread.start();
    }

    void setCodecConfig(byte[] config) {
        codecConfig = config;
    }

    void setKeyFrameRequester(Runnable requester) {
        keyFrameRequester = requester;
    }

    int clientCount() {
        int n = 0;
        for (Client c : clients) {
            if (!c.dead) n++;
        }
        return n;
    }

    void offer(byte[] frame) {
        // 没有客户端时不缓存：否则 OBS 启动前的几秒画面会全部积压，连上后从旧帧开始播。
        if (clients.isEmpty()) return;
        if (!queue.offer(frame)) {
            queue.poll();
            queue.offer(frame);
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = listener.accept();
                Thread t = new Thread(() -> handle(socket), "h264-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) Log.e(TAG, "accept", e);
            }
        }
    }

    private void handle(Socket socket) {
        Client client = null;
        try {
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            skipHeaders(in);

            OutputStream out = socket.getOutputStream();
            out.write(HEADER);
            byte[] config = codecConfig;
            if (config != null) {
                out.write(config);
            }
            out.flush();

            // 新客户端从当前时刻开始，清掉上一轮积压；并请求编码器立刻补一个关键帧。
            queue.clear();
            client = new Client(socket, out);
            clients.add(client);
            Runnable requester = keyFrameRequester;
            if (requester != null) {
                try { requester.run(); } catch (Exception e) {
                    Log.w(TAG, "request key frame failed", e);
                }
            }

            // 阻塞在此，直到对端关闭连接（或 dispatch 写失败关闭 socket）
            while (running && !client.dead) {
                if (in.read() == -1) break;
            }
        } catch (IOException e) {
            // 客户端断开，正常路径
        } finally {
            if (client != null) markDead(client);
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void dispatchLoop() {
        while (running) {
            try {
                byte[] frame = queue.take();
                for (Client c : clients) {
                    if (c.dead) continue;
                    try {
                        c.out.write(frame);
                        c.out.flush();
                    } catch (IOException e) {
                        markDead(c);
                    }
                }
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void markDead(Client c) {
        c.dead = true;
        clients.remove(c);
        try { c.socket.close(); } catch (IOException ignored) {}
    }

    /** 逐字节读到 HTTP 头部结束（\r\n\r\n），避免 BufferedReader 预读影响连接检测。 */
    private static void skipHeaders(InputStream in) throws IOException {
        int matched = 0;
        while (true) {
            int ch = in.read();
            if (ch == -1) throw new IOException("connection closed before headers");
            if (ch == '\r') {
                matched = (matched == 2) ? 3 : 1;
            } else if (ch == '\n') {
                if (matched == 3) return;
                matched = (matched == 1) ? 2 : 0;
            } else {
                matched = 0;
            }
        }
    }

    void close() {
        if (!running) return;
        running = false;
        try { listener.close(); } catch (IOException ignored) {}
        for (Client c : clients) markDead(c);
        queue.clear();
        // 唤醒阻塞在 listener.accept() / queue.take() 的线程，保证反复启停不残留线程与端口
        try { dispatchThread.interrupt(); } catch (Exception ignored) {}
        try { acceptThread.interrupt(); } catch (Exception ignored) {}
    }
}
