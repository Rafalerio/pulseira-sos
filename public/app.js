// Pulseira SOS — Portal Web Privado de Acompanhamento em Tempo Real (v1.2)
// Acesso restrito por troca de token privado (#token=...) por Custom Auth Token em /trackingSessions/{emergencyId}.

import { getApps, initializeApp } from 'https://www.gstatic.com/firebasejs/12.0.0/firebase-app.js';
import {
  connectAuthEmulator,
  getAuth,
  signInWithCustomToken,
  signOut,
} from 'https://www.gstatic.com/firebasejs/12.0.0/firebase-auth.js';
import {
  connectDatabaseEmulator,
  get,
  getDatabase,
  onValue,
  ref,
} from 'https://www.gstatic.com/firebasejs/12.0.0/firebase-database.js';
import {
  TOKEN_REGEX,
  classifyLocationFreshness,
  exchangeTokenForSession,
  fetchTrackingSnapshot,
  isServiceStatusSessionActive,
  parseAccessContextFromLocationLike,
  resolveBackendBaseUrl,
  sanitizePublicDeviceLabel,
} from './portal-session-client.js';

const MAX_TRAIL_POINTS = 200;
let activeAuthInstance = null;

// Estado da visualização atual
let map = null;
let marker = null;
let accuracyCircle = null;
let polyline = null;

let currentCoords = null;
let hasCenteredFirstFix = false;
let hasAuthorizedActiveSession = false;
let activeListenersCleanup = [];
let expiryTimerId = null;
let ageTickerId = null;
let lastSampleTimestampMs = null;
let lastSeenSequence = null;
let lastPhoneLocationState = null;
let latestLiveSample = null;
let lastSessionMetadata = null;

// Estado exclusivo do modo demonstração explícito (#demo=1)
let isDemoMode = false;
let isAutoWalking = false;
let autoWalkInterval = null;
let currentDemoPathIndex = 0;
const simulatedPath = [
  [-23.550520, -46.633308],
  [-23.550780, -46.633610],
  [-23.551050, -46.633950],
  [-23.551400, -46.634350],
  [-23.551820, -46.634720],
  [-23.552210, -46.635100],
  [-23.552600, -46.635500],
  [-23.553050, -46.635950],
];

// Referências DOM
const demoIsolationBar = document.getElementById('demoIsolationBar');
const demoControlsCard = document.getElementById('demoControlsCard');
const alertHeader = document.getElementById('alertHeader');
const headerStatusText = document.getElementById('headerStatusText');
const headerMetadataGroup = document.getElementById('headerMetadataGroup');
const braceletIdLabel = document.getElementById('braceletIdLabel');
const lastUpdatedHeader = document.getElementById('lastUpdatedHeader');

const restrictedGateSection = document.getElementById('restrictedGateSection');
const gateStatusBadge = document.getElementById('gateStatusBadge');
const gateTitle = document.getElementById('gateTitle');
const gateDescription = document.getElementById('gateDescription');
const btnRetryTokenCheck = document.getElementById('btnRetryTokenCheck');

const authorizedMainLayout = document.getElementById('authorizedMainLayout');
const portalFeedbackCard = document.getElementById('portalFeedbackCard');
const feedbackIcon = document.getElementById('feedbackIcon');
const feedbackTitle = document.getElementById('feedbackTitle');
const feedbackDescription = document.getElementById('feedbackDescription');
const btnFeedbackSecondary = document.getElementById('btnFeedbackSecondary');
const sessionContentWrapper = document.getElementById('sessionContentWrapper');

const deviceStateBadge = document.getElementById('deviceStateBadge');
const braceletTileValue = document.getElementById('braceletTileValue');
const locationStatusValue = document.getElementById('locationStatusValue');
const accuracyValue = document.getElementById('accuracyValue');
const linkStatusValue = document.getElementById('linkStatusValue');
const sessionSummarySubtitle = document.getElementById('sessionSummarySubtitle');
const originTextSpan = document.getElementById('originTextSpan');

const coordsSubtitle = document.getElementById('coordsSubtitle');
const coordDisplayRow = document.getElementById('coordDisplayRow');
const revokedCoordsNotice = document.getElementById('revokedCoordsNotice');
const latValueEl = document.getElementById('latValue');
const lngValueEl = document.getElementById('lngValue');
const gmapsLinkEl = document.getElementById('gmapsLink');
const copyCoordsBtn = document.getElementById('copyCoordsBtn');
const copyCoordsLabel = document.getElementById('copyCoordsLabel');

const eventLogEl = document.getElementById('eventLog');
const logCounterEl = document.getElementById('logCounter');
const mapRevokedOverlay = document.getElementById('mapRevokedOverlay');
const mapOverlayTitle = document.getElementById('mapOverlayTitle');
const mapOverlayMessage = document.getElementById('mapOverlayMessage');
const btnRecenter = document.getElementById('btnRecenter');
const stateButtons = document.querySelectorAll('[data-state-btn]');

function parseAccessContextFromUrl() {
  return parseAccessContextFromLocationLike(window.location, window.history);
}

function isValidCoordinatePair(lat, lng) {
  return (
    typeof lat === 'number' &&
    typeof lng === 'number' &&
    Number.isFinite(lat) &&
    Number.isFinite(lng) &&
    lat >= -90 &&
    lat <= 90 &&
    lng >= -180 &&
    lng <= 180
  );
}

