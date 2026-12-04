// Configuração Web do Firebase e do Serviço Externo Confiável para o Portal Pulseira SOS.
//
// SEGURANÇA E TRANSPARÊNCIA:
// - Nenhuma chave de API fictícia ou token administrativo é versionado neste repositório.
// - Em deploy no Firebase Hosting (ou `firebase emulators:start`), o portal descobre
//   automaticamente a configuração Firebase via `/__/firebase/init.json`.
// - Preencha `window.PULSEIRA_BACKEND_BASE_URL` com a URL HTTPS do serviço externo confiável
//   responsável por validar `#token=...` e emitir o Custom Auth Token para `/trackingSessions`.
//
// Exemplo:
// window.PULSEIRA_BACKEND_BASE_URL = "https://api-sos.seu-dominio.edu.br";

window.PULSEIRA_FIREBASE_CONFIG = window.PULSEIRA_FIREBASE_CONFIG || null;
window.PULSEIRA_BACKEND_BASE_URL = window.PULSEIRA_BACKEND_BASE_URL || null;
