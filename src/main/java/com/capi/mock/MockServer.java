package com.capi.mock;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MockServer {
    public static final int PORT = 3000;
    private static HttpServer runningServer;
    private final Map<String, Map<String, Object>> surveys = new ConcurrentHashMap<>();
    private final Map<String, String> idempotencyIndex = new ConcurrentHashMap<>();

    private static final String FORM_HTML = """
        <!DOCTYPE html>
        <html lang="en"><head><meta charset="UTF-8"><title>Dynamic CAPI Survey</title>
        <style>
          body { font-family: sans-serif; max-width: 600px; margin: 24px auto; }
          .hidden { display: none; } .field { margin-bottom: 16px; }
          .roster-card { border: 1px solid #ccc; padding: 12px; margin-bottom: 12px; }
        </style></head><body>
        <h1>Household Survey</h1>
        <form id="survey-form">
          <div class="field" data-testid="q-has-hobby"><p>Do you have a hobby?</p>
            <label><input type="radio" name="has_hobby" value="Yes" /> Yes</label>
            <label><input type="radio" name="has_hobby" value="No" /> No</label>
          </div>
          <div class="field hidden" id="hobby-wrapper" data-testid="q-hobby-details">
            <label for="hobby-input">What is your hobby?</label><br />
            <input type="text" id="hobby-input" name="hobby_name" data-testid="hobby-input" />
          </div><hr /><h2>Household Members (Repeating Roster)</h2>
          <div id="roster-container" data-testid="roster-container"></div>
          <button type="button" id="add-member-btn" data-testid="add-member-btn">+ Add Household Member</button>
          <br /><br /><button type="submit" data-testid="submit-btn">Submit Survey</button>
        </form><pre id="submission-output" data-testid="submission-output"></pre>
        <script>
          const hobbyRadios = document.querySelectorAll('input[name="has_hobby"]');
          const hobbyWrapper = document.getElementById('hobby-wrapper');
          const hobbyInput = document.getElementById('hobby-input');
          hobbyRadios.forEach(radio => radio.addEventListener('change', e => {
            if (e.target.value === 'Yes') { hobbyWrapper.classList.remove('hidden'); hobbyInput.required = true; }
            else { hobbyWrapper.classList.add('hidden'); hobbyInput.required = false; hobbyInput.value = ''; }
          }));
          let memberCount = 0;
          const rosterContainer = document.getElementById('roster-container');
          document.getElementById('add-member-btn').addEventListener('click', () => {
            memberCount++; const idx = memberCount;
            const card = document.createElement('div'); card.className = 'roster-card';
            card.dataset.testid = 'roster-member-' + idx;
            card.innerHTML = `
              <h3>Member #${idx}</h3>
              <div class="field"><label>Name: <input type="text" name="member_name_${idx}" data-testid="member-name-${idx}" /></label></div>
              <div class="field"><label>Age: <input type="number" name="member_age_${idx}" data-testid="member-age-${idx}" /></label></div>
              <div class="field hidden" data-testid="member-job-wrapper-${idx}">
                <label>Occupation: <input type="text" name="member_job_${idx}" data-testid="member-job-${idx}" /></label>
              </div>`;
            rosterContainer.appendChild(card);
            const ageInput = card.querySelector(`[data-testid="member-age-${idx}"]`);
            const jobWrapper = card.querySelector(`[data-testid="member-job-wrapper-${idx}"]`);
            const jobInput = card.querySelector(`[data-testid="member-job-${idx}"]`);
            ageInput.addEventListener('input', () => {
              if (Number(ageInput.value) >= 18) jobWrapper.classList.remove('hidden');
              else { jobWrapper.classList.add('hidden'); jobInput.value = ''; }
            });
          });
          document.getElementById('survey-form').addEventListener('submit', e => {
            e.preventDefault();
            const payload = Object.fromEntries(new FormData(e.target).entries());
            document.getElementById('submission-output').textContent = JSON.stringify(payload);
          });
        </script></body></html>
        """;

    public static void main(String[] args) throws IOException {
        new MockServer().start();
    }

    public void start() throws IOException {
        synchronized (MockServer.class) {
            if (runningServer != null) {
                return;
            }
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        synchronized (MockServer.class) {
            runningServer = server;
        }
        server.createContext("/health", exchange -> sendJson(exchange, 200, Map.of("status", "ok")));
        server.createContext("/reset", exchange -> {
            surveys.clear();
            idempotencyIndex.clear();
            sendJson(exchange, 200, Map.of("reset", true));
        });
        server.createContext("/surveys", exchange -> sendJson(exchange, 200,
            Map.of("count", surveys.size(), "records", surveys.values())));
        server.createContext("/form", exchange -> {
            byte[] body = FORM_HTML.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/sync-survey", this::syncSurvey);
        server.setExecutor(null);
        server.start();
        System.out.println("Mock server running at http://127.0.0.1:" + PORT);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
    }

    private void syncSurvey(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 404, Map.of("error", "NOT_FOUND"));
            return;
        }
        if ("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("x-simulate-overload"))) {
            sendJson(exchange, 429, Map.of("error", "TOO_MANY_REQUESTS",
                "message", "Sync queue saturated. Retry with jitter."),
                Map.of("Retry-After", "30"));
            return;
        }
        JsonValue payload;
        try {
            payload = JsonValue.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            sendJson(exchange, 400, Map.of("error", "INVALID_JSON"));
            return;
        }
        String idempotencyKey = payload.text("idempotency_key");
        String deviceId = payload.text("device_id");
        String workerId = payload.text("worker_id");
        String localEntityId = payload.text("local_entity_id");
        String entityName = payload.text("entity_name");
        if (isBlank(idempotencyKey) || isBlank(deviceId) || isBlank(workerId)
                || isBlank(localEntityId) || isBlank(entityName)) {
            sendJson(exchange, 400, Map.of("error", "VALIDATION_ERROR",
                "message", "Missing required sync metadata fields."));
            return;
        }
        if (idempotencyIndex.containsKey(idempotencyKey)) {
            String existingId = idempotencyIndex.get(idempotencyKey);
            sendJson(exchange, 200, Map.of("status", "ALREADY_SYNCED",
                "server_id", existingId, "record", surveys.get(existingId)));
            return;
        }

        String villageId = payload.text("village_id");
        List<Map<String, Object>> duplicates = surveys.values().stream()
            .filter(record -> safeEquals(record.get("village_id"), villageId)
                && record.get("entity_name") != null
                && record.get("entity_name").toString().equalsIgnoreCase(entityName)
                && !safeEquals(record.get("device_id"), deviceId))
            .toList();

        String serverId = UUID.randomUUID().toString();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("server_id", serverId);
        record.put("composite_client_key", deviceId + "::" + localEntityId);
        record.put("idempotency_key", idempotencyKey);
        record.put("device_id", deviceId);
        record.put("worker_id", workerId);
        record.put("local_entity_id", localEntityId);
        record.put("village_id", villageId);
        record.put("entity_name", entityName);
        record.put("captured_at", payload.text("captured_at"));
        record.put("answers", payload.object("answers"));
        record.put("duplicate_review_flag", !duplicates.isEmpty());
        record.put("linked_duplicate_server_ids", duplicates.stream()
            .map(d -> d.get("server_id")).toList());
        record.put("synced_at", Instant.now().toString());
        surveys.put(serverId, record);
        idempotencyIndex.put(idempotencyKey, serverId);
        sendJson(exchange, 201, Map.of("status", "CREATED", "server_id", serverId,
            "duplicate_review_flag", record.get("duplicate_review_flag")));
    }

    private static boolean safeEquals(Object left, Object right) {
        return left != null && right != null && left.toString().equals(right.toString());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        sendJson(exchange, status, body, Map.of());
    }

    private static void sendJson(HttpExchange exchange, int status, Object body,
                                 Map<String, String> headers) throws IOException {
        String json = JsonValue.stringify(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        headers.forEach((key, value) -> exchange.getResponseHeaders().set(key, value));
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