function ensureMapInitialized(initialCenter = [-15.793889, -47.882778], initialZoom = 4) {
  if (map) {
    setTimeout(() => map.invalidateSize(), 60);
    return map;
  }

  map = L.map('map', {
    center: initialCenter,
    zoom: initialZoom,
    zoomControl: false,
  });

  L.control.zoom({ position: 'topleft' }).addTo(map);

  // Tiles OpenStreetMap gratuitas (sem exigir chave paga de API)
  const osmLayer = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a>',
  }).addTo(map);

  osmLayer.on('tileerror', () => {
    // Mantém degradação graciosa sem travar o marcador/trajeto caso um tile falhe
  });

  const sosIcon = L.divIcon({
    className: 'custom-sos-marker',
    html: '<div class="pulse"></div><div class="core-dot"></div>',
    iconSize: [18, 18],
    iconAnchor: [9, 9],
  });

  marker = L.marker(initialCenter, { icon: sosIcon, opacity: 0 }).addTo(map);

  accuracyCircle = L.circle(initialCenter, {
    radius: 0,
    color: '#F0412E',
    weight: 1.5,
    opacity: 0,
    fillColor: '#F0412E',
    fillOpacity: 0,
  }).addTo(map);

  polyline = L.polyline([], {
    color: '#F0412E',
    weight: 4,
    opacity: 0.85,
    dashArray: '6, 8',
  }).addTo(map);

  setTimeout(() => map.invalidateSize(), 60);
  return map;
}

function destroyMapIfPresent() {
  if (!map) return;
  map.remove();
  map = null;
  marker = null;
  accuracyCircle = null;
  polyline = null;
}

function cleanupRealtimeSubscriptions() {
  activeListenersCleanup.forEach((unsub) => {
    try {
      unsub();
    } catch (_) {
      // ignora erro de limpeza
    }
  });
  activeListenersCleanup = [];

  if (expiryTimerId) {
    clearTimeout(expiryTimerId);
    expiryTimerId = null;
  }
  if (ageTickerId) {
    clearInterval(ageTickerId);
    ageTickerId = null;
  }
  latestLiveSample = null;
  lastSessionMetadata = null;
  if (activeAuthInstance?.currentUser) {
    signOut(activeAuthInstance).catch(() => {
      // ignora erro de signOut na limpeza
    });
  }
  stopAutoPlay();
}

function showRestrictedGate({ badgeText, title, description, allowRetry = false }) {
  cleanupRealtimeSubscriptions();
  hasAuthorizedActiveSession = false;
  currentCoords = null;
  hasCenteredFirstFix = false;
  lastSampleTimestampMs = null;
  lastSeenSequence = null;
  lastPhoneLocationState = null;

  destroyMapIfPresent();

  demoIsolationBar.hidden = true;
  demoControlsCard.hidden = true;
  authorizedMainLayout.hidden = true;
  headerMetadataGroup.hidden = true;
  restrictedGateSection.hidden = false;

  alertHeader.className = 'status-header is-neutral';
  headerStatusText.textContent = badgeText || 'Acesso restrito por link privado';

  gateStatusBadge.textContent = badgeText || 'Acesso restrito';
  gateTitle.textContent = title;
  gateDescription.textContent = description;
  btnRetryTokenCheck.hidden = !allowRetry;
}

function addLogEvent(text, timestampMs = Date.now()) {
  const timeStr = new Date(timestampMs).toLocaleTimeString('pt-BR');
  const entry = document.createElement('div');
  entry.className = 'log-entry';

  const timeSpan = document.createElement('span');
  timeSpan.className = 'log-time';
  timeSpan.textContent = timeStr;

  const textSpan = document.createElement('span');
  textSpan.className = 'log-text';
  textSpan.textContent = text;

  entry.appendChild(timeSpan);
  entry.appendChild(textSpan);
  eventLogEl.prepend(entry);

  while (eventLogEl.children.length > 50) {
    eventLogEl.removeChild(eventLogEl.lastChild);
  }
  logCounterEl.textContent = `${eventLogEl.children.length} registros`;
}

function updateGoogleMapsLink(lat, lng, disabled = false) {
  if (disabled || !isValidCoordinatePair(lat, lng)) {
    gmapsLinkEl.setAttribute('aria-disabled', 'true');
    gmapsLinkEl.removeAttribute('href');
    return;
  }
  gmapsLinkEl.removeAttribute('aria-disabled');
  gmapsLinkEl.href = `https://www.google.com/maps/search/?api=1&query=${lat.toFixed(6)},${lng.toFixed(6)}`;
}

function formatRelativeAge(timestampMs) {
  if (!timestampMs) return 'Aguardando leitura';
  const diffSec = Math.max(0, Math.floor((Date.now() - timestampMs) / 1000));
  const exactTime = new Date(timestampMs).toLocaleTimeString('pt-BR');
  if (diffSec < 5) return `Atualizado agora (${exactTime})`;
  if (diffSec < 60) return `Atualizado há ${diffSec}s (${exactTime})`;
  const mins = Math.floor(diffSec / 60);
  return `Atualizado há ${mins} min (${exactTime})`;
}

