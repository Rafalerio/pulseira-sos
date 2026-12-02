// Configuração Web do Firebase para o Portal de Acompanhamento Pulseira SOS.
//
// SEGURANÇA E TRANSPARÊNCIA:
// - Nenhuma chave de API fictícia é inventada neste repositório.
// - Em deploy no Firebase Hosting (ou `firebase emulators:start`), o portal descobre
//   automaticamente a configuração oficial via `/__/firebase/init.json`.
// - Caso hospede os arquivos estáticos fora do Firebase Hosting, preencha o objeto
//   `window.PULSEIRA_FIREBASE_CONFIG` abaixo com os valores reais do seu Web App no
//   Firebase Console (Project Settings -> Your apps -> Web app):
//
// window.PULSEIRA_FIREBASE_CONFIG = {
//   apiKey: "...",
//   authDomain: "pulseira-sos.firebaseapp.com",
//   databaseURL: "https://pulseira-sos-default-rtdb.firebaseio.com",
//   projectId: "pulseira-sos",
//   appId: "..."
// };

window.PULSEIRA_FIREBASE_CONFIG = window.PULSEIRA_FIREBASE_CONFIG || null;
