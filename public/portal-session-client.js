// Helpers puros de sessão e troca de token para o Portal Pulseira SOS (v1.2).
// Totalmente testável em Node.js sem dependência de navegador ou DOM.

export const TOKEN_REGEX = /^[A-Za-z0-9_-]{22,128}$/;

export function parseAccessContextFromLocationLike({ search = '', hash = '', pathname = '/' }, historyLike = null) {
  const searchParams = new URLSearchParams(search);
  const queryToken = searchParams.get('token')?.trim() || null;
  const queryEmulator = searchParams.get('emulator') === '1';
  const queryNs = searchParams.get('ns')?.trim() || null;
  const queryBackendUrl = searchParams.get('backend')?.trim() || null;

  if (queryToken && historyLike && typeof historyLike.replaceState === 'function') {
    searchParams.delete('token');
    const remainingSearch = searchParams.toString();
    const nextHashParams = new URLSearchParams(String(hash || '').replace(/^#/, ''));
    nextHashParams.set('token', queryToken);
    const cleanUrl =
      pathname +
      (remainingSearch ? `?${remainingSearch}` : '') +
      `#${nextHashParams.toString()}`;
    historyLike.replaceState(null, '', cleanUrl);
  }

  const rawHash = String(hash || '').replace(/^#/, '');
  const hashParams = new URLSearchParams(rawHash);
  const hashToken = hashParams.get('token')?.trim() || null;
  const demoRequested = hashParams.get('demo') === '1';
  const useEmulator = queryEmulator || hashParams.get('emulator') === '1';
  const emulatorNamespace = hashParams.get('ns')?.trim() || queryNs;
  const backendUrlOverride = hashParams.get('backend')?.trim() || queryBackendUrl;

  return {
    token: hashToken || queryToken,
    demoRequested,
    useEmulator,
    emulatorNamespace,
    backendUrlOverride,
  };
}

export function resolveBackendBaseUrl({ explicitGlobalUrl, overrideUrl, hostname = '' } = {}) {
  const isLocal = hostname === 'localhost' || hostname === '127.0.0.1';
  const rawCandidate = isLocal ? (overrideUrl || explicitGlobalUrl) : explicitGlobalUrl;
  const candidate = String(rawCandidate || '').trim().replace(/\/+$/, '');
  if (!candidate) return null;
  if (candidate.startsWith('https://')) {
    return candidate;
  }
  if (isLocal && (candidate.startsWith('http://localhost') || candidate.startsWith('http://127.0.0.1'))) {
    return candidate;
  }
  return null;
}

export async function exchangeTokenForSession(backendBaseUrl, token, fetchImpl = globalThis.fetch) {
  if (!TOKEN_REGEX.test(String(token || '').trim())) {
    const err = new Error('Token privado com formato inválido');
    err.code = 'INVALID_TOKEN_FORMAT';
    throw err;
  }
  const cleanBase = String(backendBaseUrl || '').trim().replace(/\/+$/, '');
  if (!cleanBase) {
    const err = new Error('URL do backend confiável não configurada');
    err.code = 'BACKEND_UNCONFIGURED';
    throw err;
  }

  const resp = await fetchImpl(`${cleanBase}/v1/public/tracking/exchange`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ token: token.trim() }),
  });

  const payload = await resp.json().catch(() => null);
  if (!resp.ok) {
    const err = new Error(payload?.message || 'Link privado inválido, expirado ou revogado');
    err.code = payload?.error || `HTTP_${resp.status}`;
    err.status = resp.status;
    throw err;
  }

  if (!payload?.customToken || !payload?.emergencyId) {
    const err = new Error('Resposta incompleta do backend confiável ao validar o token');
    err.code = 'INVALID_EXCHANGE_RESPONSE';
    throw err;
  }

  return payload;
}

export const MAX_FRESH_LOCATION_AGE_MS = 120_000;

export function sanitizePublicDeviceLabel(deviceName) {
  const cleaned = String(deviceName || '').trim();
  if (!cleaned) return 'Pulseira SOS';
  if (/^PULSEIRA-[0-9A-F]{4,}$/i.test(cleaned)) return 'Pulseira SOS';
  if (/^sos-[a-z0-9_-]{4,}$/i.test(cleaned)) return 'Pulseira SOS';
  return cleaned;
}

export function classifyLocationFreshness(
  sample,
  nowMs = Date.now(),
  maxFreshAgeMs = MAX_FRESH_LOCATION_AGE_MS,
) {
  if (
    !sample ||
    typeof sample.latitude !== 'number' ||
    !Number.isFinite(sample.latitude) ||
    typeof sample.longitude !== 'number' ||
    !Number.isFinite(sample.longitude)
  ) {
    return 'PENDING';
  }

  const ts =
    typeof sample.capturedAt === 'number' && sample.capturedAt > 0
      ? sample.capturedAt
      : typeof sample.receivedAt === 'number' && sample.receivedAt > 0
        ? sample.receivedAt
        : 0;

  if (ts > 0 && nowMs - ts > maxFreshAgeMs) {
    return 'STALE';
  }
  return 'CURRENT';
}

export async function fetchTrackingSnapshot(backendBaseUrl, token, fetchImpl = globalThis.fetch) {
  if (!TOKEN_REGEX.test(String(token || '').trim())) {
    const err = new Error('Token privado com formato inválido');
    err.code = 'INVALID_TOKEN_FORMAT';
    throw err;
  }
  const cleanBase = String(backendBaseUrl || '').trim().replace(/\/+$/, '');
  if (!cleanBase) {
    const err = new Error('URL do backend confiável não configurada');
    err.code = 'BACKEND_UNCONFIGURED';
    throw err;
  }

  const resp = await fetchImpl(`${cleanBase}/v1/public/tracking/snapshot`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ token: token.trim() }),
  });

  const payload = await resp.json().catch(() => null);
  if (!resp.ok) {
    const err = new Error(payload?.message || 'Link privado inválido, expirado ou revogado');
    err.code = payload?.error || `HTTP_${resp.status}`;
    err.status = resp.status;
    throw err;
  }

  if (!payload || typeof payload !== 'object' || (!payload.serviceStatus && !payload.status)) {
    const err = new Error('Snapshot incompleto recebido do backend confiável');
    err.code = 'INVALID_SNAPSHOT_RESPONSE';
    throw err;
  }

  const normalizedServiceStatus = payload.serviceStatus || {
    status: payload.status,
    deviceName: payload.deviceLabel || 'Pulseira SOS',
    startedAt: payload.startedAtMs ?? null,
    expiresAt: payload.expiresAtMs ?? null,
  };
  const normalizedPublicStatus = payload.publicStatus || {
    phoneLocationState: payload.phoneLocationState || 'WAITING_PROVIDER',
    batteryPercentage:
      typeof payload.batteryPercentage === 'number' ? payload.batteryPercentage : null,
    lastUpdatedAt: payload.lastUpdatedAtMs ?? null,
  };

  return {
    ...payload,
    serviceStatus: normalizedServiceStatus,
    publicStatus: normalizedPublicStatus,
  };
}

export function isServiceStatusSessionActive(serviceStatus, nowMs = Date.now()) {
  if (!serviceStatus || typeof serviceStatus !== 'object') return false;
  const activeStatuses = ['CREATED', 'ACTIVE', 'SESSION_CREATED', 'WAITING_LOCATION', 'TRACKING', 'DEGRADED'];
  if (!activeStatuses.includes(serviceStatus.status)) return false;
  if (typeof serviceStatus.expiresAt === 'number' && serviceStatus.expiresAt <= nowMs) return false;
  return true;
}
