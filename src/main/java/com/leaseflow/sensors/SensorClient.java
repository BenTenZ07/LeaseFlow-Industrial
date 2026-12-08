package com.leaseflow.sensors;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Random;

public class SensorClient implements Runnable {
    private final String id, type;
    private final Random random = new Random();

    private volatile boolean running = true;
    private volatile boolean paused;
    private volatile String assignedIP = "UNASSIGNED";

    public SensorClient(String id, String type) {
        this.id = id;
        this.type = type;
    }

    @Override
    public void run() {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(500);
            InetAddress server = InetAddress.getLoopbackAddress();

            send(socket, server, "HELLO|" + id + "|" + type);
            System.out.println("[SENSOR] Started " + id);

            long lastSend = 0;

            while (running) {
                long now = System.currentTimeMillis();

                if (!paused && now - lastSend >= 2000) {
                    double reading = generateReading();
                    send(socket, server,
                        "TELEMETRY|" + id + "|" + type + "|" + reading);
                    lastSend = now;
                }

                try {
                    byte[] buffer = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);

                    String message = new String(packet.getData(), 0,
                        packet.getLength(), StandardCharsets.UTF_8);

                    handleMessage(message, socket, server);
                } catch (SocketTimeoutException ignored) {
                }
            }
        } catch (Exception e) {
            if (running) System.err.println("[SENSOR] " + id + ": " + e.getMessage());
        }
    }

    private double generateReading() {
        return switch (type) {
            case "TEMPERATURE" -> 65 + random.nextDouble() * 12;
            case "PRESSURE" -> 90 + random.nextDouble() * 20;
            case "VIBRATION" -> 2 + random.nextDouble() * 4;
            default -> 0;
        };
    }

    private void handleMessage(String message, DatagramSocket socket,
                               InetAddress server) throws Exception {
        String[] p = message.split("\\|");

        if (p.length >= 4 && p[0].equals("ASSIGNED")) {
            assignedIP = p[2];
            System.out.println("[IPAM] " + id + " received IP " + assignedIP);
            return;
        }

        if (p.length >= 2 && p[0].equals("PAUSE") && p[1].equals(id)) {
            paused = true;
            System.out.println("[SENSOR] " + id + " paused by controller");
            return;
        }

        if (p.length >= 2 && p[0].equals("RESUME") && p[1].equals(id)) {
            paused = false;
            send(socket, server, "HELLO|" + id + "|" + type);
            System.out.println("[SENSOR] " + id + " resuming registration");
            return;
        }

        if (p.length >= 6 && p[0].equals("COORD") &&
            !p[1].equals(id) && !paused) {
            try {
                System.out.printf(
                    "[COORDINATION] %s received %s reading from %s: %.2f [%s]%n",
                    id, p[2], p[1], Double.parseDouble(p[3]), p[4]
                );
                send(socket, server, "COORD_ACK|" + id + "|" + p[1]);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private void send(DatagramSocket socket, InetAddress server, String message)
        throws Exception {
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(data, data.length, server, 6767));
    }

    public void stop() {
        running = false;
    }
}
