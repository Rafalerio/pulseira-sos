import {
  FIXED_COORDINATE_RETENTION_MS,
  MAX_SESSION_DURATION_MS,
  SAFE_EMERGENCY_ID_REGEX,
  SAFE_ID_REGEX,
  TOKEN_REGEX,
  generateAccessToken256,
  sha256Hex,
} from '../config.mjs';
import { ServiceError } from './contactVerificationService.mjs';

const FORBIDDEN_ARTIFICIAL_DEVICES = new Set(['PULSEIRA-SMARTPHONE']);

function isArtificialOrDemoDevice(deviceId) {
  const clean = String(deviceId || '').trim().toUpperCase();
  return !clean || FORBIDDEN_ARTIFICIAL_DEVICES.has(clean) || clean.startsWith('DEMO-');
}

/**
 * Núcleo autoritativo do fluxo SOS no backend confiável (v1.2):
 * - Somente cria sessão para dispositivo físico real associado ao proprietário autenticado;
 * - Garante idempotência 1:1 por `eventId`;
 * - Armazena apenas `SHA-256(token)` em `trackingTokens/{tokenHash}` e `tokenControl/activeTokenId`;
 * - Dispara notificações apenas para contatos com consentimento (`notificationOptIn`) E telefone verificado (`isVerified`);
 * - Emite Custom Auth Token para o portal web (`/trackingSessions/{emergencyId}`);
 * - Encerra/expira sessões com revogação imediata e retenção fixa de 96 horas (`endedAt + 96h`).
 */
export class EmergencyService {
  constructor({
    storage,
    notificationQueue,
    customTokenSigner,
    config,
  }) {
    this.storage = storage;
    this.notificationQueue = notificationQueue;
    this.customTokenSigner = customTokenSigner;
    this.config = config;
  }

  _assertOwnerAuth(authContext) {
    if (!authContext || !authContext.uid) {
      throw new ServiceError(401, 'UNAUTHENTICATED', 'Autenticação obrigatória');
    }
    if (authContext.role === 'tracking_contact' || authContext.signInProvider === 'custom') {
      throw new ServiceError(
        403,
        'TRACKING_TOKEN_FORBIDDEN',
        'Token temporário de acompanhamento não tem permissão para operar emergências',
      );
    }
    if (
      this.config.requireNonAnonymousAuth &&
      (authContext.signInProvider === 'anonymous' || authContext.signInProvider === 'unknown')
    ) {
      throw new ServiceError(403, 'ANONYMOUS_FORBIDDEN', 'Autenticação anônima não autorizada para emergências reais');
    }
  }

  async syncDevice(uid, input, nowMs = Date.now()) {
    const deviceId = String(input?.deviceId || '').trim();
    const displayName = String(input?.displayName || '').trim();
    const connectionState = String(input?.connectionState || 'BONDED').trim();

    if (isArtificialOrDemoDevice(deviceId) || !SAFE_ID_REGEX.test(deviceId)) {
      throw new ServiceError(400, 'INVALID_DEVICE_ID', 'Identificador da pulseira física inválido');
    }
    if (!displayName || displayName.length > 80) {
      throw new ServiceError(400, 'INVALID_DEVICE_NAME', 'Nome da pulseira inválido');
    }
    if (!['DISCONNECTED', 'CONNECTING', 'CONNECTED', 'BONDED'].includes(connectionState)) {
      throw new ServiceError(400, 'INVALID_CONNECTION_STATE', 'Estado de conexão inválido');
    }

    return this.storage.runTransaction(async (tx) => {
      const existing = await tx.getDevice(deviceId);
      if (existing && existing.ownerId !== uid) {
        throw new ServiceError(403, 'DEVICE_OWNED_BY_OTHER_USER', 'Esta pulseira já está vinculada a outro proprietário');
      }
      const next = {
        deviceId,
        ownerId: uid,
        displayName,
        associationId: input?.associationId ? String(input.associationId).slice(0, 128) : existing?.associationId || null,
        firmwareVersion: input?.firmwareVersion ? String(input.firmwareVersion).slice(0, 32) : existing?.firmwareVersion || null,
        lastKnownBattery:
          typeof input?.lastKnownBattery === 'number' && input.lastKnownBattery >= 0 && input.lastKnownBattery <= 100
            ? Math.round(input.lastKnownBattery)
            : existing?.lastKnownBattery ?? null,
        lastSeenAtMs: nowMs,
        connectionState,
        isPrimary: input?.isPrimary !== undefined ? Boolean(input.isPrimary) : true,
        createdAtMs: existing?.createdAtMs ?? nowMs,
        updatedAtMs: nowMs,
      };
      await tx.saveDevice(deviceId, next);
      return next;
    });
  }

