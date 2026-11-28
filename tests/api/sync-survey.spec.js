const { test, expect } = require('@playwright/test');

test.describe('Scenario A: POST /sync-survey - Offline Collision & Idempotency', () => {
  test.beforeEach(async ({ request }) => {
    const res = await request.post('/reset');
    expect(res.ok()).toBeTruthy();
  });

  test('concurrent sync with identical local ID (School_1) preserves both submissions without overwriting', async ({
    request,
  }) => {
    const ankitPayload = {
      idempotency_key: 'uuid-ankit-school1-1000',
      device_id: 'android-device-ankit',
      worker_id: 'worker_ankit',
      local_entity_id: 'School_1',
      village_id: 'village_42',
      entity_name: 'Govt Primary School',
      captured_at: '2026-11-28T10:00:00Z',
      answers: { classrooms: 6, functional_toilets: true, mid_day_meal: 'Yes' },
    };

    const poojaPayload = {
      idempotency_key: 'uuid-pooja-school1-1100',
      device_id: 'android-device-pooja',
      worker_id: 'worker_pooja',
      local_entity_id: 'School_1',
      village_id: 'village_42',
      entity_name: 'Govt Primary School',
      captured_at: '2026-11-28T11:00:00Z',
      answers: { classrooms: 7, functional_toilets: false, mid_day_meal: 'Yes' },
    };

    // Simulate 5:00 PM simultaneous sync via Promise.all
    const [ankitRes, poojaRes] = await Promise.all([
      request.post('/sync-survey', { data: ankitPayload }),
      request.post('/sync-survey', { data: poojaPayload }),
    ]);

    expect(ankitRes.status()).toBe(201);
    expect(poojaRes.status()).toBe(201);

    const ankitBody = await ankitRes.json();
    const poojaBody = await poojaRes.json();

    // 1. Server must mint distinct canonical server IDs
    expect(ankitBody.server_id).toBeTruthy();
    expect(poojaBody.server_id).toBeTruthy();
    expect(ankitBody.server_id).not.toBe(poojaBody.server_id);

    // 2. Verify persisted database contains BOTH full records intact
    const storeRes = await request.get('/surveys');
    const store = await storeRes.json();
    expect(store.count).toBe(2);

    const savedAnkit = store.records.find((r) => r.worker_id === 'worker_ankit');
    const savedPooja = store.records.find((r) => r.worker_id === 'worker_pooja');

    expect(savedAnkit.answers.classrooms).toBe(6);
    expect(savedPooja.answers.classrooms).toBe(7);
    expect(savedAnkit.composite_client_key).toBe('android-device-ankit::School_1');
    expect(savedPooja.composite_client_key).toBe('android-device-pooja::School_1');

    // 3. At least one record is flagged for supervisor deduplication review
    const flaggedCount = store.records.filter((r) => r.duplicate_review_flag).length;
    expect(flaggedCount).toBeGreaterThanOrEqual(1);
  });

  test('retrying the exact same submission after a network drop is idempotent (no duplicates)', async ({
    request,
  }) => {
    const payload = {
      idempotency_key: 'uuid-ankit-retry-test',
      device_id: 'android-device-ankit',
      worker_id: 'worker_ankit',
      local_entity_id: 'School_1',
      village_id: 'village_42',
      entity_name: 'Govt Primary School',
      captured_at: '2026-11-28T10:00:00Z',
      answers: { classrooms: 6 },
    };

    const firstRes = await request.post('/sync-survey', { data: payload });
    const firstBody = await firstRes.json();
    expect(firstRes.status()).toBe(201);

    // Retry with identical idempotency_key (e.g., response dropped before ACK reached phone)
    const retryRes = await request.post('/sync-survey', { data: payload });
    const retryBody = await retryRes.json();

    expect(retryRes.status()).toBe(200);
    expect(retryBody.status).toBe('ALREADY_SYNCED');
    expect(retryBody.server_id).toBe(firstBody.server_id);

    const store = await (await request.get('/surveys')).json();
    expect(store.count).toBe(1);
  });

  test('returns 429 with Retry-After header during backend thundering-herd overload', async ({
    request,
  }) => {
    const res = await request.post('/sync-survey', {
      headers: { 'x-simulate-overload': 'true' },
      data: {
        idempotency_key: 'uuid-burst-001',
        device_id: 'android-device-999',
        worker_id: 'worker_999',
        local_entity_id: 'School_1',
        entity_name: 'Govt Primary School',
      },
    });

    expect(res.status()).toBe(429);
    expect(res.headers()['retry-after']).toBeDefined();
    expect(Number(res.headers()['retry-after'])).toBeGreaterThan(0);
  });

  test('rejects payload missing device/idempotency metadata with 400 Bad Request', async ({
    request,
  }) => {
    const res = await request.post('/sync-survey', {
      data: { local_entity_id: 'School_1', entity_name: 'Govt Primary School' },
    });

    expect(res.status()).toBe(400);
    const body = await res.json();
    expect(body.error).toBe('VALIDATION_ERROR');
  });
});