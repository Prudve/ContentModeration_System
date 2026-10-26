package com.conmod.discord.service;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages Server-Sent Events (SSE) connections to broadcast real-time events to all connected Discord web clients.
 */
public class EventBroadcaster {
    private final List<ClientConnection> clients = new CopyOnWriteArrayList<>();

    private static class ClientConnection {
        final HttpExchange exchange;
        final OutputStream os;

        ClientConnection(HttpExchange exchange, OutputStream os) {
            this.exchange = exchange;
            this.os = os;
        }
    }

    public void addClient(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.sendResponseHeaders(200, 0); // Chunked transfer

        OutputStream os = exchange.getResponseBody();
        ClientConnection client = new ClientConnection(exchange, os);
        clients.add(client);

        // Send initial connect greeting
        sendToClient(client, "connected", "{\"status\":\"ready\",\"clients\":" + clients.size() + "}");
    }

    public synchronized void broadcast(String eventType, String jsonData) {
        List<ClientConnection> deadClients = new java.util.ArrayList<>();
        for (ClientConnection client : clients) {
            boolean success = sendToClient(client, eventType, jsonData);
            if (!success) {
                deadClients.add(client);
            }
        }
        clients.removeAll(deadClients);
    }

    private boolean sendToClient(ClientConnection client, String eventType, String jsonData) {
        try {
            String payload = "event: " + eventType + "\n" +
                             "data: " + jsonData + "\n\n";
            client.os.write(payload.getBytes(StandardCharsets.UTF_8));
            client.os.flush();
            return true;
        } catch (IOException e) {
            try {
                client.exchange.close();
            } catch (Exception ignored) {}
            return false;
        }
    }

    public int getActiveClientCount() {
        return clients.size();
    }
}
