// Pulseira SOS — Web Tracker Map Logic

// Default coordinate point (e.g. Praça da Sé, SP or user parameter)
const initialCoord = [-23.550520, -46.633308];
let currentCoords = [...initialCoord];
let pathHistory = [initialCoord];
let hasGnssFix = true;
let isAutoWalking = false;
let autoWalkInterval = null;

// Simulated track path steps
const simulatedPath = [
  [-23.550520, -46.633308],
  [-23.550780, -46.633610],
  [-23.551050, -46.633950],
  [-23.551400, -46.634350],
  [-23.551820, -46.634720],
  [-23.552210, -46.635100],
  [-23.552600, -46.635500],
  [-23.553050, -46.635950]
];
let currentPathIndex = 0;

// Initialize Map
const map = L.map('map', {
  center: currentCoords,
  zoom: 17,
  zoomControl: false
});

// Position zoom controls in top-left
L.control.zoom({ position: 'topleft' }).addTo(map);

// Add Dark/Clean OpenStreetMap Tiles (CartoDB Dark Matter / OSM)
L.tileLayer('https://{s}.basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}{r}.png', {
  maxZoom: 19,
  attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> &copy; <a href="https://carto.com/attributions">CARTO</a>'
}).addTo(map);

// Custom SOS Marker Icon
const sosIcon = L.divIcon({
  className: 'custom-sos-marker',
  html: '<div class="pulse"></div><div class="core-dot"></div>',
  iconSize: [16, 16],
  iconAnchor: [8, 8]
});

// Marker and Path
const marker = L.marker(currentCoords, { icon: sosIcon }).addTo(map);
marker.bindPopup(`<strong>Pulseira SOS (Arduino GNSS)</strong><br>Sinal de emergência ativo`).openPopup();

const polyline = L.polyline(pathHistory, {
  color: '#0284c7',
  weight: 4,
  opacity: 0.8,
  dashArray: '6, 8'
}).addTo(map);

// DOM Elements
const latValueEl = document.getElementById('latValue');
const lngValueEl = document.getElementById('lngValue');
const gnssFixEl = document.getElementById('gnssFixValue');
const accuracyEl = document.getElementById('accuracyValue');
const batteryEl = document.getElementById('batteryValue');
const gmapsLinkEl = document.getElementById('gmapsLink');
const eventLogEl = document.getElementById('eventLog');
const logCounterEl = document.getElementById('logCounter');
const lastUpdatedHeader = document.getElementById('lastUpdatedHeader');
const deviceStateBadge = document.getElementById('deviceStateBadge');
const alertHeader = document.getElementById('alertHeader');
const headerStatusText = document.getElementById('headerStatusText');

function updateGoogleMapsLink(lat, lng) {
  gmapsLinkEl.href = `https://www.google.com/maps/search/?api=1&query=${lat},${lng}`;
}

function addLogEvent(text) {
  const timeStr = new Date().toLocaleTimeString('pt-BR');
  const entry = document.createElement('div');
  entry.className = 'log-entry';
  entry.innerHTML = `<span class="log-time">${timeStr}</span> <span class="log-text">${text}</span>`;
  eventLogEl.prepend(entry);

  const total = eventLogEl.children.length;
  logCounterEl.textContent = `${total} eventos`;
}

function updateTelemetry(lat, lng, accuracy = 2.4, hdop = 0.9, sats = 9, battery = 88) {
  latValueEl.textContent = lat.toFixed(6);
  lngValueEl.textContent = lng.toFixed(6);
  accuracyEl.textContent = `± ${accuracy.toFixed(1)} m`;
  document.getElementById('satellitesValue').textContent = `${sats} sats (HDOP ${hdop.toFixed(1)})`;
  batteryEl.textContent = `${battery}%`;
  lastUpdatedHeader.textContent = `Atualizado às ${new Date().toLocaleTimeString('pt-BR')}`;
  updateGoogleMapsLink(lat, lng);
}