function startAgeTicker() {
  if (ageTickerId) clearInterval(ageTickerId);
  ageTickerId = setInterval(() => {
    if (lastSampleTimestampMs && hasAuthorizedActiveSession) {
      lastUpdatedHeader.textContent = formatRelativeAge(lastSampleTimestampMs);
      if (!isDemoMode && latestLiveSample && classifyLocationFreshness(latestLiveSample) === 'STALE') {
        if (lastSessionMetadata) {
          applyLiveSessionMetadata(lastSessionMetadata);
        } else {
          locationStatusValue.textContent = 'Última posição conhecida (sem atualização recente)';
        }
        originTextSpan.textContent = 'última posição conhecida';
      }
    }
  }, 1000);
}

function mapPhoneLocationStateLabel(state) {
  switch (state) {
    case 'VALID':
      return 'GPS ativo em tempo real';
    case 'WAITING_PROVIDER':
      return 'Obtendo sinal GPS...';
    case 'STALE':
      return 'Sem leitura recente';
    case 'PERMISSION_DENIED':
      return 'Permissão negada no celular';
    case 'PROVIDER_DISABLED':
      return 'GPS desligado no celular';
    case 'UNAVAILABLE':
      return 'Sinal indisponível';
    case 'INACTIVE_OUTSIDE_SOS':
      return 'Captura encerrada';
    default:
      return 'Aguardando celular';
  }
}

function applyLiveSessionMetadata(sessionData) {
  lastSessionMetadata = sessionData;
  const safeDeviceLabel = sanitizePublicDeviceLabel(
    sessionData.deviceName || sessionData.deviceLabel,
  );
  const batteryText =
    typeof sessionData.batteryPercentage === 'number'
      ? ` • Bateria ${sessionData.batteryPercentage}%`
      : '';

  braceletIdLabel.textContent = safeDeviceLabel;
  braceletTileValue.textContent = `${safeDeviceLabel}${batteryText}`;

  const freshness = !isDemoMode && latestLiveSample
    ? classifyLocationFreshness(latestLiveSample)
    : currentCoords
      ? 'CURRENT'
      : 'PENDING';
  const rawPhoneState = sessionData.phoneLocationState || 'WAITING_PROVIDER';
  const effectivePhoneState =
    freshness === 'STALE' && rawPhoneState === 'VALID' ? 'STALE' : rawPhoneState;
  locationStatusValue.textContent = mapPhoneLocationStateLabel(effectivePhoneState);

  if (effectivePhoneState !== lastPhoneLocationState) {
    lastPhoneLocationState = effectivePhoneState;
    if (effectivePhoneState === 'PROVIDER_DISABLED') {
      addLogEvent('Aviso: GPS/localização foi desativado no smartphone associado.');
    } else if (effectivePhoneState === 'PERMISSION_DENIED') {
      addLogEvent('Aviso: permissão de localização indisponível no smartphone associado.');
    } else if (effectivePhoneState === 'STALE' && currentCoords) {
      addLogEvent('Aviso: sem nova atualização de GPS há mais de 2 minutos; exibindo última posição conhecida.');
    } else if (effectivePhoneState === 'WAITING_PROVIDER' && !currentCoords) {
      addLogEvent('Sessão SOS conectada; aguardando primeira coordenada GPS do smartphone.');
    }
  }

  const isDegradedLocation =
    effectivePhoneState === 'PROVIDER_DISABLED' ||
    effectivePhoneState === 'PERMISSION_DENIED' ||
    effectivePhoneState === 'UNAVAILABLE' ||
    effectivePhoneState === 'STALE' ||
    freshness === 'STALE';

  if (isDegradedLocation) {
    alertHeader.className = 'status-header is-warning';
    headerStatusText.textContent = currentCoords
      ? freshness === 'STALE'
        ? 'SOS ativo — última posição conhecida'
        : 'SOS ativo — sinal GPS degradado'
      : 'SOS ativo — aguardando GPS do celular';
    deviceStateBadge.textContent = freshness === 'STALE' ? 'Sinal desatualizado' : 'Sinal degradado';
    deviceStateBadge.className = 'badge badge-warning';
  } else {
    alertHeader.className = 'status-header is-active';
    headerStatusText.textContent = 'Emergência SOS ativa';
    deviceStateBadge.textContent = 'SOS Ativo';
    deviceStateBadge.className = 'badge badge-danger';
  }

  linkStatusValue.textContent = 'Ativo (restrito)';
  sessionSummarySubtitle.textContent = 'Acompanhamento autorizado de emergência em andamento';
  mapRevokedOverlay.hidden = true;

  if (typeof sessionData.expiresAt === 'number') {
    if (expiryTimerId) clearTimeout(expiryTimerId);
    const remainingMs = sessionData.expiresAt - Date.now();
    if (remainingMs <= 0) {
      transitionActiveSessionToClosed('Sessão expirada automaticamente pelo tempo limite.');
    } else {
      expiryTimerId = setTimeout(() => {
        transitionActiveSessionToClosed('Sessão expirada automaticamente pelo tempo limite.');
      }, remainingMs + 250);
    }
  }
}

