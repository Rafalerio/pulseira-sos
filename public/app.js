// Pulseira SOS — Portal Web de Acompanhamento (Modo Demonstração Isolado)

const initialCoord = [-23.550520, -46.633308];
let currentCoords = [...initialCoord];
let pathHistory = [initialCoord];
let currentState = 'active';
let isAutoWalking = false;
let autoWalkInterval = null;
let currentPathIndex = 0;

// Trajeto simulado do smartphone Android durante sessão de demonstração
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

// Inicializa mapa Leaflet
const map = L.map('map', {
  center: currentCoords,
  zoom: 17,
  zoomControl: false,
});

L.control.zoom({ position: 'topleft' }).addTo(map);

L.tileLayer('https://{s}.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}{r}.png', {
  maxZoom: 19,
  attribution: '&copy; OpenStreetMap &copy; CARTO',
}).addTo(map);

const sosIcon = L.divIcon({
  className: 'custom-sos-marker',
  html: '<div class="pulse"></div><div class="core-dot"></div>',
  iconSize: [18, 18],
  iconAnchor: [9, 9],
});

const marker = L.marker(currentCoords, { icon: sosIcon }).addTo(map);
marker.bindPopup('<strong>Pulseira SOS (Modo Demo)</strong><br>Posição simulada do smartphone Android');

const polyline = L.polyline(pathHistory, {
  color: '#F0412E',
  weight: 4,
  opacity: 0.85,
  dashArray: '6, 8',
}).addTo(map);

// DOM references
const alertHeader = document.getElementById('alertHeader');
const headerStatusText = document.getElementById('headerStatusText');
const lastUpdatedHeader = document.getElementById('lastUpdatedHeader');
const sessionIdLabel = document.getElementById('sessionIdLabel');

const portalFeedbackCard = document.getElementById('portalFeedbackCard');
const feedbackIcon = document.getElementById('feedbackIcon');
const feedbackTitle = document.getElementById('feedbackTitle');
const feedbackDescription = document.getElementById('feedbackDescription');
const btnFeedbackPrimary = document.getElementById('btnFeedbackPrimary');
const btnFeedbackSecondary = document.getElementById('btnFeedbackSecondary');
const sessionContentWrapper = document.getElementById('sessionContentWrapper');

const deviceStateBadge = document.getElementById('deviceStateBadge');
const locationStatusValue = document.getElementById('locationStatusValue');
const accuracyValue = document.getElementById('accuracyValue');
const linkStatusValue = document.getElementById('linkStatusValue');
const sessionSummarySubtitle = document.getElementById('sessionSummarySubtitle');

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
const stateButtons = document.querySelectorAll('[data-state-btn]');

function updateGoogleMapsLink(lat, lng, disabled = false) {
  if (disabled) {
    gmapsLinkEl.setAttribute('aria-disabled', 'true');
    gmapsLinkEl.removeAttribute('href');
    return;
  }
  gmapsLinkEl.removeAttribute('aria-disabled');
  gmapsLinkEl.href = `https://www.google.com/maps/search/?api=1&query=${lat.toFixed(6)},${lng.toFixed(6)}`;
}

function addLogEvent(text) {
  const timeStr = new Date().toLocaleTimeString('pt-BR');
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

  logCounterEl.textContent = `${eventLogEl.children.length} registros`;
}

function updateTelemetry(lat, lng, accuracy = 6.0) {
  latValueEl.textContent = lat.toFixed(6);
  lngValueEl.textContent = lng.toFixed(6);
  accuracyValue.textContent = `± ${Math.round(accuracy)} m`;
  lastUpdatedHeader.textContent = `Atualizado às ${new Date().toLocaleTimeString('pt-BR')}`;
  updateGoogleMapsLink(lat, lng, currentState === 'closed');
}

function setLocation(lat, lng, centerMap = false) {
  currentCoords = [lat, lng];
  pathHistory.push(currentCoords);

  marker.setLatLng(currentCoords);
  polyline.setLatLngs(pathHistory);

  if (centerMap) {
    map.panTo(currentCoords, { animate: true, duration: 0.8 });
  }

  updateTelemetry(lat, lng, 5 + Math.random() * 6);
}

function stopAutoPlay() {
  if (!isAutoWalking) return;
  isAutoWalking = false;
  clearInterval(autoWalkInterval);
  autoWalkInterval = null;
  const btn = document.getElementById('btnToggleAutoWalk');
  btn.textContent = 'Auto-Play';
  btn.classList.remove('btn-primary');
  btn.classList.add('btn-secondary');
}

function setFeedbackView({ show, iconText, title, description, showRetry }) {
  portalFeedbackCard.hidden = !show;
  sessionContentWrapper.hidden = show;
  if (!show) return;

  feedbackIcon.textContent = iconText;
  feedbackTitle.textContent = title;
  feedbackDescription.textContent = description;
  btnFeedbackSecondary.hidden = !showRetry;
}

