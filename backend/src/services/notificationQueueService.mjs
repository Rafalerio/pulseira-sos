import { redactSecrets, sha256Hex } from '../config.mjs';
import { buildEmergencyAlertMessage, buildEmergencyEmailPayload } from '../gateways/alertGateway.mjs';

export const NOTIFICATION_TYPE_EMERGENCY_SOS = 'EMERGENCY_SOS';

const ACTIVE_SESSION_STATES = new Set([
  'CREATED',
  'ACTIVE',
  'SESSION_CREATED',
  'WAITING_LOCATION',
  'TRACKING',
  'DEGRADED',
]);

export function computeDeliverySummary(tasks) {
  const list = Array.isArray(tasks) ? tasks : [];
  let pending = 0;
  let accepted = 0;
  let sent = 0;
  let delivered = 0;
  let failed = 0;
  let cancelled = 0;
  let uncertain = 0;

  for (const task of list) {
    if (task.queueState === 'OUTCOME_UNCERTAIN') {
      uncertain += 1;
      continue;
    }
    switch (task.alertState) {
      case 'ALERT_DELIVERED':
        delivered += 1;
        break;
      case 'ALERT_SENT':
        sent += 1;
        break;
      case 'ALERT_ACCEPTED':
        accepted += 1;
        break;
      case 'ALERT_FAILED':
      case 'FAILED':
        failed += 1;
        break;
      case 'CANCELLED_SESSION_ENDED':
        cancelled += 1;
        break;
      default:
        pending += 1;
        break;
    }
  }

  let aggregateAlertState = 'ALERT_PENDING';
  if (list.length === 0) {
    aggregateAlertState = 'ALERT_FAILED';
  } else if (delivered > 0) {
    aggregateAlertState = 'ALERT_DELIVERED';
  } else if (sent > 0) {
    aggregateAlertState = 'ALERT_SENT';
  } else if (accepted > 0) {
    aggregateAlertState = 'ALERT_ACCEPTED';
  } else if (
    uncertain === 0 &&
    (failed === list.length ||
      cancelled === list.length ||
      (failed + cancelled === list.length && pending === 0))
  ) {
    aggregateAlertState = 'ALERT_FAILED';
  }

  return {
    totalEligible: list.length,
    pending,
    accepted,
    sent,
    delivered,
    failed,
    cancelled,
    uncertain,
    hasUncertainOutcome: uncertain > 0,
    hasPartialFailure: failed > 0 && (delivered > 0 || sent > 0 || accepted > 0 || pending > 0 || uncertain > 0),
    aggregateAlertState,
  };
}

/**
 * Fila persistente e idempotente de notificações por contato e por tentativa.
 *
 * Semântica honesta de falha/reinício:
 * - Não é possível garantir entrega exatamente uma vez quando há queda de rede ou reinício entre o POST HTTP
 *   e a gravação local da resposta, especialmente em provedores sem replay completo de resposta.
 * - Tarefas interrompidas em `IN_PROGRESS` sem `providerMessageId` NUNCA sofrem reenvio automático cego:
 *   - Se o provedor suportar idempotência e a tarefa ainda estiver dentro da janela segura de TTL com a
 *     mesma `idempotencyKey`, executa uma única reconciliação explícita com a mesma chave;
 *   - Caso contrário (provedor não idempotente, TTL expirado, outro provedor ou `duplicate_parameter`),
 *     marca `OUTCOME_UNCERTAIN` e bloqueia reenvio automático para evitar mensagens duplicadas.
 */
export class NotificationQueueService {
  constructor({ storage, alertGateway, config }) {
    this.storage = storage;
    this.alertGateway = alertGateway;
    this.config = config;
  }

  buildIdempotencyKey(emergencyId, contactId, notificationType = NOTIFICATION_TYPE_EMERGENCY_SOS) {
    return `${emergencyId}:${contactId}:${notificationType}`;
  }