  async createEmergency(authContext, request, nowMs = Date.now()) {
    this._assertOwnerAuth(authContext);
    if (request?.ownerId && request.ownerId !== authContext.uid) {
      throw new ServiceError(403, 'OWNER_MISMATCH', 'ownerId divergente do token autenticado');
    }

    const uid = authContext.uid;
    const deviceId = String(request?.deviceId || '').trim();
    const eventId = String(request?.eventId || '').trim();
    const deviceSequence = Number(request?.deviceSequence);
    const protocolVersion = Number(request?.protocolVersion ?? 1);

    if (isArtificialOrDemoDevice(deviceId) || !SAFE_ID_REGEX.test(deviceId)) {
      throw new ServiceError(400, 'ARTIFICIAL_OR_INVALID_DEVICE', 'Somente pulseira física associada válida pode iniciar SOS');
    }
    if (!SAFE_ID_REGEX.test(eventId) || eventId.startsWith('sos-app-')) {
      throw new ServiceError(400, 'INVALID_SOS_EVENT_ID', 'Identificador do evento da pulseira inválido');
    }
    if (!Number.isInteger(deviceSequence) || deviceSequence < 0) {
      throw new ServiceError(400, 'INVALID_SEQUENCE', 'deviceSequence deve ser inteiro não negativo');
    }
    if (!Number.isInteger(protocolVersion) || protocolVersion < 1 || protocolVersion > 100) {
      throw new ServiceError(400, 'INVALID_PROTOCOL_VERSION', 'protocolVersion inválida');
    }

    const txOutcome = await this.storage.runTransaction(async (tx) => {
      const device = await tx.getDevice(deviceId);
      if (!device) {
        throw new ServiceError(404, 'DEVICE_NOT_ASSOCIATED', 'Pulseira física não cadastrada para o usuário');
      }
      if (device.ownerId !== uid) {
        throw new ServiceError(403, 'DEVICE_NOT_OWNED', 'A pulseira informada pertence a outro proprietário');
      }

      const existingEvent = await tx.getSosEvent(eventId);
      if (existingEvent) {
        if (existingEvent.ownerId !== uid || existingEvent.deviceId !== deviceId) {
          throw new ServiceError(409, 'EVENT_ID_CONFLICT', 'eventId já registrado para outro dispositivo ou proprietário');
        }
        if (existingEvent.emergencyId) {
          const existingSession = await tx.getEmergencySession(existingEvent.emergencyId);
          if (existingSession) {
            return {
              reused: true,
              session: existingSession,
            };
          }
        }
      }

      const lastSeq = await tx.getLastDeviceSequence(deviceId);
      if (lastSeq !== null && deviceSequence <= lastSeq) {
        throw new ServiceError(
          409,
          'NON_MONOTONIC_SEQUENCE',
          `Sequência do evento não é monotônica crescente (${deviceSequence} <= ${lastSeq})`,
        );
      }

      const ownerProfile = (await tx.getUser(uid)) || null;
      const allContacts = await tx.listContacts(uid);
      const eligibleContacts = allContacts.filter((c) => c.notificationOptIn === true && c.isVerified === true);
      const primaryContact =
        eligibleContacts.find((c) => c.isPrimary) ||
        eligibleContacts[0] ||
        allContacts.find((c) => c.isPrimary) ||
        allContacts[0] ||
        null;

      const emergencyId = `sos-${eventId}`;
      const rawToken = generateAccessToken256();
      const tokenHash = sha256Hex(rawToken);
      const expiresAtMs = nowMs + MAX_SESSION_DURATION_MS;
      const trackingUrl = `${this.config.portalBaseUrl}/#token=${rawToken}`;
      const initialAlertState = eligibleContacts.length > 0 ? 'ALERT_PENDING' : 'FAILED';

      const sosEventDoc = {
        eventId,
        ownerId: uid,
        deviceId,
        deviceSequence,
        protocolVersion,
        receivedAtMs: Number.isFinite(Number(request?.receivedAtMs)) ? Math.min(nowMs, Number(request.receivedAtMs)) : nowMs,
        triggeredAtMs: Number.isFinite(Number(request?.triggeredAtMs)) ? Math.min(nowMs, Number(request.triggeredAtMs)) : nowMs,
        processingState: 'SESSION_CREATED',
        emergencyId,
        createdAtMs: existingEvent?.createdAtMs ?? nowMs,
      };
      await tx.saveSosEvent(eventId, sosEventDoc);

      const sessionDoc = {
        emergencyId,
        ownerId: uid,
        eventId,
        deviceId,
        deviceName: request?.deviceName || device.displayName,
        contactId: primaryContact?.contactId || 'unconfigured-contact',
        sessionState: 'ACTIVE',
        phoneLocationState: 'WAITING_PROVIDER',
        alertState: initialAlertState,
        lastLocationSequence: 0,
        lastPhoneLocationState: 'WAITING_PROVIDER',
        startedAtMs: nowMs,
        expiresAtMs,
        updatedAtMs: nowMs,
        deliverySummary: {
          totalEligible: eligibleContacts.length,
          pending: eligibleContacts.length,
          accepted: 0,
          sent: 0,
          delivered: 0,
          failed: 0,
          cancelled: 0,
          hasPartialFailure: false,
          aggregateAlertState: initialAlertState,
        },
      };
      await tx.saveEmergencySession(emergencyId, sessionDoc);

      await tx.saveTrackingToken(tokenHash, {
        tokenHash,
        emergencyId,
        ownerId: uid,
        contactId: primaryContact?.contactId || 'all-eligible',
        status: 'ACTIVE',
        createdAtMs: nowMs,
        expiresAtMs,
      });

      const rtdbDoc = {
        meta: {
          ownerId: uid,
          deviceId,
          eventId,
          status: 'ACTIVE',
          startedAt: nowMs,
          expiresAt: expiresAtMs,
        },
        serviceStatus: {
          status: 'ACTIVE',
          alertState: initialAlertState,
          deviceName: sessionDoc.deviceName,
          startedAt: nowMs,
          expiresAt: expiresAtMs,
          deliverySummary: {
            totalEligible: eligibleContacts.length,
            delivered: 0,
            sent: 0,
            accepted: 0,
            failed: 0,
            hasPartialFailure: false,
          },
        },
        tokenControl: {
          activeTokenId: tokenHash,
        },
        publicStatus: {
          phoneLocationState: 'WAITING_PROVIDER',
          ...(typeof device.lastKnownBattery === 'number' ? { batteryPercentage: device.lastKnownBattery } : {}),
          lastUpdatedAt: nowMs,
        },
      };
      await tx.saveTrackingSessionRtdb(emergencyId, rtdbDoc);

      return {
        reused: false,
        session: sessionDoc,
        trackingUrl,
        ownerProfile,
        eligibleContacts,
      };
    });

    if (txOutcome.reused) {
      const summary = await this.notificationQueue.syncSessionAggregateAlertState(txOutcome.session.emergencyId, nowMs);
      return {
        emergencyId: txOutcome.session.emergencyId,
        sessionState: txOutcome.session.sessionState,
        alertState: summary.aggregateAlertState,
        deliverySummary: summary,
        expiresAtMs: txOutcome.session.expiresAtMs,
        trackingUrl: null,
        idempotentReplay: true,
      };
    }

    if (txOutcome.eligibleContacts.length > 0) {
      await this.notificationQueue.enqueueEmergencyNotifications({
        emergencyId: txOutcome.session.emergencyId,
        ownerId: uid,
        ownerDisplayName: txOutcome.ownerProfile?.displayName || null,
        ownerConsentGiven: Boolean(txOutcome.ownerProfile?.consentAcceptedAtMs),
        triggeredAtMs: txOutcome.session.startedAtMs,
        trackingUrl: txOutcome.trackingUrl,
        eligibleContacts: txOutcome.eligibleContacts,
        nowMs,
      });
      await this.notificationQueue.processPendingForEmergency(txOutcome.session.emergencyId, nowMs);
    }

    const latestSession = await this.storage.getEmergencySession(txOutcome.session.emergencyId);
    return {
      emergencyId: latestSession.emergencyId,
      sessionState: latestSession.sessionState,
      alertState: latestSession.alertState,
      deliverySummary: latestSession.deliverySummary,
      expiresAtMs: latestSession.expiresAtMs,
      trackingUrl: txOutcome.trackingUrl,
      idempotentReplay: false,
    };
  }

