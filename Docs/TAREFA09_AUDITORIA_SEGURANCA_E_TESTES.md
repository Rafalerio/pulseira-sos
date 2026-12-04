# Tarefa 09 — Auditoria de Segurança e Matriz de Testes Integrados (Pulseira SOS)

**Branch:** `main`  
**Escopo:** Consolidação da assinatura Release Android (Parte B) + Auditoria de Segurança e Testes Integrados (Parte C e D), mantendo compatibilidade integral com **Firebase Spark** e com a restrição de **zero execuções em runtime**.  
**Regra de produto preservada:** somente a **pulseira física associada** (Bluetooth Classic SPP/RFCOMM) inicia uma emergência SOS real; não existe GPS na pulseira.

---

## 1. Resumo Executivo e Classificação de Vulnerabilidades

Durante a auditoria estática do aplicativo Android, backend confiável, regras Firebase e portal web, foram identificados os pontos abaixo:

| ID | Severidade | Componente | Descrição | Status nesta entrega |
|----|------------|------------|-----------|----------------------|
| **SEC-01** | **Alta** | `backend/src/httpRouter.mjs` | `authenticateBearer` usava fallback `'google.com'` quando `firebase.sign_in_provider` estava ausente e não bloqueava explícita e uniformemente Custom Auth Tokens de contato (`role == 'tracking_contact'`, `sign_in_provider == 'custom'`). | **Corrigida** (`TRACKING_TOKEN_FORBIDDEN` + fail-closed `unknown`). |
| **SEC-02** | **Alta** | `public/portal-session-client.js` | `?backend=` / `#backend=` sobrescrevia `window.PULSEIRA_BACKEND_BASE_URL` mesmo fora de `localhost`, possibilitando redirecionar a troca de token privado para servidor terceiro via link adulterado. | **Corrigida** (override aceito somente em `localhost`/`127.0.0.1`; produção exige `https://` global fixo). |
| **SEC-03** | **Alta** | `backend/src/services/whatsappWebhookService.mjs` & `storagePort.mjs` | Verificação de deduplicação do webhook acontecia antes de abrir `runTransaction`, e `SqliteBackendStorage.runTransaction` não serializava chamadas assíncronas concorrentes (`BEGIN IMMEDIATE`). | **Corrigida** (deduplicação atômica dentro da transação + mutex FIFO por Promise em `SqliteBackendStorage` e `FirebaseAdminBackendStorage`). |
| **SEC-04** | **Média** | `backend/src/config.mjs` | Em `NODE_ENV=production`, `CORS_ALLOWED_ORIGIN` assumia `*` por padrão se omitido. | **Corrigida** (rejeita `*` em produção e adota `PORTAL_BASE_URL` como padrão). |
| **SEC-05** | **Média** | `backend/src/services/whatsappWebhookService.mjs` | `verifyChallenge` comparava `hub.verify_token` com `safeEqualHex` (case-insensitive) em vez de comparação exata em tempo constante. | **Corrigida** (`safeEqualSecret` UTF-8 case-sensitive + validação de `hub.challenge`). |
| **SEC-06** | **Média** | `backend/src/services/notificationQueueService.mjs` & `alertGateway.mjs` | Chamada `fetch` à Meta Graph API sem `AbortSignal.timeout`, e falha transitória durante encerramento concorrente da sessão ainda podia agendar `RETRY_SCHEDULED`. | **Corrigida** (`AbortSignal.timeout` -> `REQUEST_TIMEOUT` + verificação do estado da sessão dentro da transação pós-gateway). |
| **SEC-07** | **Média** | `android/.../TrustedBackendApiClient.kt` & `AndroidManifest.xml` | `contactId` / `emergencyId` interpolados diretamente no path HTTP sem validação/codificação e `HttpURLConnection` aceitando redirects; `AndroidManifest.xml` sem bloqueio explícito global de cleartext HTTP. | **Corrigida** (`encodePathSegment`, `instanceFollowRedirects = false`, parsing seguro de JSON de erro, `usesCleartextTraffic="false"` no `main` e `networkSecurityConfig` restrito ao `debug` para `localhost`/`10.0.2.2`). |
| **SEC-08** | **Média** | `firestore.rules` | `isAuthenticated()` não barrava Custom Auth Token (`tracking_contact`) ou provedor anônimo; `devices` e `sosEvents` não validavam regex de IDs seguros e exclusão explícita de `PULSEIRA-SMARTPHONE` / `DEMO-*` / `sos-app-*`. | **Corrigida** (regras reforçadas em `firestore.rules` e cabeçalhos `no-referrer`/`nosniff`/`DENY`/`no-store` em `firebase.json`; pendente execução em runtime no Emulator Suite). |
| **SEC-09** | **Baixa** | `public/app.js` & `httpRouter.mjs` | Popup do Leaflet usava interpolação HTML de string (`braceletIdLabel.textContent`); rotas do backend sem `decodeURIComponent` protegido nem validação estrita de objeto JSON. | **Corrigida** (DOM seguro com `textContent`, `safeDecodePathParam`, `parseJsonObject`, cabeçalhos HTTP de segurança e ampliação de `redactSecrets`). |
| **SEC-10** | **Baixa** | `backend/src/storage/firebaseAdminStorage.mjs` | `runTransaction` serializa concorrência dentro da **mesma instância Node.js**; em implantação horizontal multi-instância será necessário utilizar `firestore.runTransaction` nativo em fluxos distribuídos. | **Documentada / Mitigação parcial** (não classificada como corrigida para multi-instância). |
| **SEC-11** | **Informativa** | `android/app/build.gradle.kts` | `isMinifyEnabled = false` na variante `release` (sem ofuscação R8 ainda ativada por cautela com reflexão Gson/Firebase antes de testes físicos). | **Documentada** para avaliação pós-validação física. |

