package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end test covering REST auth/rooms and a real STOMP-over-WebSocket conversation
 * using the JDK WebSocket client (the same protocol the browser frontend uses).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ChatEndToEndTests {

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void usersCanRegisterCreateJoinAndChatInRealTime() throws Exception {
        // ---------- accounts ----------
        JsonNode aliceAuth = jsonRequest("POST", "/api/auth/register", null,
                "{\"username\":\"Alice\",\"password\":\"secret1\",\"displayName\":\"Alice\"}", 201);
        String aliceToken = aliceAuth.get("token").asText();
        assertThat(aliceAuth.get("user").get("username").asText()).isEqualTo("alice");
        assertThat(aliceToken).isNotBlank();

        String bobToken = jsonRequest("POST", "/api/auth/register", null,
                "{\"username\":\"bob\",\"password\":\"secret2\",\"displayName\":\"Bob\"}", 201)
                .get("token").asText();

        assertThat(send("POST", "/api/auth/register", null,
                "{\"username\":\"alice\",\"password\":\"other-secret\"}").statusCode()).isEqualTo(409);
        assertThat(send("POST", "/api/auth/register", null,
                "{\"username\":\"x\",\"password\":\"123\"}").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/api/auth/login", null,
                "{\"username\":\"alice\",\"password\":\"wrong-password\"}").statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/rooms", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/rooms", "not-a-real-token", null).statusCode()).isEqualTo(401);
        assertThat(jsonRequest("POST", "/api/auth/login", null,
                "{\"username\":\"alice\",\"password\":\"secret1\"}", 200).get("token").asText()).isNotBlank();

        // ---------- rooms ----------
        JsonNode room = jsonRequest("POST", "/api/rooms", aliceToken,
                "{\"name\":\"general\",\"description\":\"The lobby\"}", 201);
        long roomId = room.get("id").asLong();
        assertThat(room.get("joined").asBoolean()).isTrue();
        assertThat(room.get("memberCount").asLong()).isEqualTo(1);
        assertThat(send("POST", "/api/rooms", aliceToken, "{\"name\":\"general\"}").statusCode()).isEqualTo(409);

        JsonNode bobRoomView = jsonRequest("GET", "/api/rooms", bobToken, null, 200);
        assertThat(bobRoomView.get(0).get("joined").asBoolean()).isFalse();

        // Non-members cannot read history.
        assertThat(send("GET", "/api/rooms/" + roomId + "/messages", bobToken, null).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/api/rooms/" + roomId + "/messages", aliceToken, null).statusCode()).isEqualTo(200);

        JsonNode joined = jsonRequest("POST", "/api/rooms/" + roomId + "/join", bobToken, null, 200);
        assertThat(joined.get("joined").asBoolean()).isTrue();
        assertThat(joined.get("memberCount").asLong()).isEqualTo(2);

        // ---------- real-time messaging ----------
        TestStompClient aliceWs = TestStompClient.connect(port, aliceToken);
        TestStompClient bobWs = TestStompClient.connect(port, bobToken);
        try {
            aliceWs.sendFrame("SUBSCRIBE\nid:err-0\ndestination:/user/queue/errors\nack:auto\n\n\0");
            bobWs.sendFrame("SUBSCRIBE\nid:err-0\ndestination:/user/queue/errors\nack:auto\n\n\0");
            aliceWs.sendFrame("SUBSCRIBE\nid:sub-0\ndestination:/topic/rooms/" + roomId + "\nack:auto\n\n\0");
            // The simple broker does not acknowledge SUBSCRIBE with a RECEIPT, so give it a moment to register.
            Thread.sleep(750);

            bobWs.sendFrame("SEND\ndestination:/app/rooms/" + roomId + "/send"
                    + "\ncontent-type:application/json\n\n{\"content\":\"Hello from Bob\"}\0");
            String frame = aliceWs.awaitFrame("MESSAGE", 5);
            assertThat(frame).as("broadcast MESSAGE frame (alice received=%s, bob received=%s)",
                    aliceWs.received(), bobWs.received()).isNotNull();

            String body = frame.substring(frame.indexOf("\n\n") + 2);
            JsonNode message = json.readTree(body);
            assertThat(message.get("content").asText()).isEqualTo("Hello from Bob");
            assertThat(message.get("senderUsername").asText()).isEqualTo("bob");
            assertThat(message.get("senderDisplayName").asText()).isEqualTo("Bob");
            assertThat(message.get("roomId").asLong()).isEqualTo(roomId);
            assertThat(message.get("sentAt").asText()).isNotBlank();

            JsonNode history = jsonRequest("GET", "/api/rooms/" + roomId + "/messages?limit=10", bobToken, null, 200);
            assertThat(history.size()).isEqualTo(1);
            assertThat(history.get(0).get("content").asText()).isEqualTo("Hello from Bob");

            // A non-member cannot subscribe to the room topic.
            String charlieToken = jsonRequest("POST", "/api/auth/register", null,
                    "{\"username\":\"charlie\",\"password\":\"secret3\"}", 201).get("token").asText();
            TestStompClient charlieWs = TestStompClient.connect(port, charlieToken);
            try {
                charlieWs.sendFrame("SUBSCRIBE\nid:sub-0\ndestination:/topic/rooms/" + roomId + "\nack:auto\n\n\0");
                String error = charlieWs.awaitFrame("ERROR", 5);
                assertThat(error).as("ERROR frame for non-member subscription (charlie received=%s)",
                        charlieWs.received()).isNotNull();
                assertThat(error.toLowerCase()).contains("join the room");
            } finally {
                charlieWs.close();
            }
        } finally {
            aliceWs.close();
            bobWs.close();
        }
    }

    @Test
    void websocketConnectRequiresValidToken() throws Exception {
        TestStompClient ws = TestStompClient.open(port);
        try {
            ws.sendFrame("CONNECT\naccept-version:1.2\nhost:localhost\nAuthorization:Bearer not-a-valid-token\n\n\0");
            String error = ws.awaitFrame("ERROR", 5);
            assertThat(error).as("ERROR frame for invalid token").isNotNull();
            assertThat(error.toLowerCase()).contains("token");
        } finally {
            ws.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body);
        return http.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode jsonRequest(String method, String path, String token, String body, int expectedStatus) throws Exception {
        HttpResponse<String> response = send(method, path, token, body);
        assertThat(response.statusCode()).as(method + " " + path + " -> " + response.body()).isEqualTo(expectedStatus);
        return json.readTree(response.body());
    }

    /**
     * Minimal STOMP 1.2 client over the JDK WebSocket, mirroring the browser frontend.
     */
    private static final class TestStompClient implements WebSocket.Listener {

        private final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        private final java.util.List<String> received = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final StringBuilder partial = new StringBuilder();
        private final StringBuilder pending = new StringBuilder();
        private WebSocket webSocket;

        java.util.List<String> received() {
            return received;
        }

        static TestStompClient open(int port) throws Exception {
            TestStompClient client = new TestStompClient();
            client.webSocket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .subprotocols("v12.stomp")
                    .buildAsync(URI.create("ws://localhost:" + port + "/ws"), client)
                    .get(5, TimeUnit.SECONDS);
            return client;
        }

        static TestStompClient connect(int port, String token) throws Exception {
            TestStompClient client = open(port);
            client.sendFrame("CONNECT\naccept-version:1.2\nhost:localhost\nAuthorization:Bearer " + token + "\n\n\0");
            String connected = client.awaitFrame("CONNECTED", 5);
            if (connected == null) {
                client.close();
                throw new AssertionError("STOMP CONNECT did not receive a CONNECTED frame");
            }
            return client;
        }

        void sendFrame(String frame) {
            webSocket.sendText(frame, true).join();
        }

        String awaitFrame(String command, long timeoutSeconds) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return null;
                }
                String frame = frames.poll(remaining, TimeUnit.NANOSECONDS);
                if (frame == null) {
                    return null;
                }
                String normalized = frame.replaceFirst("^\\n+", "");
                if (normalized.startsWith(command + "\n") || normalized.equals(command)) {
                    return normalized;
                }
            }
        }

        void close() {
            try {
                webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // best effort
            }
            webSocket.abort();
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                pending.append(partial);
                partial.setLength(0);
                int index;
                while ((index = pending.indexOf("\0")) >= 0) {
                    String frame = pending.substring(0, index);
                    frames.add(frame);
                    received.add(frame);
                    pending.delete(0, index + 1);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            // The test assertions on missing frames will surface connection problems.
        }
    }
}
