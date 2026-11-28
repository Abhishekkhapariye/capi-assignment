const http = require('http');
const crypto = require('crypto');

const PORT = 3000;

// In-memory store simulating server DB
const surveysByServerId = new Map();
const idempotencyIndex = new Map(); // idempotency_key -> server_id

function resetStore() {
  surveysByServerId.clear();
  idempotencyIndex.clear();
}

function sendJson(res, status, data, extraHeaders = {}) {
  res.writeHead(status, { 'Content-Type': 'application/json', ...extraHeaders });
  res.end(JSON.stringify(data));
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let raw = '';
    req.on('data', (chunk) => (raw += chunk));
    req.on('end', () => {
      try {
        resolve(raw ? JSON.parse(raw) : {});
      } catch {
        reject(new Error('INVALID_JSON'));
      }
    });
  });
}

const DYNAMIC_FORM_HTML = `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <title>Dynamic CAPI Survey</title>
  <style>
    body { font-family: sans-serif; max-width: 600px; margin: 24px auto; }
    .hidden { display: none; }
    .field { margin-bottom: 16px; }
    .roster-card { border: 1px solid #ccc; padding: 12px; margin-bottom: 12px; }
  </style>
</head>
<body>
  <h1>Household Survey</h1>
  <form id="survey-form">
    <div class="field" data-testid="q-has-hobby">
      <p>Do you have a hobby?</p>
      <label><input type="radio" name="has_hobby" value="Yes" /> Yes</label>
      <label><input type="radio" name="has_hobby" value="No" /> No</label>
    </div>

    <div class="field hidden" id="hobby-wrapper" data-testid="q-hobby-details">
      <label for="hobby-input">What is your hobby?</label><br />
      <input type="text" id="hobby-input" name="hobby_name" data-testid="hobby-input" />
    </div>

    <hr />
    <h2>Household Members (Repeating Roster)</h2>
    <div id="roster-container" data-testid="roster-container"></div>
    <button type="button" id="add-member-btn" data-testid="add-member-btn">+ Add Household Member</button>
    <br /><br />
    <button type="submit" data-testid="submit-btn">Submit Survey</button>
  </form>

  <pre id="submission-output" data-testid="submission-output"></pre>

  <script>
    // Skip logic: show "What is your hobby?" only when "Do you have a hobby?" === "Yes"
    const hobbyRadios = document.querySelectorAll('input[name="has_hobby"]');
    const hobbyWrapper = document.getElementById('hobby-wrapper');
    const hobbyInput = document.getElementById('hobby-input');

    hobbyRadios.forEach((radio) => {
      radio.addEventListener('change', (e) => {
        if (e.target.value === 'Yes') {
          hobbyWrapper.classList.remove('hidden');
          hobbyInput.required = true;
        } else {
          hobbyWrapper.classList.add('hidden');
          hobbyInput.required = false;
          hobbyInput.value = ''; // Clear stale dependent answer
        }
      });
    });

    // Repeating roster logic with nested skip logic (Age >= 18 -> Employment question)
    let memberCount = 0;
    const rosterContainer = document.getElementById('roster-container');

    document.getElementById('add-member-btn').addEventListener('click', () => {
      memberCount += 1;
      const idx = memberCount;
      const card = document.createElement('div');
      card.className = 'roster-card';
      card.dataset.testid = 'roster-member-' + idx;
      card.innerHTML = \`
        <h3>Member #\${idx}</h3>
        <div class="field">
          <label>Name: <input type="text" name="member_name_\${idx}" data-testid="member-name-\${idx}" /></label>
        </div>
        <div class="field">
          <label>Age: <input type="number" name="member_age_\${idx}" data-testid="member-age-\${idx}" /></label>
        </div>
        <div class="field hidden" data-testid="member-job-wrapper-\${idx}">
          <label>Occupation: <input type="text" name="member_job_\${idx}" data-testid="member-job-\${idx}" /></label>
        </div>
      \`;
      rosterContainer.appendChild(card);

      const ageInput = card.querySelector(\`[data-testid="member-age-\${idx}"]\`);
      const jobWrapper = card.querySelector(\`[data-testid="member-job-wrapper-\${idx}"]\`);
      const jobInput = card.querySelector(\`[data-testid="member-job-\${idx}"]\`);

      ageInput.addEventListener('input', () => {
        const age = Number(ageInput.value);
        if (age >= 18) {
          jobWrapper.classList.remove('hidden');
        } else {
          jobWrapper.classList.add('hidden');
          jobInput.value = '';
        }
      });
    });

    document.getElementById('survey-form').addEventListener('submit', (e) => {
      e.preventDefault();
      const formData = new FormData(e.target);
      const payload = Object.fromEntries(formData.entries());
      document.getElementById('submission-output').textContent = JSON.stringify(payload);
    });
  </script>
</body>
</html>`;

