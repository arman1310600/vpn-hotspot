package ir.vpnhotspot;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small DNS forwarder. It listens only on the hotspot address, sends upstream
 * queries through the VPN interface source address, and never falls back to
 * another interface. The query is deliberately kept simple (UDP upstream,
 * 4 KB max) which is enough for tethering.
 */
final class DnsForwarder {

    interface Log {
        void log(String message);
    }

    /** Clients are DNATed to this port so the system dnsmasq keeps port 53. */
    static final int LISTEN_PORT = 5353;
    private static final int UPSTREAM_PORT = 53;
    private static final int MAX_PACKET = 4096;
    private static final int UPSTREAM_TIMEOUT_MS = 1600;

    private final String apIp;
    private final InetAddress vpnSource;
    private final List<InetAddress> upstreams = new ArrayList<>();
    private final Log log;
    private final List<DatagramSocket> udpSockets = new ArrayList<>();
    private final List<ServerSocket> tcpSockets = new ArrayList<>();
    private final ThreadPoolExecutor workers;
    private final AtomicInteger inFlight = new AtomicInteger();
    private volatile boolean running = true;
    private String lastError = "";
    private long lastErrorAt = 0L;

    DnsForwarder(String apIp, String vpnIp, List<String> upstreamIps, Log log) throws Exception {
        this.apIp = apIp;
        this.log = log;
        this.vpnSource = InetAddress.getByName(vpnIp);
        for (String upstream : upstreamIps) {
            upstreams.add(InetAddress.getByName(upstream));
        }
        if (upstreams.isEmpty()) {
            upstreams.add(InetAddress.getByName("1.1.1.1"));
        }
        workers = new ThreadPoolExecutor(8, 48, 45, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(192),
                runnable -> {
                    Thread thread = new Thread(runnable, "dns-worker");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    void start() throws Exception {
        try {
            bindOn(apIp);
        } catch (Exception e) {
            stop();
            throw e;
        }
        log.log("DNS proxy فعال شد: " + apIp + ":" + LISTEN_PORT + " ← " + upstreams);
    }

    private void bindOn(String address) throws Exception {
        InetAddress bind = InetAddress.getByName(address);

        DatagramSocket udp = new DatagramSocket(null);
        udp.setReuseAddress(true);
        udp.bind(new InetSocketAddress(bind, LISTEN_PORT));
        udpSockets.add(udp);
        Thread udpThread = new Thread(() -> udpLoop(udp), "dns-udp-" + address);
        udpThread.setDaemon(true);
        udpThread.start();

        ServerSocket tcp = new ServerSocket();
        tcp.setReuseAddress(true);
        tcp.bind(new InetSocketAddress(bind, LISTEN_PORT), 32);
        tcpSockets.add(tcp);
        Thread tcpThread = new Thread(() -> tcpLoop(tcp), "dns-tcp-" + address);
        tcpThread.setDaemon(true);
        tcpThread.start();
    }

    private void udpLoop(DatagramSocket socket) {
        byte[] buffer = new byte[MAX_PACKET];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                if (packet.getLength() < 12) {
                    continue;
                }
                byte[] query = Arrays.copyOf(packet.getData(), packet.getLength());
                InetAddress clientAddress = packet.getAddress();
                int clientPort = packet.getPort();
                submit(() -> {
                    byte[] answer = resolve(query);
                    if (answer != null && running) {
                        try {
                            socket.send(new DatagramPacket(answer, answer.length, clientAddress, clientPort));
                        } catch (Exception e) {
                            noteError("ارسال پاسخ DNS: " + e.getMessage());
                        }
                    }
                });
            } catch (SocketException closed) {
                return;
            } catch (Exception e) {
                if (running) {
                    noteError("دریافت DNS: " + e.getMessage());
                }
            }
        }
    }

    private void tcpLoop(ServerSocket server) {
        while (running) {
            try {
                Socket client = server.accept();
                submit(() -> handleTcp(client));
            } catch (SocketException closed) {
                return;
            } catch (Exception e) {
                if (running) {
                    noteError("پذیرش DNS/TCP: " + e.getMessage());
                }
            }
        }
    }

    private void submit(Runnable task) {
        if (inFlight.incrementAndGet() > 128) {
            inFlight.decrementAndGet();
            return;
        }
        try {
            workers.execute(() -> {
                try {
                    task.run();
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException e) {
            inFlight.decrementAndGet();
            noteError("صف DNS پر است");
        }
    }

    private void handleTcp(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(15000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            while (running) {
                int length;
                try {
                    length = in.readUnsignedShort();
                } catch (Exception end) {
                    return;
                }
                if (length < 12 || length > MAX_PACKET) {
                    return;
                }
                byte[] query = new byte[length];
                in.readFully(query);
                byte[] answer = resolve(query);
                if (answer == null) {
                    return;
                }
                out.writeShort(answer.length);
                out.write(answer);
                out.flush();
            }
        } catch (Exception e) {
            noteError("DNS/TCP: " + e.getMessage());
        }
    }

    private byte[] resolve(byte[] query) {
        if (query.length < 13 || (query[2] & 0x80) != 0) {
            return null;
        }
        byte[] upstreamQuery = query.clone();
        upstreamQuery[0] = 0;
        upstreamQuery[1] = 0;
        for (InetAddress upstream : upstreams) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    byte[] answer = exchangeUdp(upstream, upstreamQuery);
                    if (answer != null && answer.length >= 12 && (answer[2] & 0x80) != 0) {
                        answer[0] = query[0];
                        answer[1] = query[1];
                        return answer.length > MAX_PACKET ? servFail(query) : answer;
                    }
                } catch (Exception e) {
                    noteError("upstream " + upstream.getHostAddress() + ": " + e.getMessage());
                }
            }
        }
        return servFail(query);
    }

    private byte[] exchangeUdp(InetAddress upstream, byte[] query) throws Exception {
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(vpnSource, 0))) {
            socket.setSoTimeout(UPSTREAM_TIMEOUT_MS);
            socket.connect(upstream, UPSTREAM_PORT);
            socket.send(new DatagramPacket(query, query.length));
            byte[] buffer = new byte[MAX_PACKET];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            return Arrays.copyOf(packet.getData(), packet.getLength());
        }
    }

    private byte[] servFail(byte[] query) {
        if (query.length < 12) {
            return null;
        }
        byte[] answer = Arrays.copyOf(query, Math.min(query.length, 512));
        answer[2] = (byte) ((answer[2] & 0x7f) | 0x80);
        answer[3] = (byte) ((answer[3] & 0xf0) | 0x02);
        answer[6] = 0;
        answer[7] = 0;
        answer[8] = 0;
        answer[9] = 0;
        answer[10] = 0;
        answer[11] = 0;
        return answer;
    }

    private synchronized void noteError(String message) {
        long now = System.currentTimeMillis();
        if (message.equals(lastError) && now - lastErrorAt < 5000) {
            return;
        }
        lastError = message;
        lastErrorAt = now;
        log.log("DNS: " + message);
    }

    void stop() {
        running = false;
        for (DatagramSocket socket : udpSockets) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
        for (ServerSocket socket : tcpSockets) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
        workers.shutdownNow();
        udpSockets.clear();
        tcpSockets.clear();
    }
}
