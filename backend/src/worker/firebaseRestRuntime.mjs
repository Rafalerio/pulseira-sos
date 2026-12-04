import { createFirebaseRestRuntime } from "../storage/firebaseRestRuntime.mjs";
import { FirebaseAdminBackendStorage } from "./firebaseRestStorage.mjs";

export async function createFirebaseWorkerRuntime(env) {
  let serviceAccountJson;
  try {
    let rawServiceAccount = String(env.FIREBASE_SERVICE_ACCOUNT_JSON || "");
    if (!rawServiceAccount && env.FIREBASE_SERVICE_ACCOUNT_JSON_B64) {
      const binary = atob(String(env.FIREBASE_SERVICE_ACCOUNT_JSON_B64).replace(/\s/g, ""));
      const bytes = Uint8Array.from(binary, (character) => character.charCodeAt(0));
      rawServiceAccount = new TextDecoder().decode(bytes);
    }
    serviceAccountJson = JSON.parse(rawServiceAccount);
  } catch {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON não contém JSON válido");
  }

  const projectId = String(env.FIREBASE_PROJECT_ID || serviceAccountJson.project_id || "").trim();
  if (!projectId || projectId !== serviceAccountJson.project_id) {
    throw new Error("FIREBASE_PROJECT_ID não corresponde ao project_id da conta de serviço");
  }

  const databaseUrl = String(
    env.FIREBASE_DATABASE_URL || "https://pulseira-sos-default-rtdb.firebaseio.com",
  ).trim();
  if (!databaseUrl.startsWith("https://")) {
    throw new Error("FIREBASE_DATABASE_URL deve utilizar HTTPS");
  }

  const runtime = await createFirebaseRestRuntime({
    serviceAccountJson,
    projectId,
    databaseUrl,
    fetchImpl: (input, init) => globalThis.fetch(input, init),
  });

  const storage = new FirebaseAdminBackendStorage(runtime);
  return {
    storage,
    async healthCheck() {
      await runtime.firestore.collection("_workerHealth").doc("_read_probe").get();
      await runtime.database.ref("_workerHealth").get();
    },
    verifyIdToken: (token) => runtime.auth.verifyIdToken(token, true),
    customTokenSigner: (uid, claims) => runtime.auth.createCustomToken(uid, claims),
  };
}