  async getEmergencyStatus(authContext, emergencyId, nowMs = Date.now()) {
    this._assertOwnerAuth(authContext);
    const cleanEmergencyId = String(emergencyId || '').trim();
    if (!SAFE_EMERGENCY_ID_REGEX.test(cleanEmergencyId)) {
      throw new ServiceError(400, 'INVALID_EMERGENCY_ID', 'Identificador de emergência inválido');
    }
    const session = await this.storage.getEmergencySession(cleanEmergencyId);
    if (!session || session.ownerId !== authContext.uid) {
      throw new ServiceError(404, 'SESSION_NOT_FOUND', 'Sessão de emergência não encontrada');
    }
    if (!session.endedAtMs && typeof session.expiresAtMs === 'number' && nowMs >= session.expiresAtMs) {
      await this._finalizeSessionInternal(session.emergencyId, 'EXPIRED', session.expiresAtMs, nowMs);
      return this.storage.getEmergencySession(cleanEmergencyId);
    }
    return session;
  }

  async exchangeTrackingToken({ token }, nowMs = Date.now()) {
    const cleanToken = String(token || '').trim();
    if (!TOKEN_REGEX.test(cleanToken)) {
      throw new ServiceError(400, 'INVALID_TOKEN_FORMAT', 'Token de acompanhamento inválido');
    }

    const tokenHash = sha256Hex(cleanToken);
    const tokenDoc = await this.storage.getTrackingToken(tokenHash);
    if (!tokenDoc) {
      throw new ServiceError(403, 'TOKEN_NOT_FOUND', 'Link privado inválido, expirado ou revogado');
    }
    if (tokenDoc.status !== 'ACTIVE' || tokenDoc.revokedAtMs) {
      throw new ServiceError(403, 'TOKEN_REVOKED', 'Este link privado foi revogado');
    }
    if (typeof tokenDoc.expiresAtMs === 'number' && nowMs >= tokenDoc.expiresAtMs) {
      await this.storage.saveTrackingToken(tokenHash, {
        ...tokenDoc,
        status: 'EXPIRED',
        updatedAtMs: nowMs,
      });
      throw new ServiceError(403, 'TOKEN_EXPIRED', 'Este link privado expirou');
    }

    const session = await this.storage.getEmergencySession(tokenDoc.emergencyId);
    if (
      !session ||
      session.endedAtMs ||
      session.closeRequestedAtMs ||
      ['CLOSING', 'CLOSED', 'EXPIRED', 'FAILED'].includes(session.sessionState) ||
      (typeof session.expiresAtMs === 'number' && nowMs >= session.expiresAtMs)
    ) {
      throw new ServiceError(403, 'SESSION_INACTIVE', 'Esta sessão SOS já foi encerrada e o acesso foi revogado');
    }

    const customToken = await this.customTokenSigner(
      `contact-token-${tokenDoc.emergencyId}-${tokenHash.slice(0, 12)}`,
      {
        role: 'tracking_contact',
        emergencyId: tokenDoc.emergencyId,
        tokenId: tokenHash,
      },
    );

    // Zero PII cadastral do proprietário na resposta pública
    return {
      customToken,
      emergencyId: tokenDoc.emergencyId,
      deviceId: session.deviceId,
      expiresAtMs: session.expiresAtMs,
    };
  }

