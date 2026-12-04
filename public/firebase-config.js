// Configuração Web do Firebase e do Serviço Externo Confiável para o Portal Pulseira SOS.
//
// SEGURANÇA E TRANSPARÊNCIA:
// - Nenhuma chave de API fictícia, credencial real ou token administrativo é versionado neste repositório.
// - Em deploy no Firebase Hosting (projeto `pulseira-sos`) ou via Emulators, o portal descobre
//   automaticamente a configuração pública do Web App via `/__/firebase/init.json`.
// - Se o portal for hospedado fora do Firebase Hosting, preencha `window.PULSEIRA_FIREBASE_CONFIG`
//   com a saída de:
//     npx -y firebase-tools@latest apps:sdkconfig WEB --project pulseira-sos
//   Atenção: copie a `databaseURL` exata exibida no Console do Firebase Realtime Database
//   (instâncias fora de `us-central1` usam domínio regional `*.firebasedatabase.app`).
// - Preencha `window.PULSEIRA_BACKEND_BASE_URL` com a URL HTTPS do backend Node.js confiável
//   responsável por validar `#token=...`, emitir o Custom Auth Token para `/trackingSessions`
//   e servir o fallback de snapshot (`GET /api/v1/tracking/snapshot`) caso o SDK Web não esteja ativo.
//
// Exemplo (somente placeholders — substituir pelos valores reais no ambiente de deploy):
// window.PULSEIRA_BACKEND_BASE_URL = "https://api-sos.seu-dominio.edu.br";
// window.PULSEIRA_FIREBASE_CONFIG = {
//   apiKey: "<FIREBASE_WEB_API_KEY>",
//   authDomain: "pulseira-sos.firebaseapp.com",
//   databaseURL: "<FIREBASE_REALTIME_DATABASE_URL>",
//   projectId: "pulseira-sos",
//   appId: "<FIREBASE_WEB_APP_ID>"
// };

window.PULSEIRA_FIREBASE_CONFIG = window.PULSEIRA_FIREBASE_CONFIG || null;
window.PULSEIRA_BACKEND_BASE_URL = "pulseira-sos.rafael-avalerio001.workers.dev";