function applyLiveSample(sample, isSimulation = false) {
  if (!sample || !isValidCoordinatePair(sample.latitude, sample.longitude)) return;

  const lat = sample.latitude;
  const lng = sample.longitude;
  const accuracy =
    typeof sample.accuracyMeters === 'number' && sample.accuracyMeters > 0
      ? sample.accuracyMeters
      : null;
  const sampleTimeMs =
    typeof sample.capturedAt === 'number' && sample.capturedAt > 0
      ? sample.capturedAt
      : typeof sample.receivedAt === 'number'
        ? sample.receivedAt
        : Date.now();

  currentCoords = [lat, lng];
  lastSampleTimestampMs = sampleTimeMs;
  if (!isSimulation) {
    latestLiveSample = sample;
  }
  const freshness = isSimulation ? 'CURRENT' : classifyLocationFreshness(sample);

  ensureMapInitialized(currentCoords, 17);

  marker.setLatLng(currentCoords);
  marker.setOpacity(1);
  const popupNode = document.createElement('div');
  const titleStrong = document.createElement('strong');
  titleStrong.textContent = isSimulation
    ? 'Pulseira SOS (Modo Demo)'
    : `Pulseira SOS — ${braceletIdLabel.textContent}`;
  popupNode.appendChild(titleStrong);
  popupNode.appendChild(document.createElement('br'));
  popupNode.appendChild(document.createTextNode('Posição do smartphone Android associado'));
  if (accuracy) {
    popupNode.appendChild(document.createElement('br'));
    popupNode.appendChild(document.createTextNode(`Precisão: ± ${Math.round(accuracy)} m`));
  }
  popupNode.appendChild(document.createElement('br'));
  popupNode.appendChild(document.createTextNode(`Leitura: ${new Date(sampleTimeMs).toLocaleTimeString('pt-BR')}`));
  marker.bindPopup(popupNode);

  if (accuracy) {
    accuracyCircle.setLatLng(currentCoords);
    accuracyCircle.setRadius(accuracy);
    accuracyCircle.setStyle({ opacity: 0.55, fillOpacity: 0.12 });
    accuracyValue.textContent = `± ${Math.round(accuracy)} m`;
  } else {
    accuracyCircle.setRadius(0);
    accuracyCircle.setStyle({ opacity: 0, fillOpacity: 0 });
    accuracyValue.textContent = 'Não informada';
  }

  if (!hasCenteredFirstFix) {
    hasCenteredFirstFix = true;
    map.setView(currentCoords, 17, { animate: true });
  } else {
    map.panTo(currentCoords, { animate: true, duration: 0.7 });
  }

  latValueEl.textContent = lat.toFixed(6);
  lngValueEl.textContent = lng.toFixed(6);
  coordsSubtitle.textContent =
    freshness === 'STALE'
      ? `Última posição conhecida às ${new Date(sampleTimeMs).toLocaleTimeString('pt-BR')}`
      : `Capturada às ${new Date(sampleTimeMs).toLocaleTimeString('pt-BR')}`;
  lastUpdatedHeader.textContent = formatRelativeAge(sampleTimeMs);
  originTextSpan.textContent = isSimulation
    ? 'simulação local'
    : freshness === 'STALE'
      ? 'última posição conhecida'
      : 'GPS real do celular';
  if (!isSimulation && lastSessionMetadata) {
    applyLiveSessionMetadata(lastSessionMetadata);
  }

  copyCoordsBtn.disabled = false;
  btnRecenter.disabled = false;
  updateGoogleMapsLink(lat, lng, false);

  if (typeof sample.sequence === 'number' && sample.sequence !== lastSeenSequence) {
    lastSeenSequence = sample.sequence;
    addLogEvent(
      `Posição atualizada (#${sample.sequence})${accuracy ? ` — precisão ±${Math.round(accuracy)} m` : ''}`,
      sampleTimeMs,
    );
  }
}

function applyTrailSamples(samplesObj) {
  if (!polyline || !samplesObj || typeof samplesObj !== 'object') return;
  const ordered = Object.values(samplesObj)
    .filter((s) => s && isValidCoordinatePair(s.latitude, s.longitude))
    .sort((a, b) => (Number(a.sequence) || 0) - (Number(b.sequence) || 0))
    .slice(-MAX_TRAIL_POINTS)
    .map((s) => [s.latitude, s.longitude]);

  polyline.setLatLngs(ordered);
}

function transitionActiveSessionToClosed(reasonText) {
  cleanupRealtimeSubscriptions();
  hasAuthorizedActiveSession = false;

  alertHeader.className = 'status-header is-closed';
  headerStatusText.textContent = 'Sessão SOS encerrada';
  deviceStateBadge.textContent = 'Encerrada';
  deviceStateBadge.className = 'badge badge-neutral';
  locationStatusValue.textContent = 'Captura interrompida';
  accuracyValue.textContent = 'Encerrada';
  linkStatusValue.textContent = 'Revogado';
  sessionSummarySubtitle.textContent = 'Compartilhamento finalizado pelo usuário ou expirado';

  coordDisplayRow.hidden = true;
  revokedCoordsNotice.hidden = false;
  copyCoordsBtn.hidden = true;
  btnRecenter.disabled = true;
  updateGoogleMapsLink(0, 0, true);

  if (accuracyCircle) {
    accuracyCircle.setRadius(0);
    accuracyCircle.setStyle({ opacity: 0, fillOpacity: 0 });
  }

  mapOverlayTitle.textContent = 'Compartilhamento encerrado';
  mapOverlayMessage.textContent =
    reasonText ||
    'Esta sessão SOS foi finalizada. O link privado foi revogado imediatamente e novas coordenadas não são mais compartilhadas.';
  mapRevokedOverlay.hidden = false;

  addLogEvent(reasonText || 'Sessão encerrada e link privado revogado.');
}

