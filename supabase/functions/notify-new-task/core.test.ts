import test from "node:test";
import assert from "node:assert/strict";
import {
  base64UrlDecode,
  base64UrlEncode,
  buildFcmDataMessage,
  extractBearerToken,
  formatHouseTopic,
  parseServiceAccountConfig,
  sanitizeTaskTitle,
  validateFirebaseTokenClaims,
  validateNotifyPayload,
} from "./core.ts";

test("extractBearerToken extrai token Bearer e rejeita headers inválidos", () => {
  assert.equal(extractBearerToken("Bearer abc.def.ghi"), "abc.def.ghi");
  assert.equal(extractBearerToken("  bearer  token123  "), "token123");
  assert.equal(extractBearerToken(null), null);
  assert.equal(extractBearerToken("Basic xyz"), null);
  assert.equal(extractBearerToken("Bearer "), null);
});

test("formatHouseTopic usa prefixo house_ sem caracteres extras", () => {
  assert.equal(formatHouseTopic("house_abc-123"), "house_house_abc-123");
  assert.equal(formatHouseTopic("repSol01"), "house_repSol01");
});

test("sanitizeTaskTitle remove caracteres de controle e limita a 140 chars", () => {
  assert.equal(sanitizeTaskTitle("  Lavar\n\t louça  "), "Lavar louça");
  assert.equal(sanitizeTaskTitle("\u0000\u0007   "), "");
  const longTitle = "A".repeat(200);
  assert.equal(sanitizeTaskTitle(longTitle).length, 140);
});

test("validateNotifyPayload valida houseId, taskTitle e assignmentId opcional", () => {
  const valid = validateNotifyPayload({
    houseId: "casa_123-ABC",
    taskTitle: "  Tirar o lixo ",
    assignmentId: "assign_99",
  });
  assert.equal(valid.ok, true);
  if (valid.ok) {
    assert.deepEqual(valid.value, {
      houseId: "casa_123-ABC",
      taskTitle: "Tirar o lixo",
      assignmentId: "assign_99",
    });
  }

  const validWithoutAssignment = validateNotifyPayload({
    houseId: "casa1",
    taskTitle: "Passar pano",
  });
  assert.equal(validWithoutAssignment.ok, true);
  if (validWithoutAssignment.ok) {
    assert.equal(validWithoutAssignment.value.assignmentId, "");
  }

  assert.equal(validateNotifyPayload(null).ok, false);
  assert.equal(validateNotifyPayload({ houseId: "../outro", taskTitle: "Oi" }).ok, false);
  assert.equal(validateNotifyPayload({ houseId: "casa/topic", taskTitle: "Oi" }).ok, false);
  assert.equal(validateNotifyPayload({ houseId: "casa1", taskTitle: "   " }).ok, false);
  assert.equal(
    validateNotifyPayload({ houseId: "casa1", taskTitle: "Oi", assignmentId: "id/invalido" }).ok,
    false,
  );
});

test("buildFcmDataMessage gera payload data-only com prioridade HIGH para o tópico da casa", () => {
  const payload = buildFcmDataMessage({
    houseId: "casa_42",
    taskTitle: "Limpar fogão",
    creatorUid: "uid_criador",
    assignmentId: "assign_7",
  });

  assert.equal(payload.message.topic, "house_casa_42");
  assert.equal(payload.message.android.priority, "HIGH");
  assert.deepEqual(payload.message.data, {
    type: "NEW_TASK",
    houseId: "casa_42",
    taskTitle: "Limpar fogão",
    creatorUid: "uid_criador",
    assignmentId: "assign_7",
  });
  assert.equal("notification" in payload.message, false);
});

test("validateFirebaseTokenClaims valida aud, iss, sub, exp e iat", () => {
  const now = 1_700_000_000;
  const projectId = "suavez-prod";
  const baseClaims = {
    aud: projectId,
    iss: `https://securetoken.google.com/${projectId}`,
    sub: "uid_123",
    iat: now - 60,
    exp: now + 3600,
  };

  const ok = validateFirebaseTokenClaims(baseClaims, projectId, now);
  assert.equal(ok.ok, true);
  if (ok.ok) assert.equal(ok.value.uid, "uid_123");

  assert.equal(validateFirebaseTokenClaims({ ...baseClaims, aud: "outro" }, projectId, now).ok, false);
  assert.equal(validateFirebaseTokenClaims({ ...baseClaims, iss: "https://evil" }, projectId, now).ok, false);
  assert.equal(validateFirebaseTokenClaims({ ...baseClaims, sub: "" }, projectId, now).ok, false);
  assert.equal(validateFirebaseTokenClaims({ ...baseClaims, exp: now - 1 }, projectId, now).ok, false);
  assert.equal(validateFirebaseTokenClaims({ ...baseClaims, iat: now + 600 }, projectId, now).ok, false);
});

test("parseServiceAccountConfig aceita JSON único ou variáveis separadas", () => {
  const fromJson = parseServiceAccountConfig({
    FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
      project_id: "proj-1",
      client_email: "fcm@proj-1.iam.gserviceaccount.com",
      private_key: "-----BEGIN PRIVATE KEY-----\\nabc\\n-----END PRIVATE KEY-----",
    }),
  });
  assert.equal(fromJson.projectId, "proj-1");
  assert.equal(fromJson.privateKey.includes("\nabc\n"), true);

  const fromVars = parseServiceAccountConfig({
    FIREBASE_PROJECT_ID: "proj-2",
    FIREBASE_CLIENT_EMAIL: "bot@proj-2.iam.gserviceaccount.com",
    FIREBASE_PRIVATE_KEY: "-----BEGIN PRIVATE KEY-----\\nxyz\\n-----END PRIVATE KEY-----",
  });
  assert.equal(fromVars.projectId, "proj-2");
  assert.equal(fromVars.clientEmail, "bot@proj-2.iam.gserviceaccount.com");
  assert.equal(fromVars.privateKey.includes("\nxyz\n"), true);

  assert.throws(() => parseServiceAccountConfig({}));
});

test("base64UrlEncode e base64UrlDecode fazem round-trip", () => {
  const encoded = base64UrlEncode('{"sub":"u1"}');
  const decoded = new TextDecoder().decode(base64UrlDecode(encoded));
  assert.equal(decoded, '{"sub":"u1"}');
});
