package br.edu.pulseirasos.android.core.location

import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationRequestConfig
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Implementação Fake/Mock explícita de `PhoneLocationProvider` (`v1.2 §0.1.4 e §8.4`).
 *
 * - Em modo `DEMO` de interface, marca todas as amostras geradas com `isMock = true` e
 *   `provider = "DEMO_MOCK_PHONE"`, impedindo que sejam confundidas com localização real.
 * - Registra `activeSubscriptionCount` e `totalObserveRequests` para comprovar em testes
 *   automatizados que nenhuma captura ocorre fora de uma sessão SOS ativa e que a coleta
 *   é interrompida imediatamente no encerramento.
 */
class FakePhoneLocationProvider(
    initialAvailability: PhoneLocationAvailability = PhoneLocationAvailability.AVAILABLE,
    private val clock: () -> Instant = { Instant.now() },
    private val availabilityEvaluator: (() -> PhoneLocationAvailability)? = null,
) : PhoneLocationProvider {

    private val _availability = MutableStateFlow(initialAvailability)
    val availabilityFlow: StateFlow<PhoneLocationAvailability> = _availability.asStateFlow()

    private val _currentAvailabilityCallCount = AtomicInteger(0)
    val currentAvailabilityCallCount: Int get() = _currentAvailabilityCallCount.get()

    private val _activeSubscribers = AtomicInteger(0)
    val activeSubscriberCount: Int get() = _activeSubscribers.get()

    private val _observeCallCount = AtomicInteger(0)
    val observeCallCount: Int get() = _observeCallCount.get()

    private val _lastKnownCallCount = AtomicInteger(0)
    val lastKnownCallCount: Int get() = _lastKnownCallCount.get()

    private var seededLastKnown: PhoneLocationSample? = null
    private var demoStepCounter: Int = 0

    private val stream = MutableSharedFlow<PhoneLocationSample>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun setAvailability(availability: PhoneLocationAvailability) {
        _availability.value = availability
    }

    fun seedLastKnownLocation(sample: PhoneLocationSample?) {
        seededLastKnown = sample
    }

    suspend fun emitSample(sample: PhoneLocationSample) {
        stream.emit(sample)
    }

    suspend fun emitDemoMockStep(): PhoneLocationSample {
        demoStepCounter += 1
        val now = clock()
        val sample = PhoneLocationSample(
            latitude = -23.550520 + (demoStepCounter * 0.00012),
            longitude = -46.633308 + (demoStepCounter * 0.00012),
            accuracyMeters = 9.5f,
            capturedAt = now.minusMillis(500),
            receivedAt = now,
            provider = "DEMO_MOCK_PHONE",
            isMock = true,
            origin = LocationOrigin.PHONE,
        )
        stream.emit(sample)
        return sample
    }

    override fun currentAvailability(): PhoneLocationAvailability {
        _currentAvailabilityCallCount.incrementAndGet()
        return availabilityEvaluator?.invoke() ?: _availability.value
    }

    override fun observeLocation(config: LocationRequestConfig): Flow<PhoneLocationSample> = callbackFlow {
        _observeCallCount.incrementAndGet()
        when (availabilityEvaluator?.invoke() ?: _availability.value) {
            PhoneLocationAvailability.PERMISSION_DENIED -> {
                close(SecurityException("Permissão de localização negada"))
                return@callbackFlow
            }

            PhoneLocationAvailability.PROVIDER_DISABLED -> {
                close(IllegalStateException("Provedor de localização desativado"))
                return@callbackFlow
            }

            PhoneLocationAvailability.UNAVAILABLE -> {
                close(IllegalStateException("Localização indisponível"))
                return@callbackFlow
            }

            PhoneLocationAvailability.AVAILABLE -> Unit
        }

        _activeSubscribers.incrementAndGet()
        val job = launch {
            stream.collect { sample ->
                trySend(sample)
            }
        }
        awaitClose {
            job.cancel()
            _activeSubscribers.decrementAndGet()
        }
    }

    override suspend fun lastKnownLocation(maxAgeMs: Long): PhoneLocationSample? {
        _lastKnownCallCount.incrementAndGet()
        if ((availabilityEvaluator?.invoke() ?: _availability.value) != PhoneLocationAvailability.AVAILABLE) return null
        val candidate = seededLastKnown ?: return null
        val now = clock()
        return if (candidate.isStale(maxAgeMs = maxAgeMs, referenceTime = now)) null else candidate
    }
}