  async enqueueEmergencyNotifications({
    emergencyId,
    ownerId,
    ownerDisplayName,
    ownerConsentGiven,
    triggeredAtMs,
    trackingUrl,
    eligibleContacts,
    nowMs = Date.now(),
  }) {
    const emailPayload = buildEmergencyEmailPayload({
      triggeredAtMs,
      trackingUrl,
    });
    const legacyAlertPayload = buildEmergencyAlertMessage({
      ownerDisplayName,
      ownerConsentGiven,
      triggeredAtMs,
      trackingUrl,
    });

    const createdOrExistingTasks = [];
    await this.storage.runTransaction(async (tx) => {
      for (const contact of eligibleContacts) {
        const idempotencyKey = this.buildIdempotencyKey(
          emergencyId,
          contact.contactId,
          NOTIFICATION_TYPE_EMERGENCY_SOS,
        );
        const taskId = sha256Hex(idempotencyKey);
        const existing = await tx.getNotificationTask(taskId);
        if (existing) {
          createdOrExistingTasks.push(existing);
          continue;
        }
        const channel = contact.email ? 'EMAIL' : 'WHATSAPP';
        const task = {
          taskId,
          idempotencyKey,
          emergencyId,
          ownerId,
          contactId: contact.contactId,
          contactName: contact.name,
          channel,
          contactEmail: contact.email || null,
          phoneE164: contact.phoneE164 || null,
          isPrimary: Boolean(contact.isPrimary),
          notificationType: NOTIFICATION_TYPE_EMERGENCY_SOS,
          queueState: 'PENDING',
          alertState: 'ALERT_PENDING',
          provider: null,
          providerMessageId: null,
          uncertainOutcome: false,
          providerConfirmedDuplicate: false,
          attemptCount: 0,
          maxAttempts: this.config.queue.maxAttempts,
          nextAttemptAtMs: nowMs,
          createdAtMs: nowMs,
          updatedAtMs: nowMs,
          lastErrorCode: null,
          lastErrorMessage: null,
          messageContext: {
            subject: emailPayload.subject,
            ownerLabel: legacyAlertPayload.ownerLabel,
            formattedTime: emailPayload.formattedTime,
            trackingUrl,
            text: emailPayload.text,
            bodyText: channel === 'EMAIL' ? emailPayload.text : legacyAlertPayload.bodyText,
            html: emailPayload.html,
          },
          attempts: [],
        };
        await tx.saveNotificationTask(taskId, task);
        if (typeof tx.saveAuditEvent === 'function') {
          const auditId = `aud_${sha256Hex(`${taskId}:enqueue`).slice(0, 20)}`;
          await tx.saveAuditEvent(auditId, {
            auditId,
            emergencyId,
            ownerId,
            eventType: 'NOTIFICATION_ENQUEUED',
            channel,
            contactId: contact.contactId,
            occurredAtMs: nowMs,
          });
        }
        createdOrExistingTasks.push(task);
      }
    });

    await this.syncSessionAggregateAlertState(emergencyId, nowMs);
    return createdOrExistingTasks;
  }

  _canDispatchForSession(session, nowMs) {
    if (!session) return { allowed: false, reason: 'Sessão inexistente' };
    if (session.endedAtMs || session.sessionState === 'CLOSED' || session.sessionState === 'EXPIRED' || session.sessionState === 'CLOSING') {
      return { allowed: false, reason: 'Sessão já encerrada ou em encerramento' };
    }
    if (!ACTIVE_SESSION_STATES.has(session.sessionState)) {
      return { allowed: false, reason: `Estado da sessão não permite envio (${session.sessionState})` };
    }
    if (typeof session.expiresAtMs === 'number' && nowMs >= session.expiresAtMs) {
      return { allowed: false, reason: 'Sessão expirada pelo tempo limite' };
    }
    return { allowed: true };
  }

  _computeBackoffDelayMs(attemptNumber) {
    const exp = Math.pow(2, Math.max(0, attemptNumber - 1));
    return Math.min(this.config.queue.maxDelayMs, this.config.queue.baseDelayMs * exp);
  }

  _buildDispatchPayload(task) {
    return {
      emergencyId: task.emergencyId,
      contact: {
        contactId: task.contactId,
        name: task.contactName,
        email: task.contactEmail || null,
        phoneE164: task.phoneE164 || null,
        isPrimary: task.isPrimary,
      },
      message: task.messageContext,
      idempotencyKey: task.idempotencyKey,
    };
  }

  _resolveInFlightMetadata(task, nowMs) {
    const idempotencySpec = this.alertGateway?.idempotencySupport || {};
    const providerKey =
      idempotencySpec.supported && typeof this.alertGateway.resolveProviderIdempotencyKey === 'function'
        ? this.alertGateway.resolveProviderIdempotencyKey(task.idempotencyKey)
        : task.idempotencyKey;
    return {
      inFlightProvider: this.alertGateway?.providerName || null,
      inFlightDispatchStartedAtMs: nowMs,
      inFlightIdempotencyKey: providerKey,
      inFlightIdempotencySupported: Boolean(idempotencySpec.supported),
      inFlightIdempotencyTtlMs: Number(idempotencySpec.ttlMs || 0),
    };
  }