---

## 2. Correções Realizadas por Camada

- **Backend confiável (`backend/src/`):**
  - [config.mjs](../backend/src/config.mjs): `SAFE_ID_REGEX`, `SAFE_EMERGENCY_ID_REGEX`, `safeEqualSecret`, bloqueio de `CORS_ALLOWED_ORIGIN=*` em produção, timeout configurável (`WHATSAPP_REQUEST_TIMEOUT_MS`) e ampliação de `redactSecrets`.
  - [httpRouter.mjs](../backend/src/httpRouter.mjs): cabeçalhos `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `safeDecodePathParam`, `parseJsonObject` e `authenticateBearer` fail-closed contra tokens anônimos e `tracking_contact`.
  - [emergencyService.mjs](../backend/src/services/emergencyService.mjs): `_assertOwnerAuth` e validação de `SAFE_ID_REGEX` / `SAFE_EMERGENCY_ID_REGEX` em `deviceId`, `eventId` e `emergencyId`.
  - [contactVerificationService.mjs](../backend/src/services/contactVerificationService.mjs): validação `SAFE_ID_REGEX`, consistência de `nowMs` e revalidação de `phoneE164` mesmo quando `record.status == 'VERIFIED'`.
  - [notificationQueueService.mjs](../backend/src/services/notificationQueueService.mjs): bloqueio de retry caso a sessão seja encerrada/expirada durante a chamada ao provedor.
  - [alertGateway.mjs](../backend/src/gateways/alertGateway.mjs): timeout explícito com retorno `TRANSIENT_FAILURE` (`REQUEST_TIMEOUT`).
  - [whatsappWebhookService.mjs](../backend/src/services/whatsappWebhookService.mjs): `safeEqualSecret` + validação de `hub.challenge` + deduplicação atômica dentro da transação.
  - [storagePort.mjs](../backend/src/storage/storagePort.mjs) & [firebaseAdminStorage.mjs](../backend/src/storage/firebaseAdminStorage.mjs): mutex FIFO por Promise em `runTransaction`.
- **Firebase e Portal (`firestore.rules`, `firebase.json`, `public/`):**
  - [firestore.rules](../firestore.rules): bloqueio de `tracking_contact`/anônimo em `isAuthenticated()`, validação `isSafeIdentifier` e rejeição explícita de `PULSEIRA-SMARTPHONE`, `DEMO-*` e `sos-app-*`.
  - [firebase.json](../firebase.json): cabeçalhos `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Permissions-Policy` e `Cache-Control: no-store` em `/index.html`.
  - [portal-session-client.js](../public/portal-session-client.js) e [app.js](../public/app.js): bloqueio de `?backend=` / `#backend=` fora de `localhost` e renderização DOM segura no popup do mapa.