async function resolveFirebaseDatabase(useEmulator, emulatorNamespace) {
  const isLocalHost =
    window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1';

  let firebaseConfig = window.PULSEIRA_FIREBASE_CONFIG || null;

  if (!firebaseConfig) {
    try {
      const resp = await fetch('/__/firebase/init.json', { cache: 'no-store' });
      if (resp.ok) {
        firebaseConfig = await resp.json();
      }
    } catch (_) {
      // Sem Firebase Hosting init.json local
    }
  }

  if (!firebaseConfig && isLocalHost && useEmulator) {
    const ns = emulatorNamespace || 'demo-pulseira-sos';
    firebaseConfig = {
      apiKey: 'local-emulator-only',
      projectId: ns,
      databaseURL: `http://${window.location.hostname}:9000?ns=${ns}`,
    };
  }

  const apiKeyStr = String(firebaseConfig?.apiKey || '').trim();
  const hasUsableApiKey = Boolean(apiKeyStr) && !apiKeyStr.startsWith('<');
  if (!firebaseConfig || !hasUsableApiKey || (!firebaseConfig.databaseURL && !firebaseConfig.projectId)) {
    return null;
  }

  const normalizedConfig = { ...firebaseConfig };
  if (!normalizedConfig.databaseURL && normalizedConfig.projectId) {
    normalizedConfig.databaseURL = `https://${normalizedConfig.projectId}-default-rtdb.firebaseio.com`;
  }

  const app = getApps().length > 0 ? getApps()[0] : initializeApp(normalizedConfig);
  const auth = getAuth(app);
  const db = getDatabase(app, normalizedConfig.databaseURL);
  activeAuthInstance = auth;

  if (isLocalHost && (useEmulator || String(normalizedConfig.projectId || '').startsWith('demo-'))) {
    try {
      connectAuthEmulator(auth, `http://${window.location.hostname}:9099`, { disableWarnings: true });
    } catch (_) {
      // Auth emulator já conectado
    }
    try {
      connectDatabaseEmulator(db, window.location.hostname, 9000);
    } catch (_) {
      // Database emulator já conectado
    }
  }

  return { auth, db };
}

async function startBackendSnapshotPollingFlow(backendBaseUrl, token, activateAuthorizedPanel) {
  let snapshot;
  try {
    snapshot = await fetchTrackingSnapshot(backendBaseUrl, token);
  } catch (err) {
    const code = String(err?.code || '').toUpperCase();
    const isRejected =
      code.includes('TOKEN_') ||
      code.includes('SESSION_') ||
      code.includes('INVALID_') ||
      err?.status === 403 ||
      err?.status === 400;
    showRestrictedGate({
      badgeText: isRejected ? 'Link inválido ou encerrado' : 'Falha de conexão',
      title: isRejected
        ? 'Link privado inválido, expirado ou revogado'
        : 'Não foi possível validar o link no momento',
      description: isRejected
        ? 'Esta sessão SOS não existe, atingiu o tempo máximo de validade ou já foi encerrada. Nenhuma localização está disponível.'
        : 'Verifique sua conexão com a internet e tente validar o link novamente.',
      allowRetry: !isRejected,
    });
    return;
  }

  if (!isServiceStatusSessionActive(snapshot.serviceStatus)) {
    showRestrictedGate({
      badgeText: 'Sessão encerrada',
      title: 'Link privado expirado ou encerrado',
      description:
        'O compartilhamento de localização desta sessão SOS já foi encerrado e o acesso por link foi revogado.',
      allowRetry: false,
    });
    return;
  }

  const applySnapshotPayload = (payload) => {
    const svc = payload.serviceStatus || {};
    const pub = payload.publicStatus || {};
    applyLiveSessionMetadata({
      deviceName: svc.deviceName,
      startedAt: svc.startedAt,
      expiresAt: svc.expiresAt,
      phoneLocationState: pub.phoneLocationState || 'WAITING_PROVIDER',
      batteryPercentage: pub.batteryPercentage,
    });
    if (payload.current) {
      applyLiveSample(payload.current, false);
    }
    if (payload.samples) {
      applyTrailSamples(payload.samples);
    }
  };

  activateAuthorizedPanel(snapshot.serviceStatus.startedAt, snapshot.serviceStatus.deviceName);
  applySnapshotPayload(snapshot);

  let pollFailureLogged = false;
  const pollTimerId = setInterval(async () => {
    if (!hasAuthorizedActiveSession) return;
    try {
      const nextSnapshot = await fetchTrackingSnapshot(backendBaseUrl, token);
      pollFailureLogged = false;
      if (!isServiceStatusSessionActive(nextSnapshot.serviceStatus)) {
        transitionActiveSessionToClosed('Sessão encerrada — acesso revogado.');
        return;
      }
      applySnapshotPayload(nextSnapshot);
    } catch (err) {
      const code = String(err?.code || '').toUpperCase();
      const isRejected =
        code.includes('TOKEN_') ||
        code.includes('SESSION_') ||
        code.includes('INVALID_') ||
        err?.status === 403 ||
        err?.status === 400;
      if (isRejected) {
        transitionActiveSessionToClosed(
          'A sessão SOS foi encerrada ou expirou e o link privado foi revogado imediatamente.',
        );
      } else if (!pollFailureLogged) {
        pollFailureLogged = true;
        addLogEvent('Oscilação de rede ao consultar atualização; tentando novamente...');
      }
    }
  }, 5000);

  activeListenersCleanup.push(() => clearInterval(pollTimerId));
}