  _clearedInFlightFields() {
    return {
      inFlightProvider: null,
      inFlightDispatchStartedAtMs: null,
      inFlightIdempotencyKey: null,
      inFlightIdempotencySupported: false,
      inFlightIdempotencyTtlMs: 0,
    };
  }

  _isEligibleForIdempotentReconciliation(task, nowMs) {
    const idempotencySpec = this.alertGateway?.idempotencySupport || {};
    if (!idempotencySpec.supported) return { eligible: false, reason: 'PROVIDER_NOT_IDEMPOTENT' };
    if (!task.inFlightProvider || task.inFlightProvider !== this.alertGateway.providerName) {
      return { eligible: false, reason: 'IN_FLIGHT_PROVIDER_MISMATCH' };
    }
    if (task.inFlightIdempotencySupported !== true || !task.inFlightIdempotencyKey) {
      return { eligible: false, reason: 'MISSING_IN_FLIGHT_IDEMPOTENCY_KEY' };
    }
    const startedAtMs = Number(task.inFlightDispatchStartedAtMs || 0);
    const effectiveTtlMs = Math.min(
      Number(task.inFlightIdempotencyTtlMs || 0),
      Number(idempotencySpec.ttlMs || 0),
    );
    if (startedAtMs <= 0 || effectiveTtlMs <= 0) {
      return { eligible: false, reason: 'INVALID_IDEMPOTENCY_TTL' };
    }
    const elapsedMs = nowMs - startedAtMs;
    const safetyMarginMs = Math.min(Math.floor(effectiveTtlMs * 0.1), 5 * 60 * 1000);
    if (elapsedMs < 0 || elapsedMs >= effectiveTtlMs - safetyMarginMs) {
      return { eligible: false, reason: 'IDEMPOTENCY_TTL_WINDOW_EXCEEDED' };
    }
    return { eligible: true };
  }

  async _invokeGateway(task) {
    const dispatchPayload = this._buildDispatchPayload(task);
    return task.channel === 'EMAIL' && typeof this.alertGateway.sendEmergencyEmail === 'function'
      ? this.alertGateway.sendEmergencyEmail(dispatchPayload)
      : this.alertGateway.sendEmergencyAlert(dispatchPayload);
  }