  async closeEmergency(authContext, emergencyId, nowMs = Date.now()) {
    this._assertOwnerAuth(authContext);
    const cleanEmergencyId = String(emergencyId || '').trim();
    if (!SAFE_EMERGENCY_ID_REGEX.test(cleanEmergencyId)) {
      throw new ServiceError(400, 'INVALID_EMERGENCY_ID', 'Identificador de emergência inválido');
    }
    const session = await this.storage.getEmergencySession(cleanEmergencyId);
    if (!session || session.ownerId !== authContext.uid) {
      throw new ServiceError(404, 'SESSION_NOT_FOUND', 'Sessão de emergência não encontrada');
    }
    if (session.sessionState === 'CLOSED' || session.sessionState === 'EXPIRED') {
      return session;
    }
    const isExpired = typeof session.expiresAtMs === 'number' && nowMs >= session.expiresAtMs;
    return this._finalizeSessionInternal(
      cleanEmergencyId,
      isExpired ? 'EXPIRED' : 'CLOSED',
      isExpired ? session.expiresAtMs : Math.max(nowMs, session.startedAtMs),
      nowMs,
    );
  }

  async expireOverdueSessions(nowMs = Date.now()) {
    const expired = await this.storage.listExpiredActiveSessions(nowMs);
    const finalized = [];
    for (const session of expired) {
      const isClosing = session.sessionState === 'CLOSING';
      const endMs = isClosing ? nowMs : session.expiresAtMs;
      finalized.push(
        await this._finalizeSessionInternal(
          session.emergencyId,
          isClosing ? 'CLOSED' : 'EXPIRED',
          endMs,
          nowMs,
        ),
      );
    }
    return finalized;
  }

