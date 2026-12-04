package br.edu.pulseirasos.android.data.mapper

import br.edu.pulseirasos.android.data.local.entity.EmergencyContactEntity
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PairedDeviceEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SessionLocationSampleEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.ConnectionState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationSyncStatus
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PendingOperation
import br.edu.pulseirasos.android.domain.model.PendingOperationStatus
import br.edu.pulseirasos.android.domain.model.PendingOperationType
import br.edu.pulseirasos.android.domain.model.PersistedLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosEvent
import br.edu.pulseirasos.android.domain.model.SosEventProcessingState
import br.edu.pulseirasos.android.domain.model.SosState
import java.time.Instant

fun PairedDeviceEntity.toDomain(): PairedDevice = PairedDevice(
    deviceId = deviceId,
    displayName = displayName,
    bluetoothAddress = bluetoothAddress,
    associationId = associationId,
    lastKnownBattery = lastKnownBattery,
    lastPhoneLocationState = runCatching { PhoneLocationState.valueOf(lastPhoneLocationState) }
        .getOrDefault(PhoneLocationState.UNKNOWN),
    lastPhoneLocationReceivedAt = lastPhoneLocationReceivedAtEpochMs?.let(Instant::ofEpochMilli),
    lastSeenAt = lastSeenAtEpochMs?.let(Instant::ofEpochMilli),
    connectionState = runCatching { ConnectionState.valueOf(connectionState) }
        .getOrDefault(ConnectionState.DISCONNECTED),
    firmwareVersion = firmwareVersion,
    isPrimary = isPrimary,
    isSimulatedDemo = isSimulatedDemo,
)

fun PairedDevice.toEntity(): PairedDeviceEntity = PairedDeviceEntity(
    deviceId = deviceId,
    displayName = displayName,
    bluetoothAddress = bluetoothAddress,
    associationId = associationId,
    lastKnownBattery = lastKnownBattery,
    lastPhoneLocationState = lastPhoneLocationState.name,
    lastPhoneLocationReceivedAtEpochMs = lastPhoneLocationReceivedAt?.toEpochMilli(),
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
    email = email,
)

fun EmergencyContact.toEntity(): EmergencyContactEntity = EmergencyContactEntity(
    contactId = contactId,
    name = name,
    phoneE164 = phoneE164,
    isVerified = isVerified,
    notificationOptIn = notificationOptIn,
    isPrimary = isPrimary,
    email = email,
)

fun SosEventEntity.toDomain(): SosEvent = SosEvent(
    eventId = eventId,
    deviceId = deviceId,
    deviceSequence = deviceSequence,
    protocolVersion = protocolVersion,
    receivedAt = Instant.ofEpochMilli(receivedAtEpochMs),
    locationAvailable = locationAvailable,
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
    locationAvailable = locationAvailable,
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
    phoneLocationState = runCatching { PhoneLocationState.valueOf(phoneLocationState) }
        .getOrDefault(PhoneLocationState.UNKNOWN),
    alertState = runCatching { AlertDeliveryState.valueOf(alertState) }
        .getOrDefault(AlertDeliveryState.NOT_REQUESTED),
    trackingUrl = trackingUrl,
    lastLocationSequence = lastLocationSequence,
    lastPhoneLocationState = lastPhoneLocationState?.let {
        runCatching { PhoneLocationState.valueOf(it) }.getOrDefault(PhoneLocationState.UNKNOWN)
    },
    expiresAt = expiresAtEpochMs?.let(Instant::ofEpochMilli),
    coordinateRetentionUntil = coordinateRetentionUntilEpochMs?.let(Instant::ofEpochMilli),
    isSimulatedDemo = isSimulatedDemo,
)

fun EmergencySession.toEntity(): EmergencySessionEntity = EmergencySessionEntity(
    emergencyId = emergencyId,
    eventId = eventId,
    startedAtEpochMs = startedAt.toEpochMilli(),
    endedAtEpochMs = endedAt?.toEpochMilli(),
    sessionState = sessionState.name,
    phoneLocationState = phoneLocationState.name,
    alertState = alertState.name,
    trackingUrl = trackingUrl,
    lastLocationSequence = lastLocationSequence,
    lastPhoneLocationState = lastPhoneLocationState?.name,
    expiresAtEpochMs = expiresAt?.toEpochMilli(),
    coordinateRetentionUntilEpochMs = coordinateRetentionUntil?.toEpochMilli(),
    isSimulatedDemo = isSimulatedDemo,
)

fun SessionLocationSampleEntity.toDomain(): PersistedLocationSample = PersistedLocationSample(
    sampleId = sampleId,
    emergencyId = emergencyId,
    eventId = eventId,
    sequence = sequence,
    latitude = latitude,
    longitude = longitude,
    accuracyMeters = accuracyMeters,
    capturedAt = Instant.ofEpochMilli(capturedAtEpochMs),
    receivedAt = Instant.ofEpochMilli(receivedAtEpochMs),
    provider = provider,
    isMock = isMock,
    origin = runCatching { LocationOrigin.valueOf(origin) }.getOrDefault(LocationOrigin.PHONE),
    syncStatus = runCatching { LocationSyncStatus.valueOf(syncStatus) }.getOrDefault(LocationSyncStatus.PENDING_BACKEND),
    retainUntil = retainUntilEpochMs?.let(Instant::ofEpochMilli),
)

fun PersistedLocationSample.toEntity(): SessionLocationSampleEntity = SessionLocationSampleEntity(
    sampleId = sampleId,
    emergencyId = emergencyId,
    eventId = eventId,
    sequence = sequence,
    latitude = latitude,
    longitude = longitude,
    accuracyMeters = accuracyMeters,
    capturedAtEpochMs = capturedAt.toEpochMilli(),
    receivedAtEpochMs = receivedAt.toEpochMilli(),
    provider = provider,
    isMock = isMock,
    origin = origin.name,
    syncStatus = syncStatus.name,
    retainUntilEpochMs = retainUntil?.toEpochMilli(),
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