- **Android (`android/app/`):**
  - [AndroidManifest.xml](../android/app/src/main/AndroidManifest.xml), [network_security_config.xml](../android/app/src/debug/res/xml/network_security_config.xml) e [debug/AndroidManifest.xml](../android/app/src/debug/AndroidManifest.xml): `usesCleartextTraffic="false"` no manifesto principal e exceção restrita ao build `debug` para `localhost`/`127.0.0.1`/`10.0.2.2`.
  - [TrustedBackendApiClient.kt](../android/app/src/main/java/br/edu/pulseirasos/android/data/remote/TrustedBackendApiClient.kt): `instanceFollowRedirects = false`, `encodePathSegment` e parser resiliente de erro HTTP.

---

## 3. Matriz de Autenticação e Autorização

| Ator / Credencial | Origem | Rotas / Dados Permitidos | Bloqueios Obrigatórios |
|-------------------|--------|--------------------------|------------------------|
| **Proprietário autenticado** (`uid`, provedor não anônimo) | App Android | `/v1/devices`, `/v1/contacts`, `/v1/contacts/{id}/verify/*`, `POST /v1/emergencies`, `GET /v1/emergencies/{id}`, `POST /v1/emergencies/{id}/close`; Firestore `users/{uid}`, `devices`, `sosEvents` próprios; escrita de amostras em `/trackingSessions/{id}/current` e `samples`. | Não cria `emergencySessions` no Firestore, não altera `isVerified`, `alertState`, `endedAt`, `coordinateRetentionUntil`, `trackingTokens`, nem lê dados de outros usuários. |
| **Contato via Link Privado** (`role = tracking_contact`, Custom Auth Token) | Portal Web | `POST /v1/public/tracking/exchange` (com token válido); leitura RTDB de `/trackingSessions/{emergencyId}/{serviceStatus, publicStatus, current, samples}` enquanto `ACTIVE` e `activeTokenId == tokenId`. | Bloqueado em **todas** as rotas `/v1/*` do backend (`403 TRACKING_TOKEN_FORBIDDEN`), bloqueado em todo o Firestore (`isAuthenticated()`), bloqueado em `/trackingSessions/{id}/meta` e `/privateSessions`. |
| **Visitante não autenticado** | Internet | `GET /health` e `POST /v1/public/tracking/exchange` (somente com token de 256 bits válido e sessão ativa). | Sem acesso a Firestore, RTDB ou rotas autenticadas (`401`). |
| **Webhook Meta / WhatsApp** | Provedor externo | `GET/POST /v1/webhooks/whatsapp` com `WHATSAPP_WEBHOOK_VERIFY_TOKEN` exato (`GET`) ou `X-Hub-Signature-256` HMAC-SHA256 válido + janela temporal (`POST`). | Rejeita assinatura ausente/inválida (`401`), timestamp fora da janela (`400`) e reprocessa webhooks repetidos sem alterar estado (`duplicate: true`). |
| **Backend Confiável** (Admin SDK) | Serviço externo (Spark) | Único componente autorizado para `trackingTokens`, `contactVerifications`, `notificationTasks`, `webhookEvents`, criação/fechamento/expurgo de sessões e emissão de Custom Tokens. | Credencial de serviço e segredos ficam fora do Git, APK e portal web. |

