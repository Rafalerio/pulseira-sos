package br.edu.pulseirasos.android.data.remote

import br.edu.pulseirasos.android.core.security.SosPrivateAccessTokenGenerator
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.EmergencyContact
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PairedDevice
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import br.edu.pulseirasos.android.domain.repository.ContactVerificationRequestOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FirebaseBackendAndTokenTest {

    private class FakeRealtimeSessionClient(
        override var isConfigured: Boolean = true,
        var idToken: String = "firebase-owner-jwt-01",
    ) : FirebaseRealtimeSessionClient {
        val publishedSamples = mutableListOf<Pair<String, RemoteLocationSamplePayload>>()
        val publicStatusUpdates = mutableListOf<Pair<String, Map<String, Any>>>()
        val clientClosingFallbacks = mutableListOf<String>()
        var serverAlertState: AlertDeliveryState? = null

        override suspend fun currentOwnerIdToken(): Result<String> =
            if (isConfigured) Result.success(idToken) else Result.failure(IllegalStateException("Unconfigured"))

        override suspend fun publishSampleAtomic(
            emergencyId: String,
            sample: RemoteLocationSamplePayload,
            updatedAtEpochMs: Long,
            batteryPercentage: Int?,
        ): Result<Unit> {
            publishedSamples += emergencyId to sample
            return Result.success(Unit)
        }

        override suspend fun updatePublicStatus(
            emergencyId: String,
            fields: Map<String, Any>,
        ): Result<Unit> {
            publicStatusUpdates += emergencyId to fields
            return Result.success(Unit)
        }

        override suspend fun requestClientClosingFallback(emergencyId: String): Result<Unit> {
            clientClosingFallbacks += emergencyId
            return Result.success(Unit)
        }

        override suspend fun fetchAuthoritativeAlertState(emergencyId: String): AlertDeliveryState? =
            serverAlertState
    }

    private class FakeTrustedApiClient(
        override var isConfigured: Boolean = true,
    ) : TrustedBackendApiClient {
        val createdRequests = mutableListOf<BackendCreateSessionRequest>()
        val closedEmergencyIds = mutableListOf<String>()
        var failNextClose: Boolean = false
        var issuedTrackingUrl: String =
            "https://pulseira-sos.web.app/#token=pSos_9fK3vR8xL2mN7qW4zT6yB1cD5gH0jP8sU3vX6a"
        var remoteAlertState: AlertDeliveryState = AlertDeliveryState.ALERT_ACCEPTED

        override suspend fun syncDevice(idToken: String, device: PairedDevice): Result<Unit> = Result.success(Unit)

        override suspend fun upsertContact(idToken: String, contact: EmergencyContact): Result<EmergencyContact> =
            Result.success(contact.copy(isVerified = false))

        override suspend fun requestContactVerification(
            idToken: String,
            contactId: String,
        ): Result<ContactVerificationRequestOutcome> =
            Result.success(ContactVerificationRequestOutcome("ver-1", 1_733_200_600_000L, 5))

        override suspend fun confirmContactVerification(
            idToken: String,
            contactId: String,
            verificationId: String,
            code: String,
        ): Result<Boolean> = Result.success(code == "123456")

        override suspend fun createEmergency(
            idToken: String,
            request: BackendCreateSessionRequest,
        ): Result<TrustedCreateEmergencyResult> {
            createdRequests += request
            return Result.success(
                TrustedCreateEmergencyResult(
                    emergencyId = "sos-${request.eventId}",
                    sessionState = "ACTIVE",
                    alertState = remoteAlertState,
                    trackingUrl = issuedTrackingUrl,
                    expiresAtMs = Instant.parse("2026-12-02T23:00:00Z").toEpochMilli(),
                ),
            )
        }

        override suspend fun getEmergencyStatus(
            idToken: String,
            emergencyId: String,
        ): Result<TrustedEmergencyStatusResult> = Result.success(
            TrustedEmergencyStatusResult(
                emergencyId = emergencyId,
                sessionState = "ACTIVE",
                alertState = remoteAlertState,
                expiresAtMs = null,
            ),
        )

        override suspend fun closeEmergency(idToken: String, emergencyId: String): Result<Unit> {
            if (failNextClose) {
                failNextClose = false
                return Result.failure(IllegalStateException("Backend close unreachable"))
            }
            closedEmergencyIds += emergencyId
            return Result.success(Unit)
        }

        override suspend fun publishLocation(
            idToken: String,
            emergencyId: String,
            sample: PhoneLocationSample,
            batteryPercentage: Int?,
        ): Result<Unit> = Result.success(Unit)
    }

    @Test
    fun `SosPrivateAccessTokenGenerator produces unique 256-bit URL-safe tokens and fragment links`() {
        val generator = SosPrivateAccessTokenGenerator()
        val generated = (1..100).map { generator.generateToken() }.toSet()

        assertEquals(100, generated.size)
        generated.forEach { token ->
            assertEquals(43, token.length)
            assertTrue(SosPrivateAccessTokenGenerator.isValidToken(token))
        }

        val sampleToken = generated.first()
        val link = generator.buildPrivateTrackingUrl("https://pulseira-sos.web.app/", sampleToken)
        assertEquals("https://pulseira-sos.web.app/#token=$sampleToken", link)
        assertEquals(sampleToken, SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(link))
    }

    @Test
    fun `FirebaseEmergencyBackendRepository uses TrustedBackendApiClient, rejects artificial deviceId, publishes PhoneLocationSample without deviceId and revokes via server`() =
        runTest {
            var now = Instant.parse("2026-12-02T22:00:00Z")
            val rtdbClient = FakeRealtimeSessionClient()
            val trustedApi = FakeTrustedApiClient()
            val repo = FirebaseEmergencyBackendRepository(
                isDemoMode = false,
                remoteClient = rtdbClient,
                trustedApiClient = trustedApi,
                throttleConfig = LocationPublishThrottleConfig(
                    minPublishIntervalMs = 3_000L,
                    forceHeartbeatIntervalMs = 10_000L,
                    minDisplacementMeters = 3.0,
                ),
                clock = { now },
            )

            assertTrue(repo.isRealBackendConfigured)
            assertEquals(AlertGatewayMode.TRUSTED_BACKEND, repo.gatewayMode)

            // Dispositivo artificial de smartphone é bloqueado no repositório remoto
            val artificialRes = repo.createEmergency(
                BackendCreateSessionRequest(
                    deviceId = "PULSEIRA-SMARTPHONE",
                    eventId = "evt-bad",
                    protocolVersion = 1,
                    deviceSequence = 1L,
                    contactId = "contact-1",
                ),
            )
            assertTrue(artificialRes.isFailure)

            // Em offline antes do backend criar, nunca inventa trackingUrl
            assertNull(repo.prepareLocalSessionTrackingUrl("evt-001", "PULSEIRA-98D331F512AB"))

            val createRes = repo.createEmergency(
                BackendCreateSessionRequest(
                    deviceId = "PULSEIRA-98D331F512AB",
                    eventId = "evt-001",
                    protocolVersion = 1,
                    deviceSequence = 1L,
                    contactId = "contact-1",
                    deviceName = "HC-06 Principal",
                    batteryPercentage = 91,
                ),
            )
            assertTrue(createRes.isSuccess)
            val created = createRes.getOrThrow()
            assertEquals("sos-evt-001", created.emergencyId)
            assertEquals(AlertDeliveryState.ALERT_ACCEPTED, created.alertState)
            assertEquals(1, trustedApi.createdRequests.size)
            assertEquals(trustedApi.issuedTrackingUrl, created.trackingUrl)

            // 1ª amostra real publicada em /trackingSessions/{emergencyId} sem campo deviceId (v1.2)
            val s1 = PhoneLocationSample(
                latitude = -23.550520,
                longitude = -46.633308,
                accuracyMeters = 8.0f,
                capturedAt = now.minusMillis(500),
                receivedAt = now,
                provider = "fused",
                isMock = false,
                sequence = 1L,
                sessionEventId = "evt-001",
            )
            assertTrue(repo.publishLocation(created.emergencyId, s1).isSuccess)
            assertEquals(1, rtdbClient.publishedSamples.size)
            val (publishedEmergencyId, payload1) = rtdbClient.publishedSamples.single()
            assertEquals("sos-evt-001", publishedEmergencyId)
            assertFalse(payload1.toMap().containsKey("deviceId"))
            assertEquals("PHONE", payload1.toMap()["origin"])
            assertEquals(false, payload1.toMap()["isMock"])

            // 2ª amostra apenas 1s depois no mesmo lugar -> throttled
            now = now.plusSeconds(1)
            val s2 = s1.copy(capturedAt = now.minusMillis(200), receivedAt = now, sequence = 2L)
            assertTrue(repo.publishLocation(created.emergencyId, s2).isSuccess)
            assertEquals(1, rtdbClient.publishedSamples.size)

            // 3ª amostra 5s depois com deslocamento real -> publicada
            now = now.plusSeconds(4)
            val s3 = s1.copy(
                latitude = -23.551050,
                longitude = -46.633308,
                capturedAt = now.minusMillis(300),
                receivedAt = now,
                sequence = 3L,
            )
            assertTrue(repo.publishLocation(created.emergencyId, s3).isSuccess)
            assertEquals(2, rtdbClient.publishedSamples.size)

            // Amostra mock rejeitada
            now = now.plusSeconds(5)
            val mockSample = s3.copy(receivedAt = now, capturedAt = now, isMock = true, sequence = 4L)
            assertTrue(repo.publishLocation(created.emergencyId, mockSample).isFailure)

            // Encerramento chama o backend confiável e bloqueia envios posteriores
            assertTrue(repo.requestCloseEmergency(created.emergencyId).isSuccess)
            assertEquals(listOf("sos-evt-001"), trustedApi.closedEmergencyIds)

            now = now.plusSeconds(5)
            val lateSample = s3.copy(receivedAt = now, capturedAt = now, sequence = 5L)
            assertTrue(repo.publishLocation(created.emergencyId, lateSample).isFailure)
        }

    @Test
    fun `demo mode never calls remote Firebase client or trusted API`() = runTest {
        val rtdbClient = FakeRealtimeSessionClient()
        val trustedApi = FakeTrustedApiClient()
        val demoRepo = FirebaseEmergencyBackendRepository(
            isDemoMode = true,
            remoteClient = rtdbClient,
            trustedApiClient = trustedApi,
        )

        assertFalse(demoRepo.isRealBackendConfigured)
        assertEquals(AlertGatewayMode.DEMO_MOCK, demoRepo.gatewayMode)

        val res = demoRepo.createEmergency(
            BackendCreateSessionRequest(
                deviceId = "DEMO-WRIST-001",
                eventId = "evt-demo",
                protocolVersion = 1,
                deviceSequence = 1L,
                contactId = "c-1",
            ),
        ).getOrThrow()
        assertTrue(res.isSimulatedDemo)
        assertTrue(trustedApi.createdRequests.isEmpty())

        val recovered = EmergencySession(
            emergencyId = res.emergencyId,
            eventId = "evt-demo",
            startedAt = Instant.now(),
            endedAt = null,
            sessionState = SosState.TRACKING,
            phoneLocationState = PhoneLocationState.VALID,
            alertState = AlertDeliveryState.ALERT_PENDING,
            trackingUrl = res.trackingUrl,
            lastLocationSequence = 1L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = Instant.now().plusSeconds(3600),
            isSimulatedDemo = true,
        )
        demoRepo.restoreActiveSessionContext(recovered, "DEMO-WRIST-001")
        assertTrue(rtdbClient.publishedSamples.isEmpty())
        assertTrue(rtdbClient.publicStatusUpdates.isEmpty())
    }
}