  async purgeExpiredCoordinates(nowMs = Date.now()) {
    const due = await this.storage.listSessionsDueForPurge(nowMs);
    const purgedIds = [];
    for (const session of due) {
      await this.storage.purgeTrackingCoordinatesRtdb(session.emergencyId);
      await this.storage.saveEmergencySession(session.emergencyId, {
        ...session,
        coordinatesPurgedAtMs: nowMs,
        updatedAtMs: nowMs,
      });
      purgedIds.push(session.emergencyId);
    }
    return purgedIds;
  }

  async _finalizeSessionInternal(emergencyId, terminalStatus, endedAtMs, nowMs) {
    const retentionUntilMs = endedAtMs + FIXED_COORDINATE_RETENTION_MS;

    await this.storage.runTransaction(async (tx) => {
      const session = await tx.getEmergencySession(emergencyId);
      if (!session) return;

      await tx.saveEmergencySession(emergencyId, {
        ...session,
        sessionState: terminalStatus,
        phoneLocationState: 'INACTIVE_OUTSIDE_SOS',
        endedAtMs,
        coordinateRetentionUntilMs: retentionUntilMs,
        updatedAtMs: Math.max(nowMs, endedAtMs),
      });

      const tokens = await tx.listTrackingTokensByEmergency(emergencyId);
      for (const tok of tokens) {
        if (tok.status === 'ACTIVE') {
          await tx.saveTrackingToken(tok.tokenHash, {
            ...tok,
            status: terminalStatus === 'EXPIRED' ? 'EXPIRED' : 'REVOKED',
            revokedAtMs: endedAtMs,
          });
        }
      }

      await tx.patchTrackingSessionRtdb(emergencyId, (rtdb) => ({
        ...rtdb,
        meta: {
          ...(rtdb.meta || {}),
          status: terminalStatus,
          endedAt: endedAtMs,
          coordinateRetentionUntil: retentionUntilMs,
        },
        serviceStatus: {
          ...(rtdb.serviceStatus || {}),
          status: terminalStatus,
        },
        tokenControl: {
          activeTokenId: `REVOKED_${endedAtMs}`,
        },
        publicStatus: {
          ...(rtdb.publicStatus || {}),
          phoneLocationState: 'INACTIVE_OUTSIDE_SOS',
          lastUpdatedAt: Math.min(Math.max(nowMs, session.startedAtMs), session.expiresAtMs || nowMs),
        },
      }));
    });

    await this.notificationQueue.cancelPendingForEmergency(
      emergencyId,
      `Sessão finalizada (${terminalStatus})`,
      nowMs,
    );
    return this.storage.getEmergencySession(emergencyId);
  }
}