  async _persistGatewayOutcome(taskId, taskSnapshot, attemptNumber, gatewayRes, nowMs, { isReconciliation = false } = {}) {
    const sanitizedMsg = gatewayRes.sanitizedMessage ? redactSecrets(gatewayRes.sanitizedMessage) : null;
    const attemptRecord = {
      attempt: attemptNumber,
      attemptedAtMs: nowMs,
      provider: gatewayRes.provider || this.alertGateway.providerName,
      outcome: gatewayRes.outcome,
      reconciliation: isReconciliation,
      providerMessageId: gatewayRes.providerMessageId || null,
      errorCode: gatewayRes.errorCode || null,
      errorMessage: sanitizedMsg,
    };

    const updatedTask = await this.storage.runTransaction(async (tx) => {
      const latest = (await tx.getNotificationTask(taskId)) || taskSnapshot;
      const attempts = [...(latest.attempts || []), attemptRecord];

      if (gatewayRes.outcome === 'ACCEPTED') {
        const nextAlertState = latest.alertState === 'ALERT_PENDING' ? 'ALERT_ACCEPTED' : latest.alertState;
        const acceptedDoc = {
          ...latest,
          ...this._clearedInFlightFields(),
          queueState: 'DISPATCHED',
          alertState: nextAlertState,
          provider: gatewayRes.provider || this.alertGateway.providerName,
          providerMessageId: gatewayRes.providerMessageId || latest.providerMessageId,
          acceptedAtMs: gatewayRes.acceptedAtMs || nowMs,
          uncertainOutcome: false,
          providerConfirmedDuplicate: false,
          attemptCount: attemptNumber,
          nextAttemptAtMs: null,
          lastErrorCode: null,
          lastErrorMessage: null,
          updatedAtMs: nowMs,
          attempts,
        };
        await tx.saveNotificationTask(taskId, acceptedDoc);
        if (isReconciliation && typeof tx.saveAuditEvent === 'function') {
          const auditId = `aud_${sha256Hex(`${taskId}:reconcile:${nowMs}`).slice(0, 20)}`;
          await tx.saveAuditEvent(auditId, {
            auditId,
            emergencyId: latest.emergencyId,
            ownerId: latest.ownerId,
            eventType: 'NOTIFICATION_RECONCILED_ACCEPTED',
            taskId,
            occurredAtMs: nowMs,
          });
        }
        return acceptedDoc;
      }

      if (gatewayRes.outcome === 'ALREADY_ACCEPTED_DUPLICATE') {
        const uncertainDupDoc = {
          ...latest,
          ...this._clearedInFlightFields(),
          queueState: 'OUTCOME_UNCERTAIN',
          provider: gatewayRes.provider || this.alertGateway.providerName,
          uncertainOutcome: true,
          providerConfirmedDuplicate: true,
          attemptCount: attemptNumber,
          nextAttemptAtMs: null,
          lastErrorCode: gatewayRes.errorCode || 'PROVIDER_DUPLICATE_REJECTED',
          lastErrorMessage:
            sanitizedMsg ||
            'Provedor confirmou que a chave idempotente já foi utilizada anteriormente; reenvio bloqueado.',
          updatedAtMs: nowMs,
          attempts,
        };
        await tx.saveNotificationTask(taskId, uncertainDupDoc);
        if (typeof tx.saveAuditEvent === 'function') {
          const auditId = `aud_${sha256Hex(`${taskId}:dup:${nowMs}`).slice(0, 20)}`;
          await tx.saveAuditEvent(auditId, {
            auditId,
            emergencyId: latest.emergencyId,
            ownerId: latest.ownerId,
            eventType: 'NOTIFICATION_RECONCILED_DUPLICATE_GUARD',
            taskId,
            occurredAtMs: nowMs,
          });
        }
        return uncertainDupDoc;
      }

      const currentSession = await tx.getEmergencySession(taskSnapshot.emergencyId);
      const sessionStillActive =
        this._canDispatchForSession(currentSession, nowMs).allowed &&
        latest.queueState !== 'CANCELLED_SESSION_ENDED';

      if (!sessionStillActive) {
        const cancelledDoc = {
          ...latest,
          ...this._clearedInFlightFields(),
          queueState: isReconciliation ? 'OUTCOME_UNCERTAIN' : 'CANCELLED_SESSION_ENDED',
          alertState: isReconciliation
            ? latest.alertState
            : latest.alertState === 'ALERT_PENDING'
              ? 'ALERT_FAILED'
              : latest.alertState,
          uncertainOutcome: isReconciliation,
          provider: gatewayRes.provider || this.alertGateway.providerName,
          attemptCount: attemptNumber,
          nextAttemptAtMs: null,
          lastErrorCode: 'SESSION_ENDED',
          lastErrorMessage: 'Sessão encerrada durante processamento da notificação',
          updatedAtMs: nowMs,
          attempts,
        };
        await tx.saveNotificationTask(taskId, cancelledDoc);
        return cancelledDoc;
      }

      if (isReconciliation && gatewayRes.outcome === 'TRANSIENT_FAILURE') {
        const uncertainRetryBlockedDoc = {
          ...latest,
          ...this._clearedInFlightFields(),
          queueState: 'OUTCOME_UNCERTAIN',
          provider: gatewayRes.provider || this.alertGateway.providerName,
          uncertainOutcome: true,
          attemptCount: attemptNumber,
          nextAttemptAtMs: null,
          lastErrorCode: 'RECONCILIATION_TRANSIENT_FAILURE',
          lastErrorMessage:
            sanitizedMsg ||
            'Falha transitória ao reconciliar tarefa IN_PROGRESS; reenvio automático interrompido para evitar duplicidade.',
          updatedAtMs: nowMs,
          attempts,
        };
        await tx.saveNotificationTask(taskId, uncertainRetryBlockedDoc);
        if (typeof tx.saveAuditEvent === 'function') {
          const auditId = `aud_${sha256Hex(`${taskId}:uncertain_transient:${nowMs}`).slice(0, 20)}`;
          await tx.saveAuditEvent(auditId, {
            auditId,
            emergencyId: latest.emergencyId,
            ownerId: latest.ownerId,
            eventType: 'NOTIFICATION_OUTCOME_UNCERTAIN',
            reason: 'RECONCILIATION_TRANSIENT_FAILURE',
            taskId,
            occurredAtMs: nowMs,
          });
        }
        return uncertainRetryBlockedDoc;
      }

      const maxAttempts = latest.maxAttempts || this.config.queue.maxAttempts;
      const canRetry = !isReconciliation && gatewayRes.outcome === 'TRANSIENT_FAILURE' && attemptNumber < maxAttempts;
      const nextRetryMs = canRetry ? nowMs + this._computeBackoffDelayMs(attemptNumber) : null;

      const failedOrRetryDoc = {
        ...latest,
        ...this._clearedInFlightFields(),
        queueState: canRetry ? 'RETRY_SCHEDULED' : 'FAILED_FINAL',
        alertState: canRetry ? latest.alertState : 'ALERT_FAILED',
        uncertainOutcome: false,
        provider: gatewayRes.provider || this.alertGateway.providerName,
        attemptCount: attemptNumber,
        nextAttemptAtMs: nextRetryMs,
        lastErrorCode: gatewayRes.errorCode || 'DISPATCH_ERROR',
        lastErrorMessage: sanitizedMsg,
        updatedAtMs: nowMs,
        attempts,
      };
      await tx.saveNotificationTask(taskId, failedOrRetryDoc);
      return failedOrRetryDoc;
    });

    await this.syncSessionAggregateAlertState(updatedTask.emergencyId, nowMs);
    return updatedTask;
  }