async function startAuthorizedTokenFlow(token, useEmulator, emulatorNamespace, backendUrlOverride) {
  isDemoMode = false;
  cleanupRealtimeSubscriptions();

  if (!TOKEN_REGEX.test(token)) {
    showRestrictedGate({
      badgeText: 'Link inválido',
      title: 'Link de acompanhamento inválido',
      description:
        'O código de acesso informado neste endereço não possui formato válido. Solicite o link completo diretamente a partir do aplicativo Pulseira SOS.',
      allowRetry: false,
    });
    return;
  }

  const backendBaseUrl = resolveBackendBaseUrl({
    explicitGlobalUrl: window.PULSEIRA_BACKEND_BASE_URL,
    overrideUrl: backendUrlOverride,
    hostname: window.location.hostname,
  });

  if (!backendBaseUrl) {
    showRestrictedGate({
      badgeText: 'Configuração pendente',
      title: 'Serviço de validação de sessão ainda não configurado no portal',
      description:
        'Configure window.PULSEIRA_BACKEND_BASE_URL em public/firebase-config.js com o endereço HTTPS do serviço externo confiável para validar o link privado.',
      allowRetry: true,
    });
    return;
  }

  // Exibe verificação sem carregar mapa nem vazar metadados antes da confirmação no backend e Firebase Auth
  restrictedGateSection.hidden = false;
  authorizedMainLayout.hidden = true;
  headerMetadataGroup.hidden = true;
  alertHeader.className = 'status-header is-neutral';
  headerStatusText.textContent = 'Validando link privado...';
  gateStatusBadge.textContent = 'Verificando acesso';
  gateTitle.textContent = 'Validando link privado da pulseira...';
  gateDescription.textContent = 'Confirmando validade, emissão de credencial temporária e status ativo da sessão.';
  btnRetryTokenCheck.hidden = true;

  let firebaseClients;
  try {
    firebaseClients = await resolveFirebaseDatabase(useEmulator, emulatorNamespace);
  } catch (_) {
    firebaseClients = null;
  }

  const activateAuthorizedPanel = (startedAt, deviceName) => {
    hasAuthorizedActiveSession = true;
    latestLiveSample = null;
    eventLogEl.innerHTML = '';
    logCounterEl.textContent = '0 registros';
    coordDisplayRow.hidden = false;
    revokedCoordsNotice.hidden = true;
    copyCoordsBtn.hidden = false;
    copyCoordsBtn.disabled = true;
    portalFeedbackCard.hidden = true;
    sessionContentWrapper.hidden = false;

    restrictedGateSection.hidden = true;
    authorizedMainLayout.hidden = false;
    headerMetadataGroup.hidden = false;

    ensureMapInitialized();
    startAgeTicker();
    addLogEvent(
      `Acompanhamento autorizado para ${sanitizePublicDeviceLabel(deviceName)}.`,
      startedAt || Date.now(),
    );
  };

  if (!firebaseClients || !firebaseClients.db || !firebaseClients.auth) {
    await startBackendSnapshotPollingFlow(backendBaseUrl, token, activateAuthorizedPanel);
    return;
  }

  let exchangeResult;
  try {
    exchangeResult = await exchangeTokenForSession(backendBaseUrl, token);
    await signInWithCustomToken(firebaseClients.auth, exchangeResult.customToken);
  } catch (err) {
    const code = String(err?.code || '').toUpperCase();
    const isRejected =
      code.includes('TOKEN_') ||
      code.includes('SESSION_') ||
      code.includes('INVALID_') ||
      err?.status === 403 ||
      err?.status === 400;
    showRestrictedGate({
      badgeText: isRejected ? 'Link inválido ou encerrado' : 'Falha de conexão',
      title: isRejected
        ? 'Link privado inválido, expirado ou revogado'
        : 'Não foi possível validar o link no momento',
      description: isRejected
        ? 'Esta sessão SOS não existe, atingiu o tempo máximo de validade ou já foi encerrada. Nenhuma localização está disponível.'
        : 'Verifique sua conexão com a internet e tente validar o link novamente.',
      allowRetry: !isRejected,
    });
    return;
  }

  const emergencyId = exchangeResult.emergencyId;
  const serviceStatusRef = ref(firebaseClients.db, `trackingSessions/${emergencyId}/serviceStatus`);
  const publicStatusRef = ref(firebaseClients.db, `trackingSessions/${emergencyId}/publicStatus`);
  const currentRef = ref(firebaseClients.db, `trackingSessions/${emergencyId}/current`);
  const samplesRef = ref(firebaseClients.db, `trackingSessions/${emergencyId}/samples`);

  // Passo 1: Validação estrita em serviceStatus antes de inicializar o mapa Leaflet
  let initialServiceSnap;
  let initialPublicSnap;
  try {
    initialServiceSnap = await get(serviceStatusRef);
    initialPublicSnap = await get(publicStatusRef);
  } catch (err) {
    const isDenied =
      String(err?.code || '').toUpperCase().includes('PERMISSION_DENIED') ||
      String(err?.message || '').toLowerCase().includes('permission_denied');
    showRestrictedGate({
      badgeText: isDenied ? 'Link inválido ou encerrado' : 'Falha de conexão',
      title: isDenied
        ? 'Link privado inválido, expirado ou revogado'
        : 'Não foi possível consultar a sessão no momento',
      description: isDenied
        ? 'Esta sessão SOS não existe, atingiu o tempo máximo de validade ou já foi encerrada pelo usuário da pulseira. Nenhuma localização está disponível.'
        : 'Verifique sua conexão com a internet e tente validar o link novamente.',
      allowRetry: !isDenied,
    });
    return;
  }

  const initialServiceStatus = initialServiceSnap?.val();
  const initialPublicStatus = initialPublicSnap?.val() || {};
  if (!isServiceStatusSessionActive(initialServiceStatus)) {
    showRestrictedGate({
      badgeText: 'Sessão encerrada',
      title: 'Link privado expirado ou encerrado',
      description:
        'O compartilhamento de localização desta sessão SOS já foi encerrado e o acesso por link foi revogado.',
      allowRetry: false,
    });
    return;
  }

  // Passo 2: Sessão confirmada como ACTIVE -> libera painel e inicializa mapa Leaflet
  let latestServiceStatus = initialServiceStatus;
  let latestPublicStatus = initialPublicStatus;

  const syncMergedMetadata = () => {
    applyLiveSessionMetadata({
      deviceName: latestServiceStatus?.deviceName || exchangeResult.deviceLabel,
      startedAt: latestServiceStatus?.startedAt,
      expiresAt: latestServiceStatus?.expiresAt,
      phoneLocationState: latestPublicStatus?.phoneLocationState || 'WAITING_PROVIDER',
      batteryPercentage: latestPublicStatus?.batteryPercentage,
    });
  };

  activateAuthorizedPanel(initialServiceStatus.startedAt, initialServiceStatus.deviceName || exchangeResult.deviceLabel);
  syncMergedMetadata();

  // Passo 3: Assinaturas em tempo real exclusivamente em /trackingSessions/{emergencyId}
  const handleRevocationError = () => {
    if (hasAuthorizedActiveSession) {
      transitionActiveSessionToClosed(
        'A sessão SOS foi encerrada ou expirou e o link privado foi revogado imediatamente.',
      );
    }
  };

  const unsubServiceStatus = onValue(
    serviceStatusRef,
    (snapshot) => {
      const data = snapshot.val();
      if (!isServiceStatusSessionActive(data)) {
        if (hasAuthorizedActiveSession) {
          transitionActiveSessionToClosed('Sessão encerrada — acesso revogado.');
        }
        return;
      }
      latestServiceStatus = data;
      syncMergedMetadata();
    },
    handleRevocationError,
  );

  const unsubPublicStatus = onValue(
    publicStatusRef,
    (snapshot) => {
      const data = snapshot.val();
      if (data && hasAuthorizedActiveSession) {
        latestPublicStatus = data;
        syncMergedMetadata();
      }
    },
    handleRevocationError,
  );

  const unsubCurrent = onValue(
    currentRef,
    (snapshot) => {
      const sample = snapshot.val();
      if (sample) {
        applyLiveSample(sample, false);
      }
    },
    handleRevocationError,
  );

  const unsubSamples = onValue(
    samplesRef,
    (snapshot) => {
      const samplesMap = snapshot.val();
      if (samplesMap) {
        applyTrailSamples(samplesMap);
      }
    },
    () => {
      // Tratado pelos listeners principais
    },
  );

  activeListenersCleanup.push(unsubServiceStatus, unsubPublicStatus, unsubCurrent, unsubSamples);
}

