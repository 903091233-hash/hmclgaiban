package org.jackhuang.hmcl.agent;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.lang.reflect.Method;

/// Multi-client broadcast server with async queue to decouple from game thread.
/// Packets are pushed into an unbounded queue and a dedicated consumer thread
/// writes them to all connected clients, preventing game-thread stalls.
public final class PacketSocket {
    private static volatile boolean running = true;
    private static final List<PrintWriter> clients = new CopyOnWriteArrayList<>();
    private static final BlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private static ServerSocket serverSocket;
    private static Thread consumerThread;

    public static void start(int port) {
        // Accept thread: listens for incoming clients
        Thread acceptThread = new Thread(() -> {
            try {
                serverSocket = new ServerSocket(port);
                serverSocket.setReuseAddress(true);
                System.out.println("[PacketAgent] Listening ::" + port);
                while (running) {
                    try {
                        Socket s = serverSocket.accept();
                        s.setTcpNoDelay(true);
                        PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                                s.getOutputStream(), "UTF-8"), true);
                        clients.add(pw);
                        System.out.println("[PacketAgent] +client (" + clients.size() + ")");
                        new Thread(() -> {
                            try {
                                BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                                String line;
                                while ((line = br.readLine()) != null) {
                                    CommandExecutor.execute(line);
                                }
                            } catch (Exception ignored) {}
                            clients.remove(pw);
                            try { pw.close(); } catch (Exception ignored) {}
                            try { s.close(); } catch (Exception ignored) {}
                            System.out.println("[PacketAgent] -client (" + clients.size() + ")");
                        }, "pkt-client").start();
                    } catch (IOException e) {
                        if (running) {
                            System.out.println("[PacketAgent] accept: " + e.getMessage());
                        }
                    }
                }
            } catch (IOException e) {
                if (running) {
                    System.err.println("[PacketAgent] " + e.getMessage());
                }
            }
        }, "PacketAgent");
        acceptThread.setDaemon(true);
        acceptThread.start();

        // Consumer thread: drains queue and writes to all clients asynchronously
        consumerThread = new Thread(() -> {
            while (running) {
                try {
                    String json = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (json != null) {
                        for (PrintWriter c : clients) {
                            try {
                                c.println(json);
                                if (c.checkError()) {
                                    clients.remove(c);
                                }
                            } catch (Exception e) {
                                clients.remove(c);
                            }
                        }
                    }
                    // Drain remaining items without blocking between each
                    while ((json = queue.poll()) != null) {
                        for (PrintWriter c : clients) {
                            try {
                                c.println(json);
                                if (c.checkError()) {
                                    clients.remove(c);
                                }
                            } catch (Exception e) {
                                clients.remove(c);
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            // Drain remaining queue on shutdown
            String json;
            while ((json = queue.poll()) != null) {
                for (PrintWriter c : clients) {
                    try { c.println(json); } catch (Exception ignored) {}
                }
            }
        }, "PacketAgent-consumer");
        consumerThread.setDaemon(true);
        consumerThread.start();
    }

    /// Non-blocking push. Called from the game (Netty) thread.
    /// Returns immediately; the consumer thread handles actual I/O.
    public static void forward(String json) {
        if (json == null) return;
        queue.offer(json);
    }

    public static void stop() {
        running = false;
        consumerThread.interrupt();
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}
    }
}