function applyPortalState(stateName) {
  currentState = stateName;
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

  switch (stateName) {
    case 'loading':
      alertHeader.className = 'status-header is-neutral';
      headerStatusText.textContent = 'Carregando acompanhamento';
      setFeedbackView({
        show: true,
        iconText: '...',
        title: 'Carregando dados da sessão',
        description: 'Aguarde um momento enquanto verificamos as informações de acompanhamento.',
        showRetry: false,
      });
      break;

    case 'empty':
      alertHeader.className = 'status-header is-neutral';
      headerStatusText.textContent = 'Nenhuma sessão ativa';
      mapRevokedOverlay.hidden = false;
      setFeedbackView({
        show: true,
        iconText: 'SOS',
        title: 'Nenhuma emergência em exibição',
        description: 'Quando um link de acompanhamento válido for aberto durante um SOS, o trajeto do smartphone associado aparecerá aqui.',
        showRetry: false,
      });
      break;

    case 'error':
      alertHeader.className = 'status-header is-warning';
      headerStatusText.textContent = 'Não foi possível carregar';
      setFeedbackView({
        show: true,
        iconText: '!',
        title: 'Falha ao consultar a sessão',
        description: 'Verifique sua conexão com a internet ou confirme se o link de acompanhamento continua ativo.',
        showRetry: true,
      });
      break;

    case 'location_unavailable':
      setFeedbackView({ show: false });
      alertHeader.className = 'status-header is-warning';
      headerStatusText.textContent = 'Aguardando localização do celular';
      deviceStateBadge.textContent = 'Sem posição atual';
      deviceStateBadge.className = 'badge badge-warning';
      locationStatusValue.textContent = 'Indisponível no momento';
      accuracyValue.textContent = 'Aguardando';
      linkStatusValue.textContent = 'Ativo (Demo)';
      sessionSummarySubtitle.textContent = 'Emergência aberta, porém o celular ainda não enviou nova posição';
      addLogEvent('Aviso: localização temporariamente indisponível no smartphone (Demo)');
      break;

    case 'closed':
      setFeedbackView({ show: false });
      alertHeader.className = 'status-header is-closed';
      headerStatusText.textContent = 'Sessão encerrada';
      deviceStateBadge.textContent = 'Encerrada';
      deviceStateBadge.className = 'badge badge-neutral';
      locationStatusValue.textContent = 'Captura interrompida';
      accuracyValue.textContent = 'Encerrada';
      linkStatusValue.textContent = 'Revogado';
      sessionSummarySubtitle.textContent = 'Compartilhamento encerrado — retenção de 96 horas aplicada ao histórico';
      coordDisplayRow.hidden = true;
      revokedCoordsNotice.hidden = false;
      copyCoordsBtn.hidden = true;
      mapRevokedOverlay.hidden = false;
      updateGoogleMapsLink(currentCoords[0], currentCoords[1], true);
      addLogEvent('Sessão encerrada: compartilhamento interrompido e link revogado');
      break;

    case 'active':
    default:
      setFeedbackView({ show: false });
      alertHeader.className = 'status-header is-active';
      headerStatusText.textContent = 'Emergência simulada ativa';
      deviceStateBadge.textContent = 'Ativo (Demo)';
      deviceStateBadge.className = 'badge badge-danger';
      locationStatusValue.textContent = 'Ativa (simulada)';
      linkStatusValue.textContent = 'Ativo (Demo)';
      sessionSummarySubtitle.textContent = 'Acompanhamento em demonstração — sem envio real aos contatos';
      updateTelemetry(currentCoords[0], currentCoords[1]);
      break;
  }
}

// Eventos iniciais claros e fiéis à arquitetura vigente
addLogEvent('Sessão de demonstração aberta (simulação local)');
addLogEvent('Acionamento recebido da pulseira simulada via transporte isolado');
addLogEvent('Posição simulada inicial recebida do smartphone Android');
updateTelemetry(currentCoords[0], currentCoords[1]);

// Botões de ação
document.getElementById('btnRecenter').addEventListener('click', () => {
  map.setView(currentCoords, 17, { animate: true });
});

copyCoordsBtn.addEventListener('click', () => {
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

document.getElementById('btnSimulateStep').addEventListener('click', () => {
  if (currentState !== 'active') {
    applyPortalState('active');
  }
  currentPathIndex = (currentPathIndex + 1) % simulatedPath.length;
  const next = simulatedPath[currentPathIndex];
  const lat = next[0] + (Math.random() - 0.5) * 0.00008;
  const lng = next[1] + (Math.random() - 0.5) * 0.00008;
  setLocation(lat, lng, true);
  addLogEvent(`Nova posição simulada do smartphone registrada (#${currentPathIndex + 1})`);
});

document.getElementById('btnToggleAutoWalk').addEventListener('click', (e) => {
  if (isAutoWalking) {
    stopAutoPlay();
    return;
  }
  if (currentState !== 'active') {
    applyPortalState('active');
  }
  isAutoWalking = true;
  e.currentTarget.textContent = 'Parar Auto-Play';
  e.currentTarget.classList.remove('btn-secondary');
  e.currentTarget.classList.add('btn-primary');
  autoWalkInterval = setInterval(() => {
    document.getElementById('btnSimulateStep').click();
  }, 3500);
});

stateButtons.forEach((btn) => {
  btn.addEventListener('click', () => {
    const nextState = btn.getAttribute('data-state-btn');
    if (nextState) {
      applyPortalState(nextState);
    }
  });
});

btnFeedbackPrimary.addEventListener('click', () => applyPortalState('active'));
btnFeedbackSecondary.addEventListener('click', () => applyPortalState('active'));

// Parâmetros de URL (?session=...&state=...)
const urlParams = new URLSearchParams(window.location.search);
if (urlParams.has('session')) {
  const customSession = urlParams.get('session')?.trim();
  if (customSession) {
    sessionIdLabel.textContent = customSession;
  }
}

const initialUrlState = urlParams.get('state');
if (initialUrlState && ['active', 'location_unavailable', 'closed', 'loading', 'empty', 'error'].includes(initialUrlState)) {
  applyPortalState(initialUrlState);
} else {
  applyPortalState('active');
}