// ============================================================================
// Modo Demonstração Isolado (acessível APENAS quando solicitado via #demo=1)
// ============================================================================
function stopAutoPlay() {
  if (!isAutoWalking) return;
  isAutoWalking = false;
  clearInterval(autoWalkInterval);
  autoWalkInterval = null;
  const btn = document.getElementById('btnToggleAutoWalk');
  if (btn) {
    btn.textContent = 'Auto-Play';
    btn.classList.remove('btn-primary');
    btn.classList.add('btn-secondary');
  }
}

function applyDemoState(stateName) {
  stateButtons.forEach((btn) => {
    btn.classList.toggle('is-selected', btn.getAttribute('data-state-btn') === stateName);
  });

  if (stateName !== 'active') {
    stopAutoPlay();
  }

  mapRevokedOverlay.hidden = true;
  coordDisplayRow.hidden = false;
  revokedCoordsNotice.hidden = true;
  copyCoordsBtn.hidden = false;

  if (stateName === 'location_unavailable') {
    alertHeader.className = 'status-header is-warning';
    headerStatusText.textContent = 'Demo — Aguardando localização';
    deviceStateBadge.textContent = 'Sem posição (Demo)';
    deviceStateBadge.className = 'badge badge-warning';
    locationStatusValue.textContent = 'Indisponível (Demo)';
    accuracyValue.textContent = 'Aguardando';
    linkStatusValue.textContent = 'Simulado (Demo)';
    addLogEvent('Simulação: perda temporária de localização no smartphone (Demo).');
    return;
  }

  if (stateName === 'closed') {
    transitionActiveSessionToClosed('Demonstração: sessão simulada encerrada e link revogado.');
    demoIsolationBar.hidden = false;
    demoControlsCard.hidden = false;
    return;
  }

  hasAuthorizedActiveSession = true;
  alertHeader.className = 'status-header is-active';
  headerStatusText.textContent = 'Emergência simulada ativa (Demo)';
  deviceStateBadge.textContent = 'Ativo (Demo)';
  deviceStateBadge.className = 'badge badge-danger';
  locationStatusValue.textContent = 'Simulada (Demo)';
  linkStatusValue.textContent = 'Ativo (Demo)';
  const pt = simulatedPath[currentDemoPathIndex];
  applyLiveSample(
    {
      latitude: pt[0],
      longitude: pt[1],
      accuracyMeters: 7,
      capturedAt: Date.now(),
      sequence: currentDemoPathIndex + 1,
    },
    true,
  );
}