---

## 4. Fluxo de Tokens Privados e Política de Retenção

1. Somente o backend gera o segredo de acesso (`256 bits` via `crypto.randomBytes(32)` em `Base64URL`, 43 caracteres). O app Android nunca fabrica URL privada offline (`prepareLocalSessionTrackingUrl` retorna `null`).
2. O backend persiste apenas `SHA-256(token)` em `trackingTokens/{tokenHash}` e `/trackingSessions/{id}/tokenControl/activeTokenId`.
3. O link é entregue usando fragmento `#token=...` (`portal-session-client.js` migra eventuais `?token=` com `history.replaceState`), combinado com `<meta name="referrer" content="no-referrer">` e `Referrer-Policy: no-referrer`.
4. Ao abrir o portal, o navegador troca o token em `POST /v1/public/tracking/exchange` por um Firebase Custom Token com claims `{ role: 'tracking_contact', emergencyId, tokenId }` somente se `token.status === 'ACTIVE'`, `session` estiver ativa e não expirada.
5. Ao encerrar (`CLOSED`) ou expirar (`EXPIRED` após 60 min), `trackingTokens` é marcado `REVOKED`/`EXPIRED`, `tokenControl/activeTokenId` é sobrescrito com `REVOKED_{endedAt}` e novas trocas ou leituras de contato são bloqueadas imediatamente.
6. As coordenadas permanecem sob retenção fixa de **96 horas** (`endedAt + 345600000 ms`) e são expurgadas por `purgeExpiredCoordinates()`.

---

## 5. Fluxo de Notificações e Webhooks

- **Elegibilidade:** apenas contatos com `notificationOptIn === true` **e** `isVerified === true` (após confirmação de OTP de 6 dígitos com HMAC-SHA256, TTL, cooldown, limite/hora e lockout).
- **Idempotência:** chave determinística `${emergencyId}:${contactId}:EMERGENCY_SOS` em `notificationTasks` (`SHA-256` como `taskId`).
- **Estados diferenciados (sem confusão semântica):**
  - `ALERT_PENDING` -> tarefa na fila antes da aceitação pelo provedor.
  - `ALERT_ACCEPTED` -> HTTP 2xx da Meta Graph API com retorno de `wamid` (**não** significa entregue).
  - `ALERT_SENT` -> webhook assinado confirmando `status = sent`.
  - `ALERT_DELIVERED` -> webhook assinado confirmando `status = delivered` (`read` registra `readAtMs` sem regredir ou mascarar entrega).
  - `FAILED` -> falha permanente (`DisabledAlertGateway`, erro 4xx não transitório, esgotamento de tentativas ou webhook `failed`).
- **Isolamento de falhas e cancelamento:** falha em um contato não interrompe outros contatos (`deliverySummary.hasPartialFailure`); encerramento da sessão cancela envios ou retentativas pendentes (`CANCELLED_SESSION_ENDED`).

---

## 6. Matriz de Testes Integrados (Executados vs. Pendentes)

### Executados nesta etapa (sem runtime externo)

