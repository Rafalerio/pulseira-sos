import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  exchangeTokenForSession,
  isServiceStatusSessionActive,
  parseAccessContextFromLocationLike,
  resolveBackendBaseUrl,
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
});