  async processTask(taskId, nowMs = Date.now()) {
    const claimed = await this.storage.runTransaction(async (tx) => {
      const task = await tx.getNotificationTask(taskId);
      if (!task) return { skip: true };
      if (!['PENDING', 'RETRY_SCHEDULED'].includes(task.queueState)) {
        return { skip: true, task };
      }
      if (typeof task.nextAttemptAtMs === 'number' && nowMs < task.nextAttemptAtMs) {
        return { skip: true, task };
      }
      if (task.providerMessageId && ['ALERT_ACCEPTED', 'ALERT_SENT', 'ALERT_DELIVERED'].includes(task.alertState)) {
        return { skip: true, task };
      }

      const session = await tx.getEmergencySession(task.emergencyId);
      const sessionCheck = this._canDispatchForSession(session, nowMs);
      if (!sessionCheck.allowed) {
        const cancelled = {
          ...task,
          ...this._clearedInFlightFields(),
          queueState: 'CANCELLED_SESSION_ENDED',
          alertState: task.alertState === 'ALERT_PENDING' ? 'ALERT_FAILED' : task.alertState,
          lastErrorCode: 'SESSION_INACTIVE',
          lastErrorMessage: sessionCheck.reason,
          updatedAtMs: nowMs,
        };
        await tx.saveNotificationTask(taskId, cancelled);
        return { skip: true, cancelled: true, task: cancelled };
      }

      const inProgress = {
        ...task,
        queueState: 'IN_PROGRESS',
        ...this._resolveInFlightMetadata(task, nowMs),
        updatedAtMs: nowMs,
      };
      await tx.saveNotificationTask(taskId, inProgress);
      return { skip: false, task: inProgress };
    });

    if (claimed.cancelled && claimed.task) {
      await this.syncSessionAggregateAlertState(claimed.task.emergencyId, nowMs);
      return claimed.task;
    }
    if (claimed.skip) {
      return claimed.task || null;
    }

    const task = claimed.task;
    const attemptNumber = (task.attemptCount || 0) + 1;
    const gatewayRes = await this._invokeGateway(task);
    return this._persistGatewayOutcome(taskId, task, attemptNumber, gatewayRes, nowMs, {
      isReconciliation: false,
    });
  }

  async _reconcileInProgressIdempotently(task, nowMs) {
    const claimed = await this.storage.runTransaction(async (tx) => {
      const latest = await tx.getNotificationTask(task.taskId);
      if (!latest || latest.queueState !== 'IN_PROGRESS' || latest.providerMessageId) {
        return { skip: true, task: latest };
      }
      const next = {
        ...latest,
        queueState: 'RECONCILING',
        updatedAtMs: nowMs,
      };
      await tx.saveNotificationTask(task.taskId, next);
      return { skip: false, task: next };
    });
    if (claimed.skip || !claimed.task) {
      return claimed.task || null;
    }
    const attemptNumber = (claimed.task.attemptCount || 0) + 1;
    const gatewayRes = await this._invokeGateway(claimed.task);
    return this._persistGatewayOutcome(task.taskId, claimed.task, attemptNumber, gatewayRes, nowMs, {
      isReconciliation: true,
    });
  }

