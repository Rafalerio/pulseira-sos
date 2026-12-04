import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  MAX_FRESH_LOCATION_AGE_MS,
  classifyLocationFreshness,
  exchangeTokenForSession,
  fetchTrackingSnapshot,
  isServiceStatusSessionActive,
  parseAccessContextFromLocationLike,
  resolveBackendBaseUrl,
  sanitizePublicDeviceLabel,
} from '../../public/portal-session-client.js';

describe('Portal Web v1.2 Session Client', () => {
  it('migra ?token= da query string para fragmento #token= e extrai contexto sem vazar em histórico', () => {
    let replacedUrl = null;
    const historyStub = {
      replaceState(_state, _title, nextUrl) {
        replacedUrl = nextUrl;
      },
    };
    const token = 'pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a';
    const ctx = parseAccessContextFromLocationLike(
      { pathname: '/', search: `?token=${token}&foo=1`, hash: '' },
      historyStub,
    );

    assert.equal(ctx.token, token);
    assert.equal(replacedUrl, `/?foo=1#token=${token}`);
  });

  it('rejeita HTTP não local ao resolver backendBaseUrl e aceita HTTPS em produção', () => {
    assert.equal(
      resolveBackendBaseUrl({ explicitGlobalUrl: 'http://api.example.com', hostname: 'pulseira-sos.web.app' }),
      null,
    );
    assert.equal(
      resolveBackendBaseUrl({ explicitGlobalUrl: 'https://api.pulseira.edu.br/', hostname: 'pulseira-sos.web.app' }),
      'https://api.pulseira.edu.br',
    );
    assert.equal(
      resolveBackendBaseUrl({ explicitGlobalUrl: 'http://127.0.0.1:8080', hostname: 'localhost' }),
      'http://127.0.0.1:8080',
    );
  });

  it('troca token válido por Custom Auth Token em /v1/public/tracking/exchange e valida serviceStatus ativo', async () => {
    const validToken = 'pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a';
    const exchanged = await exchangeTokenForSession('https://api.pulseira.edu.br', validToken, async (url, opts) => {
      assert.equal(url, 'https://api.pulseira.edu.br/v1/public/tracking/exchange');
      assert.equal(JSON.parse(opts.body).token, validToken);
      return new Response(
        JSON.stringify({ customToken: 'jwt-custom-123', emergencyId: 'sos-evt-1', expiresAtMs: Date.now() + 60_000 }),
        { status: 200 },
      );
    });
    assert.equal(exchanged.emergencyId, 'sos-evt-1');
    assert.equal(exchanged.customToken, 'jwt-custom-123');

    assert.equal(isServiceStatusSessionActive({ status: 'ACTIVE', expiresAt: Date.now() + 60_000 }), true);
    assert.equal(isServiceStatusSessionActive({ status: 'CLOSING', expiresAt: Date.now() + 60_000 }), false);
    assert.equal(isServiceStatusSessionActive({ status: 'CLOSED', expiresAt: Date.now() + 60_000 }), false);
    assert.equal(isServiceStatusSessionActive({ status: 'ACTIVE', expiresAt: Date.now() - 1_000 }), false);
  });

  it('bloqueia acesso sem token, formato inválido e override de backend malicioso fora de localhost', async () => {
    const emptyCtx = parseAccessContextFromLocationLike({ pathname: '/', search: '', hash: '' });
    assert.equal(emptyCtx.token, null);

    let fetched = false;
    await assert.rejects(
      () =>
        exchangeTokenForSession('https://api.pulseira.edu.br', 'curto-demais', async () => {
          fetched = true;
          return new Response('{}', { status: 200 });
        }),
      (err) => err.code === 'INVALID_TOKEN_FORMAT',
    );
    assert.equal(fetched, false);

    // Em produção (pulseira-sos.web.app), ?backend= ou #backend= NUNCA pode redirecionar a troca de token
    assert.equal(
      resolveBackendBaseUrl({
        explicitGlobalUrl: 'https://api.pulseira.edu.br',
        overrideUrl: 'https://evil-attacker.example.com',
        hostname: 'pulseira-sos.web.app',
      }),
      'https://api.pulseira.edu.br',
    );
    assert.equal(
      resolveBackendBaseUrl({
        explicitGlobalUrl: '',
        overrideUrl: 'https://evil-attacker.example.com',
        hostname: 'pulseira-sos.web.app',
      }),
      null,
    );

    // Em localhost continua permitindo apontar para o backend local em testes
    assert.equal(
      resolveBackendBaseUrl({
        explicitGlobalUrl: '',
        overrideUrl: 'http://127.0.0.1:8080',
        hostname: 'localhost',
      }),
      'http://127.0.0.1:8080',
    );

    // Token revogado ou expirado propagado com código explícito
    const validToken = 'pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a';
    await assert.rejects(
      () =>
        exchangeTokenForSession('https://api.pulseira.edu.br', validToken, async () =>
          new Response(JSON.stringify({ error: 'TOKEN_REVOKED', message: 'Link revogado' }), { status: 403 }),
        ),
      (err) => err.code === 'TOKEN_REVOKED' && err.status === 403,
    );
  });

  it('suporta snapshot fallback em /v1/public/tracking/snapshot, classifica freshness e sanitiza rótulo da pulseira', async () => {
    const validToken = 'pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a';
    const snapshot = await fetchTrackingSnapshot('https://api.pulseira.edu.br', validToken, async (url, opts) => {
      assert.equal(url, 'https://api.pulseira.edu.br/v1/public/tracking/snapshot');
      assert.equal(JSON.parse(opts.body).token, validToken);
      return new Response(
        JSON.stringify({
          serviceStatus: {
            status: 'ACTIVE',
            deviceName: 'Pulseira da Maria',
            startedAt: 1_700_000_000_000,
            expiresAt: Date.now() + 60_000,
          },
          publicStatus: {
            phoneLocationState: 'VALID',
            batteryPercentage: 84,
          },
          current: {
            latitude: -23.55052,
            longitude: -46.633308,
            capturedAt: Date.now() - 10_000,
            sequence: 1,
          },
          samples: {},
        }),
        { status: 200 },
      );
    });

    assert.equal(snapshot.serviceStatus.deviceName, 'Pulseira da Maria');

    const nowMs = 1_700_001_000_000;
    assert.equal(classifyLocationFreshness(null, nowMs), 'PENDING');
    assert.equal(
      classifyLocationFreshness({ latitude: -23.55, longitude: -46.63, capturedAt: nowMs - 30_000 }, nowMs),
      'CURRENT',
    );
    assert.equal(
      classifyLocationFreshness(
        { latitude: -23.55, longitude: -46.63, capturedAt: nowMs - MAX_FRESH_LOCATION_AGE_MS - 1_000 },
        nowMs,
      ),
      'STALE',
    );

    assert.equal(sanitizePublicDeviceLabel(''), 'Pulseira SOS');
    assert.equal(sanitizePublicDeviceLabel('PULSEIRA-A1B2C3'), 'Pulseira SOS');
    assert.equal(sanitizePublicDeviceLabel('sos-evt-12345'), 'Pulseira SOS');
    assert.equal(sanitizePublicDeviceLabel('Pulseira da Maria'), 'Pulseira da Maria');
  });
});
