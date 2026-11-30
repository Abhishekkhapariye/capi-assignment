package com.capi.api;

import com.capi.mock.MockServer;
import com.microsoft.playwright.APIRequest;
import com.microsoft.playwright.APIRequestContext;
import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.RequestOptions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class SyncSurveyTest {
    private static MockServer server;
    private static Thread serverThread;
    private static Playwright playwright;
    private static APIRequestContext request;
    private static final ExecutorService executor = Executors.newFixedThreadPool(2);

    @BeforeAll
    static void startServer() throws Exception {
        server = new MockServer();
        serverThread = new Thread(() -> {
            try {
                server.start();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        serverThread.start();
        Thread.sleep(300);
        playwright = Playwright.create();
        request = playwright.request().newContext(new APIRequest.NewContextOptions()
            .setBaseURL("http://127.0.0.1:" + MockServer.PORT));
    }

    @BeforeEach
    void reset() {
        request.post("/reset");
    }

    @AfterAll
    static void stop() {
        executor.shutdownNow();
        if (request != null) request.dispose();
        if (playwright != null) playwright.close();
    }

    @Test
    void concurrentSyncPreservesBothSubmissions() throws Exception {
        Map<String, Object> ankit = Map.of(
            "idempotency_key", "uuid-ankit-school1-1000",
            "device_id", "android-device-ankit",
            "worker_id", "worker_ankit",
            "local_entity_id", "School_1",
            "village_id", "village_42",
            "entity_name", "Govt Primary School",
            "captured_at", "2026-11-28T10:00:00Z",
            "answers", Map.of("classrooms", 6, "functional_toilets", true, "mid_day_meal", "Yes"));
        Map<String, Object> pooja = Map.of(
            "idempotency_key", "uuid-pooja-school1-1100",
            "device_id", "android-device-pooja",
            "worker_id", "worker_pooja",
            "local_entity_id", "School_1",
            "village_id", "village_42",
            "entity_name", "Govt Primary School",
            "captured_at", "2026-11-28T11:00:00Z",
            "answers", Map.of("classrooms", 7, "functional_toilets", false, "mid_day_meal", "Yes"));

        CompletableFuture<APIResponse> ankitFuture = CompletableFuture.supplyAsync(
            () -> request.post("/sync-survey", RequestOptions.create().setData(ankit)), executor);
        CompletableFuture<APIResponse> poojaFuture = CompletableFuture.supplyAsync(
            () -> request.post("/sync-survey", RequestOptions.create().setData(pooja)), executor);
        APIResponse ankitResponse = ankitFuture.get();
        APIResponse poojaResponse = poojaFuture.get();
        assertEquals(201, ankitResponse.status());
        assertEquals(201, poojaResponse.status());

        String ankitJson = ankitResponse.text();
        String poojaJson = poojaResponse.text();
        assertFalse(ankitJson.contains("\"server_id\":\"\""));
        assertFalse(poojaJson.contains("\"server_id\":\"\""));

        APIResponse storeResponse = request.get("/surveys");
        String store = storeResponse.text();
        assertTrue(store.contains("\"count\":2"));
        assertTrue(store.contains("android-device-ankit::School_1"));
        assertTrue(store.contains("android-device-pooja::School_1"));
        assertTrue(store.contains("\"classrooms\":6"));
        assertTrue(store.contains("\"classrooms\":7"));
    }

    @Test
    void retryIsIdempotent() {
        Map<String, Object> payload = Map.of(
            "idempotency_key", "uuid-ankit-retry-test",
            "device_id", "android-device-ankit",
            "worker_id", "worker_ankit",
            "local_entity_id", "School_1",
            "village_id", "village_42",
            "entity_name", "Govt Primary School",
            "captured_at", "2026-11-28T10:00:00Z",
            "answers", Map.of("classrooms", 6));
        APIResponse first = request.post("/sync-survey", RequestOptions.create().setData(payload));
        assertEquals(201, first.status());
        APIResponse retry = request.post("/sync-survey", RequestOptions.create().setData(payload));
        assertEquals(200, retry.status());
        assertTrue(retry.text().contains("ALREADY_SYNCED"));
        assertTrue(request.get("/surveys").text().contains("\"count\":1"));
    }

    @Test
    void overloadReturns429() {
        APIResponse response = request.post("/sync-survey", RequestOptions.create()
            .setHeader("x-simulate-overload", "true")
            .setData(Map.of("idempotency_key", "uuid-burst-001")));
        assertEquals(429, response.status());
        assertTrue(Integer.parseInt(response.headers().get("retry-after")) > 0);
    }

    @Test
    void validatesRequiredMetadata() {
        APIResponse response = request.post("/sync-survey", RequestOptions.create()
            .setData(Map.of("local_entity_id", "School_1", "entity_name", "Govt Primary School")));
        assertEquals(400, response.status());
        assertTrue(response.text().contains("VALIDATION_ERROR"));
    }
}