  async _markOutcomeUncertain(task, errorCode, errorMessage, nowMs) {
    const saved = await this.storage.runTransaction(async (tx) => {
      const latest = (await tx.getNotificationTask(task.taskId)) || task;
      if (latest.queueState !== 'IN_PROGRESS' || latest.providerMessageId) {
        return latest;
      }
      const uncertainDoc = {
        ...latest,
        ...this._clearedInFlightFields(),
        queueState: 'OUTCOME_UNCERTAIN',
        uncertainOutcome: true,
        nextAttemptAtMs: null,
        lastErrorCode: errorCode,
        lastErrorMessage: errorMessage,
        updatedAtMs: nowMs,
      };
      await tx.saveNotificationTask(task.taskId, uncertainDoc);
      if (typeof tx.saveAuditEvent === 'function') {
        const auditId = `aud_${sha256Hex(`${task.taskId}:uncertain:${nowMs}:${errorCode}`).slice(0, 20)}`;
        await tx.saveAuditEvent(auditId, {
          auditId,
          emergencyId: latest.emergencyId,
          ownerId: latest.ownerId,
          eventType: 'NOTIFICATION_OUTCOME_UNCERTAIN',
          reason: errorCode,
          taskId: task.taskId,
          occurredAtMs: nowMs,
        });
      }
      return uncertainDoc;
    });
    await this.syncSessionAggregateAlertState(saved.emergencyId, nowMs);
    return saved;
  }

  async processPendingForEmergency(emergencyId, nowMs = Date.now()) {
    const tasks = await this.storage.listNotificationTasksByEmergency(emergencyId);
    const results = [];
    for (const task of tasks) {
      if (['PENDING', 'RETRY_SCHEDULED'].includes(task.queueState)) {
        results.push(await this.processTask(task.taskId, nowMs));
      }
    }
    return results;
  }

  /**
   * Recupera tarefas após reinicialização do backend:
   * - `IN_PROGRESS` com `providerMessageId`: promove para `DISPATCHED` sem reenviar.
   * - `IN_PROGRESS` sem `providerMessageId` (resultado incerto): NÃO faz reenvio cego;
   *   tenta reconciliação apenas quando há suporte idempotente ativo dentro da margem de TTL
   *   com a mesma chave persistida; fora dessa condição, marca `OUTCOME_UNCERTAIN`.
   * - `PENDING` e `RETRY_SCHEDULED`: retoma processamento normal dentro do backoff e estado ativo da sessão.
   */
  async recoverAfterRestart(nowMs = Date.now()) {
    const allTasks = await this.storage.listAllNotificationTasks();
    const touched = [];

    for (const task of allTasks) {
      if (task.queueState !== 'IN_PROGRESS') continue;

      if (task.providerMessageId) {
        const promoted = await this.storage.runTransaction(async (tx) => {
          const latest = (await tx.getNotificationTask(task.taskId)) || task;
          if (latest.queueState !== 'IN_PROGRESS' || !latest.providerMessageId) return latest;
          const nextDoc = {
            ...latest,
            ...this._clearedInFlightFields(),
            queueState: 'DISPATCHED',
            alertState: latest.alertState === 'ALERT_PENDING' ? 'ALERT_ACCEPTED' : latest.alertState,
            uncertainOutcome: false,
            nextAttemptAtMs: null,
            updatedAtMs: nowMs,
          };
          await tx.saveNotificationTask(task.taskId, nextDoc);
          if (typeof tx.saveAuditEvent === 'function') {
            const auditId = `aud_${sha256Hex(`${task.taskId}:recovered_accepted:${nowMs}`).slice(0, 20)}`;
            await tx.saveAuditEvent(auditId, {
              auditId,
              emergencyId: latest.emergencyId,
              ownerId: latest.ownerId,
              eventType: 'NOTIFICATION_RECOVERED_ALREADY_ACCEPTED',
              taskId: task.taskId,
              occurredAtMs: nowMs,
            });
          }
          return nextDoc;
        });
        await this.syncSessionAggregateAlertState(promoted.emergencyId, nowMs);
        continue;
      }

      const session = await this.storage.getEmergencySession(task.emergencyId);
      const sessionCheck = this._canDispatchForSession(session, nowMs);
      if (!sessionCheck.allowed) {
        const marked = await this._markOutcomeUncertain(
          task,
          'IN_PROGRESS_UNCERTAIN_SESSION_ENDED',
          'Sessão encerrada ou expirada enquanto envio estava em andamento sem ID retornado; reenvio bloqueado.',
          nowMs,
        );
        touched.push(marked);
        continue;
      }

      const eligibility = this._isEligibleForIdempotentReconciliation(task, nowMs);
      if (eligibility.eligible) {
        const reconciled = await this._reconcileInProgressIdempotently(task, nowMs);
        if (reconciled) touched.push(reconciled);
      } else {
        const marked = await this._markOutcomeUncertain(
          task,
          'CRASH_DURING_IN_PROGRESS_UNCERTAIN',
          `Interrupção durante envio ao provedor sem ID retornado (${eligibility.reason}); reenvio automático bloqueado para evitar duplicidade.`,
          nowMs,
        );
        touched.push(marked);
      }
    }

    const refreshed = await this.storage.listAllNotificationTasks();
    for (const task of refreshed) {
      if (['PENDING', 'RETRY_SCHEDULED'].includes(task.queueState) && (task.nextAttemptAtMs ?? 0) <= nowMs) {
        const res = await this.processTask(task.taskId, nowMs);
        if (res) touched.push(res);
      }
    }
    return touched;
  }

