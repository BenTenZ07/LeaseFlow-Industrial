package com.leaseflow;

import com.leaseflow.network.SensorServer;
import com.leaseflow.sensors.SensorClient;
import com.leaseflow.api.MonitoringApi;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LeaseFlowApplication {

    public static void main(String[] args) throws Exception {

        System.out.println("""

        ==========================================
             LEASEFLOW INDUSTRIAL 3.0
          Industrial Sensor Coordination Platform
        ==========================================
        """);

        SensorServer server = new SensorServer();
        server.start();

        MonitoringApi api = new MonitoringApi(server);
        api.start();

        ExecutorService clients = Executors.newFixedThreadPool(3);

        clients.submit(new SensorClient("TEMP-01", "TEMPERATURE"));
        clients.submit(new SensorClient("PRES-01", "PRESSURE"));
        clients.submit(new SensorClient("VIB-01", "VIBRATION"));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n[SHUTDOWN] Stopping LeaseFlow...");
            clients.shutdownNow();
            api.stop();
            server.stop();
        }));

        System.out.println("[SYSTEM] All services started.");
    }
}
