export const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

export interface NotifyPayload {
  houseId: string;
  taskTitle: string;
  assignmentId: string;
}

export interface ServiceAccountConfig {
  projectId: string;
  clientEmail: string;
  privateKey: string;
}

export interface FcmDataMessage {
  message: {
    topic: string;
    data: {
      type: "NEW_TASK";
      houseId: string;
      taskTitle: string;
      creatorUid: string;
      assignmentId: string;
    };
    android: {
      priority: "HIGH";
    };
  };
}

export type ValidationResult<T> =
  | { ok: true; value: T }
  | { ok: false; error: string };

const SAFE_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
const SAFE_OPTIONAL_ID_REGEX = /^[a-zA-Z0-9_-]{0,128}$/;
const MAX_TITLE_LENGTH = 140;

export function extractBearerToken(authHeader: string | null): string | null {
  if (!authHeader) return null;
  const match = authHeader.trim().match(/^Bearer\s+([^\s]+)$/i);
  return match ? match[1] : null;
}

export function formatHouseTopic(houseId: string): string {
  return `house_${houseId}`;
}

export function sanitizeTaskTitle(raw: string): string {
  return raw
    .replace(/[\u0000-\u001F\u007F]/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, MAX_TITLE_LENGTH);
}

export function validateNotifyPayload(body: unknown): ValidationResult<NotifyPayload> {
  if (typeof body !== "object" || body === null || Array.isArray(body)) {
    return { ok: false, error: "Body JSON inválido." };
  }

  const record = body as Record<string, unknown>;
  const rawHouseId = record.houseId;
  if (typeof rawHouseId !== "string" || !SAFE_ID_REGEX.test(rawHouseId.trim())) {
    return { ok: false, error: "Campo 'houseId' inválido." };
  }
  const houseId = rawHouseId.trim();

  const rawTitle = record.taskTitle;
  if (typeof rawTitle !== "string") {
    return { ok: false, error: "Campo 'taskTitle' inválido." };
  }
  const taskTitle = sanitizeTaskTitle(rawTitle);
  if (taskTitle.length === 0) {
    return { ok: false, error: "Campo 'taskTitle' não pode ser vazio." };
  }

  const rawAssignmentId = record.assignmentId;
  let assignmentId = "";
  if (rawAssignmentId !== undefined && rawAssignmentId !== null) {
    if (
      typeof rawAssignmentId !== "string" ||
      !SAFE_OPTIONAL_ID_REGEX.test(rawAssignmentId.trim())
    ) {
      return { ok: false, error: "Campo 'assignmentId' inválido." };
    }
    assignmentId = rawAssignmentId.trim();
  }

  return {
    ok: true,
    value: { houseId, taskTitle, assignmentId },
  };
}

export function buildFcmDataMessage(input: {
  houseId: string;
  taskTitle: string;
  creatorUid: string;
  assignmentId: string;
}): FcmDataMessage {
  return {
    message: {
      topic: formatHouseTopic(input.houseId),
      data: {
        type: "NEW_TASK",
        houseId: input.houseId,
        taskTitle: input.taskTitle,
        creatorUid: input.creatorUid,
        assignmentId: input.assignmentId,
      },
      android: {
        priority: "HIGH",
      },
    },
  };
}

export function base64UrlDecode(input: string): Uint8Array {
  const normalized = input.replace(/-/g, "+").replace(/_/g, "/");
  const padLen = (4 - (normalized.length % 4)) % 4;
  const padded = normalized + "=".repeat(padLen);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

export function base64UrlEncode(input: Uint8Array | string): string {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function validateFirebaseTokenClaims(
  claims: Record<string, unknown>,
  projectId: string,
  nowSec: number = Math.floor(Date.now() / 1000),
): ValidationResult<{ uid: string }> {
  const expectedIssuer = `https://securetoken.google.com/${projectId}`;
  if (claims.aud !== projectId) {
    return { ok: false, error: "Token com audience inválida." };
  }
  if (claims.iss !== expectedIssuer) {
    return { ok: false, error: "Token com issuer inválido." };
  }
  if (typeof claims.sub !== "string" || claims.sub.trim().length === 0 || claims.sub.length > 128) {
    return { ok: false, error: "Token sem subject válido." };
  }
  if (typeof claims.exp !== "number" || claims.exp <= nowSec) {
    return { ok: false, error: "Token expirado." };
  }
  if (typeof claims.iat !== "number" || claims.iat > nowSec + 300) {
    return { ok: false, error: "Token emitido no futuro." };
  }
  return { ok: true, value: { uid: claims.sub } };
}

export function parseServiceAccountConfig(
  env: Record<string, string | undefined>,
): ServiceAccountConfig {
  const rawJson = env.FIREBASE_SERVICE_ACCOUNT_JSON?.trim();
  if (rawJson) {
    const parsed = JSON.parse(rawJson) as Record<string, unknown>;
    const projectId = typeof parsed.project_id === "string" ? parsed.project_id.trim() : "";
    const clientEmail = typeof parsed.client_email === "string" ? parsed.client_email.trim() : "";
    const privateKey = typeof parsed.private_key === "string"
      ? parsed.private_key.replace(/\\n/g, "\n")
      : "";
    if (!projectId || !clientEmail || !privateKey) {
      throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON incompleto.");
    }
    return { projectId, clientEmail, privateKey };
  }

  const projectId = env.FIREBASE_PROJECT_ID?.trim() ?? "";
  const clientEmail = env.FIREBASE_CLIENT_EMAIL?.trim() ?? "";
  const privateKey = (env.FIREBASE_PRIVATE_KEY ?? "").replace(/\\n/g, "\n");
  if (!projectId || !clientEmail || !privateKey) {
    throw new Error("Credenciais da Service Account Firebase ausentes nos secrets.");
  }
  return { projectId, clientEmail, privateKey };
}
