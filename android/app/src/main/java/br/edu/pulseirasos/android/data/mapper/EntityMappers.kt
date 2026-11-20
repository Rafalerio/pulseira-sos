package br.edu.pulseirasos.android.data.mapper

import br.edu.pulseirasos.android.data.local.entity.EmergencyContactEntity
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PairedDeviceEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.GnssFixType
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import java.time.Instant

fun PairedDeviceEntity.toDomain(): PairedDevice = PairedDevice(
    deviceId = deviceId,
    displayName = displayName,
    associationId = associationId,
    lastKnownBattery = lastKnownBattery,
    lastGnssFixState = runCatching { GnssFixType.valueOf(lastGnssFixState) }.getOrDefault(GnssFixType.UNKNOWN),
    lastGnssSampleReceivedAt = lastGnssSampleReceivedAtEpochMs?.let(Instant::ofEpochMilli),
    lastSeenAt = lastSeenAtEpochMs?.let(Instant::ofEpochMilli),
    connectionState = runCatching { ConnectionState.valueOf(connectionState) }.getOrDefault(ConnectionState.DISCONNECTED),
    firmwareVersion = firmwareVersion,
    isPrimary = isPrimary,
    isSimulatedDemo = isSimulatedDemo,
)

fun PairedDevice.toEntity(): PairedDeviceEntity = PairedDeviceEntity(
    deviceId = deviceId,
    displayName = displayName,
    associationId = associationId,
    lastKnownBattery = lastKnownBattery,
    lastGnssFixState = lastGnssFixState.name,
    lastGnssSampleReceivedAtEpochMs = lastGnssSampleReceivedAt?.toEpochMilli(),
    lastSeenAtEpochMs = lastSeenAt?.toEpochMilli(),
    connectionState = connectionState.name,
    firmwareVersion = firmwareVersion,
    isPrimary = isPrimary,
    isSimulatedDemo = isSimulatedDemo,
)

fun EmergencyContactEntity.toDomain(): EmergencyContact = EmergencyContact(
    contactId = contactId,
    name = name,
    phoneE164 = phoneE164,
    isVerified = isVerified,
    notificationOptIn = notificationOptIn,
    isPrimary = isPrimary,
)

fun EmergencyContact.toEntity(): EmergencyContactEntity = EmergencyContactEntity(
    contactId = contactId,
    name = name,
    phoneE164 = phoneE164,
    isVerified = isVerified,
    notificationOptIn = notificationOptIn,
    isPrimary = isPrimary,
)

fun SosEventEntity.toDomain(): SosEvent = SosEvent(
    eventId = eventId,
    deviceId = deviceId,
    deviceSequence = deviceSequence,
    protocolVersion = protocolVersion,
    receivedAt = Instant.ofEpochMilli(receivedAtEpochMs),
    gnssFixValid = gnssFixValid,
    lastLocationSequence = lastLocationSequence,
    triggeredAt = triggeredAtEpochMs?.let(Instant::ofEpochMilli),
    processingState = runCatching { SosEventProcessingState.valueOf(processingState) }
        .getOrDefault(SosEventProcessingState.TRIGGER_RECEIVED),
    emergencyId = emergencyId,
    lastError = lastError,
    isSimulatedDemo = isSimulatedDemo,
)

fun SosEvent.toEntity(): SosEventEntity = SosEventEntity(
    eventId = eventId,
    deviceId = deviceId,
    deviceSequence = deviceSequence,
    protocolVersion = protocolVersion,
    receivedAtEpochMs = receivedAt.toEpochMilli(),
    gnssFixValid = gnssFixValid,
    lastLocationSequence = lastLocationSequence,
    triggeredAtEpochMs = triggeredAt?.toEpochMilli(),
    processingState = processingState.name,
    emergencyId = emergencyId,
    lastError = lastError,
    isSimulatedDemo = isSimulatedDemo,
)

fun EmergencySessionEntity.toDomain(): EmergencySession = EmergencySession(
    emergencyId = emergencyId,
    eventId = eventId,
    startedAt = Instant.ofEpochMilli(startedAtEpochMs),
    endedAt = endedAtEpochMs?.let(Instant::ofEpochMilli),
    sessionState = runCatching { SosState.valueOf(sessionState) }.getOrDefault(SosState.FAILED),
    gnssState = runCatching { GnssFixType.valueOf(gnssState) }.getOrDefault(GnssFixType.UNKNOWN),
    alertState = runCatching { AlertDeliveryState.valueOf(alertState) }.getOrDefault(AlertDeliveryState.NOT_REQUESTED),
    trackingUrl = trackingUrl,
    lastGnssSequence = lastGnssSequence,
    lastGnssFixState = lastGnssFixState?.let {
        runCatching { GnssFixType.valueOf(it) }.getOrDefault(GnssFixType.UNKNOWN)
    },
    expiresAt = expiresAtEpochMs?.let(Instant::ofEpochMilli),
    isSimulatedDemo = isSimulatedDemo,
)

fun EmergencySession.toEntity(): EmergencySessionEntity = EmergencySessionEntity(
    emergencyId = emergencyId,
    eventId = eventId,
    startedAtEpochMs = startedAt.toEpochMilli(),
    endedAtEpochMs = endedAt?.toEpochMilli(),
    sessionState = sessionState.name,
    gnssState = gnssState.name,
    alertState = alertState.name,
    trackingUrl = trackingUrl,
    lastGnssSequence = lastGnssSequence,
    lastGnssFixState = lastGnssFixState?.name,
    expiresAtEpochMs = expiresAt?.toEpochMilli(),
    isSimulatedDemo = isSimulatedDemo,
)

fun PendingOperationEntity.toDomain(): PendingOperation = PendingOperation(
    operationId = operationId,
    operationType = runCatching { PendingOperationType.valueOf(operationType) }
        .getOrDefault(PendingOperationType.CREATE_SESSION),
    idempotencyKey = idempotencyKey,
    payloadReference = payloadReference,
    createdAt = Instant.ofEpochMilli(createdAtEpochMs),
    attemptCount = attemptCount,
    nextAttemptAt = nextAttemptAtEpochMs?.let(Instant::ofEpochMilli),
    status = runCatching { PendingOperationStatus.valueOf(status) }.getOrDefault(PendingOperationStatus.PENDING),
)

fun PendingOperation.toEntity(): PendingOperationEntity = PendingOperationEntity(
    operationId = operationId,
    operationType = operationType.name,
    idempotencyKey = idempotencyKey,
    payloadReference = payloadReference,
    createdAtEpochMs = createdAt.toEpochMilli(),
    attemptCount = attemptCount,
    nextAttemptAtEpochMs = nextAttemptAt?.toEpochMilli(),
    status = status.name,
)
