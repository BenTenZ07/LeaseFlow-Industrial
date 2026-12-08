package com.leaseflow.network;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public class SensorServer {
    public static final int PORT = 6767;
    public static final long LEASE_MS = 120_000;
    private static final long TELEMETRY_FRESH_MS = 10_000;

    public static class Sensor {
        public final String id, type, ip;
        public volatile double value;
        public volatile long lastSeen, lastTelemetryAt;
        public volatile String status = "NORMAL", alert = "None";
        public volatile boolean paused;

        Sensor(String id, String type, String ip) {
            this.id = id;
            this.type = type;
            this.ip = ip;
            long now = System.currentTimeMillis();
            lastSeen = now;
            lastTelemetryAt = now;
        }

        public long remainingSeconds() {
            return Math.max(0, (LEASE_MS -
                (System.currentTimeMillis() - lastSeen)) / 1000);
        }
    }

    private final Map<String, Sensor> sensors = new ConcurrentHashMap<>();
    private final Map<String, InetSocketAddress> clients = new ConcurrentHashMap<>();
    private final List<String> events = new CopyOnWriteArrayList<>();

    private DatagramSocket socket;
    private ScheduledExecutorService scheduler;
    private volatile boolean running = true;

    public void start() throws Exception {
        socket = new DatagramSocket(PORT);
        System.out.println("[NETWORK] UDP sensor server listening on " + PORT);

        Thread receiver = new Thread(this::receiveLoop, "sensor-udp-server");
        receiver.setDaemon(true);
        receiver.start();

        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(this::expireLeases, 1, 1, TimeUnit.SECONDS);
    }

    private void receiveLoop() {
        byte[] buffer = new byte[2048];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String message = new String(packet.getData(), 0,
                    packet.getLength(), StandardCharsets.UTF_8);
                InetSocketAddress address =
                    new InetSocketAddress(packet.getAddress(), packet.getPort());
                process(message, address);
            } catch (Exception e) {
                if (running) System.err.println("[NETWORK] " + e.getMessage());
            }
        }
    }

    private synchronized void process(String message, InetSocketAddress address) {
        String[] p = message.split("\\|");
        if (p.length < 2 || p[1].isBlank() || p[1].length() > 32) return;

        String command = p[0], id = p[1];

        if (command.equals("HELLO") && p.length >= 3) {
            register(id, p[2], address);
            return;
        }

        if (command.equals("TELEMETRY") && p.length >= 4) {
            try {
                double value = Double.parseDouble(p[3]);
                if (!Double.isFinite(value)) return;

                Sensor s = sensors.get(id);
                if (s == null || s.paused || !s.type.equals(p[2])) return;

                clients.put(id, address);
                s.value = value;
                s.lastTelemetryAt = System.currentTimeMillis();

                evaluate(s);
                coordinate(s);
            } catch (NumberFormatException e) {
                System.out.println("[SECURITY] Invalid telemetry from " + id);
            }
            return;
        }

        if (command.equals("COORD_ACK") && p.length >= 3) {
            acknowledge(id, p[2]);
        }
    }

    private void register(String id, String type, InetSocketAddress address) {
        if (!Set.of("TEMPERATURE", "PRESSURE", "VIBRATION").contains(type)) return;

        Sensor existing = sensors.get(id);
        if (existing != null) {
            if (!existing.type.equals(type)) return;
            existing.paused = false;
            existing.lastSeen = System.currentTimeMillis();
            existing.lastTelemetryAt = existing.lastSeen;
            clients.put(id, address);
            send(address, "ASSIGNED|" + id + "|" + existing.ip + "|" + LEASE_MS);
            addEvent("SENSOR_RESUMED", id + " rejoined with " + existing.ip);
            return;
        }

        String ip = allocateIP();
        if (ip == null) {
            send(address, "REJECTED|" + id + "|POOL_EXHAUSTED");
            return;
        }

        Sensor sensor = new Sensor(id, type, ip);
        sensors.put(id, sensor);
        clients.put(id, address);
        addEvent("SENSOR_REGISTERED", id + " assigned " + ip);
        send(address, "ASSIGNED|" + id + "|" + ip + "|" + LEASE_MS);
        System.out.println("[IPAM] " + id + " registered at " + ip);
    }

    private String allocateIP() {
        Set<String> used = new HashSet<>();
        for (Sensor s : sensors.values()) used.add(s.ip);
        for (int i = 100; i <= 149; i++) {
            String candidate = "192.168.10." + i;
            if (!used.contains(candidate)) return candidate;
        }
        return null;
    }

    private void evaluate(Sensor s) {
        String previous = s.status;
        double limit = switch (s.type) {
            case "TEMPERATURE" -> 80.0;
            case "PRESSURE" -> 120.0;
            case "VIBRATION" -> 8.0;
            default -> Double.MAX_VALUE;
        };

        s.status = s.value > limit ? "ALERT" : "NORMAL";
        s.alert = s.status.equals("ALERT")
            ? s.type + " exceeded threshold" : "None";

        if (!previous.equals(s.status)) {
            addEvent(s.status, s.id + ": " + s.alert);
            System.out.println("[ALERT] " + s.id + ": " + s.alert);
        }
    }

    private void coordinate(Sensor source) {
        String update = "COORD|" + source.id + "|" + source.type + "|"
            + source.value + "|" + source.status + "|" + source.ip;

        for (var entry : clients.entrySet()) {
            Sensor target = sensors.get(entry.getKey());
            if (target != null && !target.paused) send(entry.getValue(), update);
        }
    }

    private synchronized void acknowledge(String receiverId, String sourceId) {
        if (receiverId.equals(sourceId)) return;

        Sensor receiver = sensors.get(receiverId);
        Sensor source = sensors.get(sourceId);
        long now = System.currentTimeMillis();

        if (receiver == null || source == null ||
            receiver.paused || source.paused) return;

        if (now - receiver.lastTelemetryAt > TELEMETRY_FRESH_MS ||
            now - source.lastTelemetryAt > TELEMETRY_FRESH_MS) return;

        receiver.lastSeen = now;
        source.lastSeen = now;

        addEvent("COORDINATION_ACK",
            receiverId + " acknowledged " + sourceId + "; both leases renewed");
    }

    public synchronized boolean pauseSensor(String id) {
        Sensor s = sensors.get(id);
        InetSocketAddress address = clients.get(id);
        if (address == null) return false;

        if (s != null) s.paused = true;
        send(address, "PAUSE|" + id);
        addEvent("SENSOR_PAUSED", id + " telemetry and coordination paused");
        return true;
    }

    public synchronized boolean resumeSensor(String id) {
        InetSocketAddress address = clients.get(id);
        if (address == null) return false;

        send(address, "RESUME|" + id);
        addEvent("SENSOR_RESUME_REQUESTED", id + " asked to rejoin the network");
        return true;
    }

    private void send(InetSocketAddress address, String message) {
        try {
            byte[] data = message.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(data, data.length,
                address.getAddress(), address.getPort()));
        } catch (Exception e) {
            System.err.println("[NETWORK] Send failed: " + e.getMessage());
        }
    }

    private void expireLeases() {
        long now = System.currentTimeMillis();
        for (Sensor s : sensors.values()) {
            if (now - s.lastSeen >= LEASE_MS && sensors.remove(s.id, s)) {
                addEvent("LEASE_EXPIRED",
                    s.id + " lease expired; IP " + s.ip + " released");
                System.out.println("[LEASE] Expired " + s.id + " (" + s.ip + ")");
            }
        }
    }

    private void addEvent(String type, String message) {
        events.add(0, "{\"time\":\"" + Instant.now()
            + "\",\"type\":\"" + type + "\",\"message\":\""
            + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
        while (events.size() > 100) events.remove(events.size() - 1);
    }

    public List<Sensor> getSensors() {
        return new ArrayList<>(sensors.values());
    }

    public List<String> getEvents() {
        return new ArrayList<>(events);
    }

    public void stop() {
        running = false;
        if (scheduler != null) scheduler.shutdownNow();
        if (socket != null) socket.close();
    }
}