  async cancelPendingForEmergency(emergencyId, reason, nowMs = Date.now()) {
    const tasks = await this.storage.listNotificationTasksByEmergency(emergencyId);
    for (const task of tasks) {
      if (['PENDING', 'RETRY_SCHEDULED'].includes(task.queueState) && !task.providerMessageId) {
        await this.storage.saveNotificationTask(task.taskId, {
          ...task,
          ...this._clearedInFlightFields(),
          queueState: 'CANCELLED_SESSION_ENDED',
          alertState: task.alertState === 'ALERT_PENDING' ? 'ALERT_FAILED' : task.alertState,
          lastErrorCode: 'SESSION_ENDED',
          lastErrorMessage: reason || 'Sessão encerrada antes do envio',
          nextAttemptAtMs: null,
          updatedAtMs: nowMs,
        });
      } else if (task.queueState === 'IN_PROGRESS' && !task.providerMessageId) {
        await this.storage.saveNotificationTask(task.taskId, {
          ...task,
          ...this._clearedInFlightFields(),
          queueState: 'OUTCOME_UNCERTAIN',
          uncertainOutcome: true,
          lastErrorCode: 'IN_PROGRESS_UNCERTAIN_SESSION_ENDED',
          lastErrorMessage:
            reason || 'Sessão encerrada enquanto tentativa estava em andamento sem ID confirmado',
          nextAttemptAtMs: null,
          updatedAtMs: nowMs,
        });
      }
    }
    return this.syncSessionAggregateAlertState(emergencyId, nowMs);
  }

  async syncSessionAggregateAlertState(emergencyId, nowMs = Date.now()) {
    const tasks = await this.storage.listNotificationTasksByEmergency(emergencyId);
    const summary = computeDeliverySummary(tasks);

    await this.storage.runTransaction(async (tx) => {
      const session = await tx.getEmergencySession(emergencyId);
      if (session) {
        await tx.saveEmergencySession(emergencyId, {
          ...session,
          alertState: summary.aggregateAlertState,
          deliverySummary: summary,
          updatedAtMs: Math.max(session.updatedAtMs || 0, nowMs),
        });
      }

      await tx.patchTrackingSessionRtdb(emergencyId, (rtdb) => {
        const currentService = rtdb.serviceStatus || {};
        return {
          ...rtdb,
          serviceStatus: {
            ...currentService,
            alertState: summary.aggregateAlertState,
            deliverySummary: {
              totalEligible: summary.totalEligible,
              delivered: summary.delivered,
              sent: summary.sent,
              accepted: summary.accepted,
              failed: summary.failed,
              uncertain: summary.uncertain,
              hasUncertainOutcome: summary.hasUncertainOutcome,
              hasPartialFailure: summary.hasPartialFailure,
            },
          },
        };
      });
    });

    return summary;
  }
}