| Suíte | Comando | Resultado observado | Cobertura principal |
|-------|---------|---------------------|---------------------|
| Verificação estática JSON / JS / MJS | `node -e "JSON.parse(...)"` + `node --check ...` | **Aprovado** (`JSON_OK`, exit `0`) | Sintaxe de `database.rules.json`, `firebase.json`, backend, portal e testes de regras. |
| Testes Backend e Portal (Node.js) | `npm run test:backend` | **15/15 aprovados** (`3` suites, `fail 0`) | Criação/idempotência SOS, OTP, fila/SQLite, timeout WhatsApp, corrida de encerramento, webhooks concorrentes, tokens/revogação/expiração/expurgo 96h, proteção contra `tracking_contact`, auth anônima, cross-owner, `#token=` e bloqueio de override de backend. |
| Testes Unitários Android (`Debug`) | `.\gradlew.bat testDebugUnitTest` (JDK 21) | **117/117 aprovados** (`0` falhas) | Máquina de estados SOS, codec/validador SPP, ACK antes/após Room, outbox/recuperação offline->online, localização, rejeição de `PULSEIRA-SMARTPHONE`/`DEMO-*`, `TrustedBackendApiClient` e ViewModels. |
| Testes Unitários Android (`Demo`) | `.\gradlew.bat testDemoUnitTest` (JDK 21) | **117/117 aprovados** (`0` falhas) | Preservação do simulador DEMO/MOCK isolado sem tocar backend real. |
| Builds Android & Lint | `.\gradlew.bat assembleDebug assembleDemo compileReleaseKotlin lintVitalRelease` (JDK 21) | **`BUILD SUCCESSFUL`** | Geração de `app-debug.apk`, `app-demo.apk`, compilação Release e `lintVitalRelease`. |
| Guarda de assinatura Release | `.\gradlew.bat assembleRelease` (sem keystore) | **Falha controlada em `:app:verifyReleaseSigningConfig`** | Garante que nenhum APK Release não assinado seja distribuído. |

### Pendentes por restrição obrigatória de runtime

| Validação Pendente | Comando / Procedimento | Motivo da Pendência |
|--------------------|------------------------|---------------------|
| Regras Firestore e RTDB no Emulator Suite | `npm run test:rules` (`firebase-tools emulators:exec`) | Proibição explícita de iniciar Firebase Emulator Suite nesta tarefa. |
| Geração e verificação do `app-release.apk` assinado | Configurar `android/keystore.properties` ou `PULSEIRA_SOS_KEYSTORE_*` -> `assembleRelease` -> `apksigner verify` | Keystore de produção pertence ao proprietário e não deve ser inventada nem versionada. |
| Instalação manual no Samsung Galaxy S23 | Instalação via ADB / arquivo APK assinado | Proibição explícita de testes em dispositivo físico/emulador. |
| Entrega real WhatsApp Cloud API e backend HTTPS | `WHATSAPP_ENABLED=true` + conta Meta + `serviceAccountKey` | Proibição de notificações reais e ausência de credenciais de produção no repositório. |
| Integração física Arduino UNO R3 + HC-06 | Pareamento Bluetooth + RFCOMM SPP real | Pertence à **Tarefa 10**. |

---

## 7. Preparação e Pendências para a Tarefa 10 (Arduino UNO R3 + HC-06)

- **Pronto no app Android:** camada física Bluetooth Classic SPP (`AndroidClassicSppTransport`, `SerialFrameEncoder`/`SerialFrameDecoder`, `ClassicSppConfig` com UUID SPP `00001101-0000-1000-8000-00805F9B34FB`), derivação determinística de `deviceId` a partir do MAC pareado e contrato JSON estrito em `BleProtocol` (`"message_type":"SOS_TRIGGER"` + `"sequence"`, sem coordenadas na pulseira).
- **Pendências na Tarefa 10:**
  1. Firmware do Arduino UNO R3 transmitindo quadros UTF-8 terminados por `\n` dentro do limite de linha SPP (`<= 256` bytes) com `device_id`, `event_id` único e `sequence` monotônico em memória não volátil (EEPROM) após reinicializações.
  2. Recepção e validação no Arduino do quadro de retorno `ACK` (`LOCAL_PERSISTED` / `DUPLICATE_PERSISTED`) enviado pelo app Android via `OutputStream`.
  3. Validação em bancada da estabilidade serial do HC-06 (baud rate, delimitação `CRLF`/`LF`, reconexão após perda de alcance e consumo).
  4. Configuração de ambiente real (Firebase Emulator / projeto Firebase + backend confiável + WhatsApp Cloud API + keystore Release do proprietário) para testes ponta a ponta.
