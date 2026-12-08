package com.leaseflow.api;

import com.leaseflow.network.SensorServer;
import com.leaseflow.network.SensorServer.Sensor;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.io.IOException;

public class MonitoringApi {
    private final SensorServer server;
    private HttpServer http;

    public MonitoringApi(SensorServer server) {
        this.server = server;
    }

    public void start() throws Exception {
        http = HttpServer.create(new InetSocketAddress(8081), 0);

        http.createContext("/api/status", exchange -> {
            String json = "{\"application\":\"LeaseFlow Industrial\","
                + "\"status\":\"RUNNING\","
                + "\"activeSensors\":" + server.getSensors().size()
                + ",\"leaseDurationSeconds\":120}";
            respond(exchange, 200, json);
        });

        http.createContext("/api/sensors", exchange -> {
            StringBuilder json = new StringBuilder("[");
            boolean first = true;

            for (Sensor s : server.getSensors()) {
                if (!first) json.append(",");
                first = false;

                json.append("{\"id\":\"").append(s.id)
                    .append("\",\"type\":\"").append(s.type)
                    .append("\",\"ip\":\"").append(s.ip)
                    .append("\",\"value\":").append(s.value)
                    .append(",\"status\":\"").append(s.status)
                    .append("\",\"alert\":\"").append(s.alert)
                    .append("\",\"paused\":").append(s.paused)
                    .append(",\"leaseRemaining\":").append(s.remainingSeconds())
                    .append("}");
            }

            json.append("]");
            respond(exchange, 200, json.toString());
        });

        http.createContext("/api/events", exchange ->
            respond(exchange, 200, "[" + String.join(",", server.getEvents()) + "]")
        );

        http.createContext("/api/control", exchange -> {
            if (exchange.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                exchange.getResponseHeaders().set("Access-Control-Allow-Methods",
                    "POST, OPTIONS");
                exchange.getResponseHeaders().set("Access-Control-Allow-Headers",
                    "Content-Type");
                respond(exchange, 204, "");
                return;
            }

            if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
                respond(exchange, 405, "{\"error\":\"Use POST\"}");
                return;
            }

            String body = new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8).trim();
            String[] parts = body.split("\\|");

            if (parts.length != 2 || parts[1].isBlank()) {
                respond(exchange, 400,
                    "{\"error\":\"Expected PAUSE|sensorId or RESUME|sensorId\"}");
                return;
            }

            boolean success;
            if (parts[0].equals("PAUSE")) {
                success = server.pauseSensor(parts[1]);
            } else if (parts[0].equals("RESUME")) {
                success = server.resumeSensor(parts[1]);
            } else {
                respond(exchange, 400, "{\"error\":\"Unknown command\"}");
                return;
            }

            if (!success) {
                respond(exchange, 404, "{\"error\":\"Sensor endpoint not found\"}");
                return;
            }

            respond(exchange, 200,
                "{\"success\":true,\"command\":\"" + parts[0]
                    + "\",\"sensor\":\"" + parts[1] + "\"}");
        });

        http.start();
        System.out.println("[API] Monitoring API available at http://localhost:8081");
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange,
                         int status, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");

        if (status == 204) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }

        exchange.sendResponseHeaders(status, data.length);
        try (var output = exchange.getResponseBody()) {
            output.write(data);
        }
    }

    public void stop() {
        if (http != null) http.stop(0);
    }
}
