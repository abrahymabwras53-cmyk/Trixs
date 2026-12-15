package com.trix.sharaka;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** خادم صغير: يقدّم ملفات اللعبة وينقل الرسائل بين الهواتف. */
public class Server {
    public interface Files { InputStream open(String name) throws IOException; }

    private static final class Node {
        final BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        volatile boolean dead;
    }

    private final Files files;
    private final Map<String, Node> nodes = new ConcurrentHashMap<>();
    private final Map<String, String[]> links = new ConcurrentHashMap<>();

    public Server(Files files) { this.files = files; }

    public void start(int port) throws IOException {
        final ServerSocket ss = new ServerSocket(port);
        new Thread(() -> {
            while (true) {
                try {
                    Socket s = ss.accept();
                    new Thread(() -> serve(s)).start();
                } catch (IOException e) { return; }
            }
        }).start();
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("long line");
        }
        return b.toString("UTF-8");
    }

    private static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void reply(OutputStream out, String status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private boolean push(String id, String msg) {
        Node n = id == null ? null : nodes.get(id);
        if (n != null) n.queue.add(msg);
        return n != null;
    }

    private void serve(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String[] first = line(in).split(" ");
            if (first.length < 2) return;
            int length = 0;
            for (String h = line(in); !h.isEmpty(); h = line(in))
                if (h.toLowerCase(Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(h.substring(15).trim());
            String target = first[1];
            int q = target.indexOf('?');
            String path = q < 0 ? target : target.substring(0, q);
            Map<String, String> args = new HashMap<>();
            if (q >= 0)
                for (String pair : target.substring(q + 1).split("&")) {
                    int e = pair.indexOf('=');
                    if (e > 0) args.put(pair.substring(0, e), URLDecoder.decode(pair.substring(e + 1), "UTF-8"));
                }
            if (path.equals("/events")) events(args.get("id"), out);
            else if (path.equals("/msg") && first[0].equals("POST")) message(args, in, length, out);
            else {
                String name = path.equals("/") ? "index.html" : path.substring(1);
                if (!name.equals("index.html") && !name.equals("local.js")) {
                    reply(out, "404 Not Found", "text/plain", new byte[0]);
                    return;
                }
                try (InputStream f = files.open(name)) {
                    reply(out, "200 OK", (name.endsWith(".js") ? "text/javascript" : "text/html") + "; charset=utf-8", all(f));
                }
            }
        } catch (Exception ignored) {
            // هاتف انقطع أثناء الإرسال
        }
    }

    private void message(Map<String, String> a, InputStream in, int length, OutputStream out) throws IOException {
        if (length <= 0 || length > 1000000) return;
        byte[] body = new byte[length];
        new DataInputStream(in).readFully(body);
        String kind = a.get("kind"), cid = a.get("cid"), from = a.get("from"), to = a.get("to");
        if (kind == null || cid == null || from == null) return;
        if (kind.equals("open")) {
            if (to == null) return;
            links.put(cid, new String[]{from, to});
        } else {
            String[] l = links.get(cid);
            to = l == null ? null : (l[0].equals(from) ? l[1] : l[0]);
            if (kind.equals("close")) links.remove(cid);
        }
        boolean ok = push(to, new String(body, StandardCharsets.UTF_8));
        reply(out, ok ? "200 OK" : "404 Not Found", "text/plain", new byte[0]);
    }

    private void events(String id, OutputStream out) throws Exception {
        if (id == null) return;
        Node node = new Node();
        Node old = nodes.put(id, node);
        if (old != null) old.dead = true;
        try {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\n"
                    + "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\nretry: 1500\n\ndata: {\"kind\":\"ready\"}\n\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            while (!node.dead) {
                String m = node.queue.poll(3, TimeUnit.SECONDS);
                out.write((m == null ? ": .\n\n" : "data: " + m + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } finally {
            if (nodes.remove(id, node)) {
                for (Map.Entry<String, String[]> e : links.entrySet()) {
                    String[] l = e.getValue();
                    if (!l[0].equals(id) && !l[1].equals(id)) continue;
                    links.remove(e.getKey());
                    push(l[0].equals(id) ? l[1] : l[0], "{\"kind\":\"close\",\"cid\":\"" + e.getKey().replaceAll("[^a-z0-9]", "") + "\"}");
                }
            }
        }
    }
}