const server = http.createServer(async (req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    return sendJson(res, 200, { status: 'ok' });
  }

  if (req.method === 'POST' && req.url === '/reset') {
    resetStore();
    return sendJson(res, 200, { reset: true });
  }

  if (req.method === 'GET' && req.url === '/surveys') {
    return sendJson(res, 200, {
      count: surveysByServerId.size,
      records: Array.from(surveysByServerId.values()),
    });
  }

  if (req.method === 'GET' && req.url === '/form') {
    res.writeHead(200, { 'Content-Type': 'text/html' });
    return res.end(DYNAMIC_FORM_HTML);
  }

  if (req.method === 'POST' && req.url === '/sync-survey') {
    // Simulate 50,000-user thundering herd rate limiting
    if (req.headers['x-simulate-overload'] === 'true') {
      return sendJson(
        res,
        429,
        { error: 'TOO_MANY_REQUESTS', message: 'Sync queue saturated. Retry with jitter.' },
        { 'Retry-After': '30' }
      );
    }

    let body;
    try {
      body = await readBody(req);
    } catch {
      return sendJson(res, 400, { error: 'INVALID_JSON' });
    }

    const {
      idempotency_key,
      device_id,
      worker_id,
      local_entity_id,
      village_id,
      entity_name,
      captured_at,
      answers,
    } = body;

    if (!idempotency_key || !device_id || !worker_id || !local_entity_id || !entity_name) {
      return sendJson(res, 400, {
        error: 'VALIDATION_ERROR',
        message: 'Missing required sync metadata fields.',
      });
    }

    // 1. Idempotent retry check (e.g., network dropped at 99% and device retried)
    if (idempotencyIndex.has(idempotency_key)) {
      const existingId = idempotencyIndex.get(idempotency_key);
      return sendJson(res, 200, {
        status: 'ALREADY_SYNCED',
        server_id: existingId,
        record: surveysByServerId.get(existingId),
      });
    }

    // 2. Detect potential real-world duplicate entity (same village + name from different device)
    const potentialDuplicates = Array.from(surveysByServerId.values()).filter(
      (r) =>
        r.village_id === village_id &&
        r.entity_name.toLowerCase() === entity_name.toLowerCase() &&
        r.device_id !== device_id
    );

    // 3. Always persist under a server-generated UUID + composite client key (NEVER overwrite on local_entity_id)
    const server_id = crypto.randomUUID();
    const record = {
      server_id,
      composite_client_key: `${device_id}::${local_entity_id}`,
      idempotency_key,
      device_id,
      worker_id,
      local_entity_id,
      village_id,
      entity_name,
      captured_at,
      answers: answers || {},
      duplicate_review_flag: potentialDuplicates.length > 0,
      linked_duplicate_server_ids: potentialDuplicates.map((d) => d.server_id),
      synced_at: new Date().toISOString(),
    };

    surveysByServerId.set(server_id, record);
    idempotencyIndex.set(idempotency_key, server_id);

    return sendJson(res, 201, {
      status: 'CREATED',
      server_id,
      duplicate_review_flag: record.duplicate_review_flag,
    });
  }

  sendJson(res, 404, { error: 'NOT_FOUND' });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`Mock server running at http://127.0.0.1:${PORT}`);
});