function startExplicitDemoMode() {
  cleanupRealtimeSubscriptions();
  isDemoMode = true;
  hasAuthorizedActiveSession = true;
  hasCenteredFirstFix = false;
  currentDemoPathIndex = 0;

  restrictedGateSection.hidden = true;
  authorizedMainLayout.hidden = false;
  demoIsolationBar.hidden = false;
  demoControlsCard.hidden = false;
  demoControlsCard.open = true;
  headerMetadataGroup.hidden = false;

  eventLogEl.innerHTML = '';
  braceletIdLabel.textContent = 'DEMO-WRIST-001';
  braceletTileValue.textContent = 'Pulseira Simulada (DEMO-WRIST-001)';
  sessionSummarySubtitle.textContent = 'Ambiente isolado de demonstração — sem conexão com dados reais';

  ensureMapInitialized(simulatedPath[0], 17);
  polyline.setLatLngs([simulatedPath[0]]);
  addLogEvent('Modo Demonstração aberto explicitamente (#demo=1).');
  applyDemoState('active');
}

// ============================================================================
// Eventos de interface
// ============================================================================
btnRecenter.addEventListener('click', () => {
  if (map && currentCoords) {
    map.setView(currentCoords, 17, { animate: true });
  }
});

copyCoordsBtn.addEventListener('click', () => {
  if (!currentCoords) return;
  const text = `${currentCoords[0].toFixed(6)}, ${currentCoords[1].toFixed(6)}`;
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(text).then(() => {
      copyCoordsLabel.textContent = 'Copiado!';
      setTimeout(() => {
        copyCoordsLabel.textContent = 'Copiar';
      }, 2000);
    });
  } else {
    copyCoordsLabel.textContent = text;
  }
});

btnRetryTokenCheck.addEventListener('click', () => {
  routeFromCurrentUrl();
});

if (btnFeedbackSecondary) {
  btnFeedbackSecondary.addEventListener('click', () => {
    routeFromCurrentUrl();
  });
}

document.getElementById('btnSimulateStep')?.addEventListener('click', () => {
  if (!isDemoMode) return;
  currentDemoPathIndex = (currentDemoPathIndex + 1) % simulatedPath.length;
  const next = simulatedPath[currentDemoPathIndex];
  const lat = next[0] + (Math.random() - 0.5) * 0.00006;
  const lng = next[1] + (Math.random() - 0.5) * 0.00006;
  applyDemoState('active');
  applyLiveSample(
    {
      latitude: lat,
      longitude: lng,
      accuracyMeters: Math.round(5 + Math.random() * 8),
      capturedAt: Date.now(),
      sequence: currentDemoPathIndex + 10,
    },
    true,
  );
  const currentTrail = polyline ? polyline.getLatLngs() : [];
  if (polyline) {
    polyline.setLatLngs([...currentTrail, [lat, lng]]);
  }
});

document.getElementById('btnToggleAutoWalk')?.addEventListener('click', (e) => {
  if (!isDemoMode) return;
  if (isAutoWalking) {
    stopAutoPlay();
    return;
  }
  isAutoWalking = true;
  e.currentTarget.textContent = 'Parar Auto-Play';
  e.currentTarget.classList.remove('btn-secondary');
  e.currentTarget.classList.add('btn-primary');
  autoWalkInterval = setInterval(() => {
    document.getElementById('btnSimulateStep')?.click();
  }, 3500);
});

stateButtons.forEach((btn) => {
  btn.addEventListener('click', () => {
    if (!isDemoMode) return;
    const nextState = btn.getAttribute('data-state-btn');
    if (nextState) applyDemoState(nextState);
  });
});

function routeFromCurrentUrl() {
  const { token, demoRequested, useEmulator, emulatorNamespace, backendUrlOverride } =
    parseAccessContextFromUrl();

  if (token) {
    startAuthorizedTokenFlow(token, useEmulator, emulatorNamespace, backendUrlOverride);
    return;
  }

  if (demoRequested) {
    startExplicitDemoMode();
    return;
  }

  // Rota raiz (/) ou URL sem token -> bloqueia mapa e listagem (acesso restrito fail-closed)
  showRestrictedGate({
    badgeText: 'Acesso restrito',
    title: 'Acesso exclusivo por link privado da pulseira',
    description:
      'Este portal não lista usuários, pulseiras ou sessões públicas. Abra o link completo enviado pelo contato em emergência (contendo #token=...) para visualizar a localização em tempo real.',
    allowRetry: false,
  });
}

window.addEventListener('hashchange', routeFromCurrentUrl);
routeFromCurrentUrl();