function setLocation(lat, lng, centerMap = false) {
  currentCoords = [lat, lng];
  pathHistory.push(currentCoords);

  marker.setLatLng(currentCoords);
  polyline.setLatLngs(pathHistory);

  if (centerMap) {
    map.panTo(currentCoords, { animate: true, duration: 1 });
  }

  updateTelemetry(lat, lng);
}

// Initial Events
addLogEvent('Sessão de emergência iniciada pelo botão físico');
addLogEvent('Conexão BLE estabelecida com o smartphone Android');
addLogEvent('Fix GNSS 3D adquirido pelo módulo embarcado');
addLogEvent('Alerta encaminhado ao backend');
updateGoogleMapsLink(currentCoords[0], currentCoords[1]);

// Center on bracelet button
document.getElementById('btnRecenter').addEventListener('click', () => {
  map.setView(currentCoords, 17, { animate: true });
});

// Copy Coords
document.getElementById('copyCoordsBtn').addEventListener('click', () => {
  const text = `${currentCoords[0].toFixed(6)}, ${currentCoords[1].toFixed(6)}`;
  navigator.clipboard.writeText(text).then(() => {
    alert(`Coordenadas copiadas: ${text}`);
  });
});

// Demo: Next Step
document.getElementById('btnSimulateStep').addEventListener('click', () => {
  currentPathIndex = (currentPathIndex + 1) % simulatedPath.length;
  const next = simulatedPath[currentPathIndex];

  if (hasGnssFix) {
    const lat = next[0] + (Math.random() - 0.5) * 0.0001;
    const lng = next[1] + (Math.random() - 0.5) * 0.0001;
    setLocation(lat, lng, true);
    addLogEvent(`Nova coordenada GNSS recebida (#${currentPathIndex + 1})`);
  } else {
    addLogEvent('Aviso: Amostra recebida com sinal GNSS degradado');
  }
});

// Demo: Auto Walk
document.getElementById('btnToggleAutoWalk').addEventListener('click', (e) => {
  isAutoWalking = !isAutoWalking;
  if (isAutoWalking) {
    e.target.textContent = 'Parar Simulação';
    e.target.classList.add('btn-primary');
    e.target.classList.remove('btn-outline');
    autoWalkInterval = setInterval(() => {
      document.getElementById('btnSimulateStep').click();
    }, 4000);
  } else {
    e.target.textContent = 'Auto-Play';
    e.target.classList.remove('btn-primary');
    e.target.classList.add('btn-outline');
    clearInterval(autoWalkInterval);
  }
});

// Demo: Toggle Fix
document.getElementById('btnToggleGpsFix').addEventListener('click', () => {
  hasGnssFix = !hasGnssFix;
  if (hasGnssFix) {
    gnssFixEl.textContent = 'Fix 3D (Forte)';
    gnssFixEl.style.color = '#10b981';
    deviceStateBadge.textContent = 'Transmitindo';
    deviceStateBadge.className = 'badge badge-pulse';
    alertHeader.className = 'alert-header active';
    headerStatusText.textContent = 'SESSÃO DE EMERGÊNCIA ATIVA';
    addLogEvent('Sinal GNSS recuperado com Fix 3D');
  } else {
    gnssFixEl.textContent = 'Fix Perdido (Buscando)';
    gnssFixEl.style.color = '#ef4444';
    deviceStateBadge.textContent = 'Aguardando GPS';
    deviceStateBadge.className = 'badge badge-warning';
    alertHeader.className = 'alert-header warning';
    headerStatusText.textContent = 'AGUARDANDO FIX GNSS';
    addLogEvent('Alerta: Perda temporária de sinal de satélites GNSS');
  }
});

// Check URL query parameters for session customization
const urlParams = new URLSearchParams(window.location.search);
if (urlParams.has('session')) {
  document.getElementById('sessionIdLabel').textContent = urlParams.get('session');
}

