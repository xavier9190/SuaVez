import {
  base64UrlDecode,
  base64UrlEncode,
  buildFcmDataMessage,
  CORS_HEADERS,
  extractBearerToken,
  parseServiceAccountConfig,
  validateFirebaseTokenClaims,
  validateNotifyPayload,
} from "./core.ts";

const FIREBASE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

let cachedJwks: { keys: JsonWebKey[]; expiresAtMs: number } | null = null;
let cachedAccessToken: { token: string; expiresAtMs: number } | null = null;
let cachedPrivateKey: { pem: string; key: CryptoKey } | null = null;

function jsonResponse(status: number, payload: unknown): Response {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { ...CORS_HEADERS, "Content-Type": "application/json" },
  });
}

async function getFirebaseJwks(): Promise<JsonWebKey[]> {
  const now = Date.now();
  if (cachedJwks && cachedJwks.expiresAtMs > now) {
    return cachedJwks.keys;
  }
  const resp = await fetch(FIREBASE_JWKS_URL);
  if (!resp.ok) {
    throw new Error(`Falha ao buscar JWKS do Firebase (${resp.status}).`);
  }
  const cacheControl = resp.headers.get("cache-control") ?? "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const maxAgeSec = maxAgeMatch ? Number(maxAgeMatch[1]) : 3600;
  const body = (await resp.json()) as { keys?: JsonWebKey[] };
  const keys = body.keys ?? [];
  cachedJwks = { keys, expiresAtMs: now + maxAgeSec * 1000 };
  return keys;
}

async function verifyFirebaseIdToken(
  idToken: string,
  projectId: string,
): Promise<string | null> {
  const parts = idToken.split(".");
  if (parts.length !== 3) return null;

  let header: Record<string, unknown>;
  let claims: Record<string, unknown>;
  try {
    header = JSON.parse(new TextDecoder().decode(base64UrlDecode(parts[0])));
    claims = JSON.parse(new TextDecoder().decode(base64UrlDecode(parts[1])));
  } catch {
    return null;
  }

  if (header.alg !== "RS256" || typeof header.kid !== "string") {
    return null;
  }

  const jwks = await getFirebaseJwks();
  const jwk = jwks.find((k) => (k as { kid?: string }).kid === header.kid);
  if (!jwk) return null;

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"],
  );
  const signedData = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signature = base64UrlDecode(parts[2]);
  const validSignature = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signature,
    signedData,
  );
  if (!validSignature) return null;

  const claimsResult = validateFirebaseTokenClaims(claims, projectId);
  return claimsResult.ok ? claimsResult.value.uid : null;
}

async function isHouseMember(
  projectId: string,
  houseId: string,
  uid: string,
  idToken: string,
): Promise<boolean> {
  const url = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/(default)/documents/houses/${encodeURIComponent(houseId)}/members/${encodeURIComponent(uid)}`;
  const resp = await fetch(url, {
    headers: { Authorization: `Bearer ${idToken}` },
  });
  if (resp.ok) return true;
  if (resp.status === 403 || resp.status === 404) return false;
  throw new Error(`Erro ao consultar Firestore (${resp.status}).`);
}

function pemToDer(pem: string): Uint8Array {
  const base64 = pem
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

async function importServiceAccountKey(privateKeyPem: string): Promise<CryptoKey> {
  if (cachedPrivateKey && cachedPrivateKey.pem === privateKeyPem) {
    return cachedPrivateKey.key;
  }
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToDer(privateKeyPem),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  cachedPrivateKey = { pem: privateKeyPem, key };
  return key;
}

async function getFcmAccessToken(
  clientEmail: string,
  privateKeyPem: string,
): Promise<string> {
  const nowMs = Date.now();
  if (cachedAccessToken && cachedAccessToken.expiresAtMs > nowMs + 60_000) {
    return cachedAccessToken.token;
  }

  const nowSec = Math.floor(nowMs / 1000);
  const headerB64 = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claimB64 = base64UrlEncode(
    JSON.stringify({
      iss: clientEmail,
      scope: FCM_SCOPE,
      aud: GOOGLE_OAUTH_TOKEN_URL,
      iat: nowSec,
      exp: nowSec + 3600,
    }),
  );
  const signingInput = `${headerB64}.${claimB64}`;
  const signingKey = await importServiceAccountKey(privateKeyPem);
  const signatureBuf = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    signingKey,
    new TextEncoder().encode(signingInput),
  );
  const assertion = `${signingInput}.${base64UrlEncode(new Uint8Array(signatureBuf))}`;

  const tokenResp = await fetch(GOOGLE_OAUTH_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }),
  });
  if (!tokenResp.ok) {
    const errText = await tokenResp.text();
    throw new Error(`Falha ao obter token OAuth2 FCM (${tokenResp.status}): ${errText}`);
  }
  const tokenJson = (await tokenResp.json()) as { access_token: string; expires_in?: number };
  const expiresInSec = tokenJson.expires_in ?? 3600;
  cachedAccessToken = {
    token: tokenJson.access_token,
    expiresAtMs: nowMs + expiresInSec * 1000,
  };
  return cachedAccessToken.token;
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS_HEADERS });
  }
  if (req.method !== "POST") {
    return jsonResponse(405, { error: "Método não permitido." });
  }

  const idToken = extractBearerToken(req.headers.get("authorization"));
  if (!idToken) {
    return jsonResponse(401, { error: "Token de autenticação ausente." });
  }

  let serviceAccount;
  try {
    serviceAccount = parseServiceAccountConfig(Deno.env.toObject());
  } catch (err) {
    return jsonResponse(500, { error: (err as Error).message });
  }

  let creatorUid: string | null = null;
  try {
    creatorUid = await verifyFirebaseIdToken(idToken, serviceAccount.projectId);
  } catch {
    return jsonResponse(401, { error: "Falha ao validar token Firebase." });
  }
  if (!creatorUid) {
    return jsonResponse(401, { error: "Token Firebase inválido ou expirado." });
  }

  let rawBody: unknown;
  try {
    rawBody = await req.json();
  } catch {
    return jsonResponse(400, { error: "JSON inválido." });
  }

  const payloadCheck = validateNotifyPayload(rawBody);
  if (!payloadCheck.ok) {
    return jsonResponse(400, { error: payloadCheck.error });
  }
  const { houseId, taskTitle, assignmentId } = payloadCheck.value;

  try {
    const memberOk = await isHouseMember(serviceAccount.projectId, houseId, creatorUid, idToken);
    if (!memberOk) {
      return jsonResponse(403, { error: "Usuário não é membro desta casa." });
    }
  } catch (err) {
    return jsonResponse(502, { error: (err as Error).message });
  }

  try {
    const fcmAccessToken = await getFcmAccessToken(
      serviceAccount.clientEmail,
      serviceAccount.privateKey,
    );
    const fcmMessage = buildFcmDataMessage({
      houseId,
      taskTitle,
      creatorUid,
      assignmentId,
    });
    const fcmUrl = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(serviceAccount.projectId)}/messages:send`;
    const fcmResp = await fetch(fcmUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${fcmAccessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(fcmMessage),
    });

    if (!fcmResp.ok) {
      const details = await fcmResp.text();
      return jsonResponse(502, { error: `Erro ao enviar push FCM (${fcmResp.status}): ${details}` });
    }
    const fcmResult = (await fcmResp.json()) as { name?: string };
    return jsonResponse(200, { messageId: fcmResult.name ?? null });
  } catch (err) {
    return jsonResponse(502, { error: (err as Error).message });
  }
});
