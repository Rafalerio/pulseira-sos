# Documentação Técnica — Pulseira SOS

**Versão canônica:** Tarefa 10 (Finalização Integral do Sistema)  
**Escopo:** Aplicativo Android, Backend Confiável Node.js, Firebase Security Rules e Portal Web Privado.  
> Hardware físico (Arduino Uno R3 + módulo Bluetooth Clássico HC-06) e seu firmware embarcado não fazem parte dos artefatos de código deste repositório.

---

## 1. Arquitetura do Aplicativo Android (`android/`)

### 1.1 Organização em Camadas
- **`domain/`**: modelos imutáveis (`SosModels.kt`), contratos de repositório (`Repositories.kt`), política fixa de retenção de 24 horas (`CoordinateRetentionPolicy.FIXED_RETENTION_HOURS = 24L`) e máquina de estados (`SosStateMachine.kt`).
- **`core/`**:
  - `serial/`: protocolo serial delimitado por `\n` (`SerialFrameEncoder.kt`, `SerialFrameDecoder.kt`).
  - `ble/` *(nomenclatura histórica de pacote)*: embora o pacote (`br.edu.pulseirasos.android.core.ble`) e símbolos de coordenação/transporte (`BleSosCoordinator`, `BleTransport`, `BlePacketValidator`, `BleLinkContract`, `DemoMockBleSimulator`, `PendingOperationType.SEND_BLE_ACK`, `ConfirmationLevel.BLE_RECEIVED`) mantenham nomes herdados das etapas iniciais de BLE, o transporte físico vigente instanciado pelo `AppContainer` é **Bluetooth Classic SPP/RFCOMM** (`AndroidClassicSppTransport`, perfil HC-06), estando `AndroidBleGattAdapter` mantido apenas como código legado não instanciado.
  - `location/`: coordenação de GPS do smartphone (`SosLocationCoordinator.kt`), recuperação pós-processo (`SosSessionRecoveryManager.kt`) e serviço em primeiro plano (`SosLocationForegroundService`).
  - `notification/`: canal de notificação de emergência (`SosNotificationController.kt`) garantindo aviso visível durante atendimento ativo.
- **`data/`**:
  - `local/`: banco **Room (`version = 4`)** em `SosDatabase.kt`, entidades em `SosEntities.kt`, DAOs, conversores e migrations não destrutivas `MIGRATION_1_2`, `MIGRATION_2_3` e `MIGRATION_3_4` (adição de `emergency_contacts.email` e ajuste da retenção de sessões encerradas de 96 h para 24 h / `86.400.000 ms`).
  - `remote/`: `OwnerAuthRepository.kt` / `FirebaseOwnerAuthRepository` (autenticação não anônima do proprietário via E-mail/Senha e compatibilidade com `signInWithGoogleIdToken` via `GoogleAuthProvider.getCredential`, isolada no modo `demo`), `HttpUrlConnectionTrustedBackendApiClient.kt` (chamadas HTTPS/local-dev autenticadas para `/v1/devices`, `/v1/contacts`, `/v1/contacts/{id}/verify/*`, `/v1/emergencies`, `/v1/emergencies/{id}/location` e `/v1/emergencies/{id}/close`) e `FirebaseEmergencyBackendRepository.kt` (escrita atômica em RTDB com fallback automático via endpoint `/v1/emergencies/{id}/location`).
- **`platform/`**:
  - `bluetooth/`: transporte físico **Bluetooth Clássico SPP / RFCOMM** (`AndroidClassicSppTransport.kt`, UUID padrão `00001101-0000-1000-8000-00805f9b34fb`) e provedor de dispositivos já pareados (`BondedDevicesProvider`).
  - `AndroidPhoneLocationProvider`: provedor de coordenadas reais do smartphone (nunca aceita `isMock = true` fora do modo `demo`).
- **`presentation/`**:
  - Jetpack Compose + Material 3 com 7 fluxos principais: `OnboardingScreen`, `DashboardScreen`, `DeviceScreen`, `ContactsScreen`, `EmergencyScreen`, `HistoryScreen` e `SettingsScreen`.

### 1.2 Invariantes de Produto e Segurança Android
1. **Origem exclusiva pela pulseira:** em `debug` e `release`, somente eventos validados provenientes da pulseira física associada disparam uma sessão SOS real. `DemoMockBleSimulator` e botões de simulação ficam isolados em `IS_DEMO_MODE == true`.
2. **Privacidade fora de emergência:** o GPS do smartphone permanece desligado fora de sessões ativas e o link de acompanhamento é removido imediatamente ao entrar em `CLOSING` / `CLOSED` / `EXPIRED`.
3. **Transparência de notificações (`SosFormatters.alertStateHonestSummary`):** diferencia 7 estágios (`NOT_REQUESTED`, `ALERT_PENDING`, `ALERT_ACCEPTED`, `ALERT_SENT`, `ALERT_DELIVERED`, `ALERT_FAILED` / `FAILED`), exibindo mensagem clara para o canal **e-mail** e nunca afirmando entrega quando o backend não está configurado ou em simulação Demo.
4. **Contatos de emergência por e-mail:** suporte a e-mail como canal primário (e telefone E.164 opcional para retrocompatibilidade), exigindo validação de formato (`EmergencyContact.isValidEmail`), `notificationOptIn` explícito e re-verificação OTP caso o endereço seja alterado.
5. **Diagnóstico técnico restrito:** informações internas de variante/protocolo em `SettingsScreen` são exibidas apenas em `BuildConfig.DEBUG || isDemoMode`.
6. **Assinatura Release protegida (`verifyReleaseSigningConfig`):** impede geração silenciosa de APK Release sem assinatura; consome `android/keystore.properties` ou variáveis `PULSEIRA_SOS_KEYSTORE_*` sem versionar segredos. Versão atual: `versionCode = 3`, `versionName = "0.3.0-etapa04"`.

---

## 2. Arquitetura do Backend Confiável (`backend/`)

### 2.1 Componentes Principais
- **`server.mjs` e `httpRouter.mjs`**: servidor HTTP Node.js sem dependência externa pesada, roteamento desacoplado (`createHttpHandler`) permitindo testes integrais sem abrir porta TCP, cabeçalhos de segurança (`X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, `Cache-Control: no-store`), CORS configurável e **rate limiting em janela deslizante** para `/v1/public/tracking/*` e rotas autenticadas de proprietário.
- **`config.mjs`**: validação estrita de variáveis de ambiente (recusa `ALERT_GATEWAY_MODE=mock`, `CORS_ALLOWED_ORIGIN=*` ou `OTP_PEPPER` fraco quando `NODE_ENV=production`), `FIXED_COORDINATE_RETENTION_MS = 24 * 60 * 60 * 1000`, validação de e-mail (`EMAIL_REGEX`) e mascaramento/redação de segredos e coordenadas em logs (`redactSecrets`).
- **`storagePort.mjs` & `firebaseAdminStorage.mjs`**: abstração dual para desenvolvimento/testes (`SqliteBackendStorage` via `node:sqlite`) e produção (`FirebaseAdminBackendStorage` via Firebase Admin SDK em Cloud Firestore + RTDB), utilizando transações reais `firestore.runTransaction()` com staging de escritas (satisfazendo estritamente "todas as leituras antes de todas as escritas"), operações RTDB adiadas para execução somente após o commit da transação Firestore (evitando efeitos colaterais duplicados em retries por contenção), atualização atômica via `ref.transaction()` no RTDB e persistência da tabela/coleção `auditEvents`.
- **`contactVerificationService.mjs`**: cadastro e atualização de contatos com e-mail normalizado (minúsculo) + telefone E.164 opcional; alteração do canal reseta `isVerified = false`. Emissão de OTP de 6 dígitos com hash HMAC + pepper, TTL configurável, cooldown de reenvio, teto por hora e limite de tentativas.
- **`emergencyService.mjs`**: criação idempotente de sessões SOS (verificando propriedade do dispositivo), geração de token privado CSPRNG de 256 bits (`pSos_...`) persistindo apenas `sha256(token)`, troca de token por Custom Auth Token (`exchangeTrackingToken`), snapshot público sanitizado (`getPublicTrackingSnapshot`), ingestão segura de localização via REST fallback (`publishLocation`), consulta de status de notificações (`getEmergencyNotifications`), encerramento com revogação atômica (`closeEmergency`) e expurgo após 24h (`purgeExpiredCoordinates`).
- **`gateways/emailGateway.mjs` & `gateways/alertGateway.mjs`**:
  - Template oficial em português (`buildEmergencyEmailPayload`) com assunto `"Alerta de emergência — Pulseira SOS"` e **proibição explícita de coordenadas no corpo do e-mail** (`assertNoCoordinatesInMessage`).
  - Gateways reais: `ResendEmailGateway` (`https://api.resend.com/emails`, com cabeçalho `Idempotency-Key` TTL 24h) e `BrevoEmailGateway` (`https://api.brevo.com/v3/smtp/email`, com `body.headers.idempotencyKey` em UUID determinístico RFC-4122, TTL 30 min e tratamento de `duplicate_parameter`) com `AbortSignal.timeout`.
  - Modo seguro padrão `DisabledAlertGateway` (nunca finge entrega) e `MockAlertGateway` exclusivo para testes/desenvolvimento não produtivo.
  - Retrocompatibilidade preservada para `WhatsAppCloudApiGateway` quando configurado manualmente.
- **`services/notificationQueueService.mjs` & `services/emailWebhookService.mjs`**:
  - Fila persistente com backoff exponencial, bloqueio de novas tentativas quando a sessão encerra ou expira e recuperação segura pós-reinício (`recoverAfterRestart()`): tarefas `IN_PROGRESS` já com `providerMessageId` são promovidas sem reenvio; tarefas `IN_PROGRESS` sem `providerMessageId` jamais sofrem reenvio automático cego (só reconciliam dentro da margem de TTL em provedor idempotente com a mesma chave, marcando `OUTCOME_UNCERTAIN` nos demais casos — reconhecendo a ausência de garantia matemática de entrega *exactly-once*).
  - Endpoints `POST /v1/webhooks/email`, `/v1/webhooks/email/resend` e `/v1/webhooks/email/brevo` autenticando pelos mecanismos reais de cada provedor:
    - **Resend (Svix):** valida cabeçalhos `svix-id`, `svix-timestamp` e `svix-signature` (`v1,<base64>`, com suporte a rotação) usando `RESEND_WEBHOOK_SECRET` (`whsec_...`) e janela `RESEND_WEBHOOK_TOLERANCE_SECONDS`.
    - **Brevo:** não possui assinatura HMAC nativa; autentica via **Bearer Token**, **HTTP Basic Auth** ou **cabeçalho customizado** configurado na Brevo.
    - Deduplicação atômica (`webhookEvents` por `svix-id` e chave semântica), diferenciando `sent`/`request` (`ALERT_SENT`), `delivered` (`ALERT_DELIVERED`), `opened` (`openedAtMs` apenas), `soft_bounce`/`delayed` (aviso não terminal) e `bounced`/`hard_bounce`/`failed`/`complained` (`ALERT_FAILED`).

---

## 3. Firebase Security Rules (`firestore.rules` & `database.rules.json`)

- **Cloud Firestore (`firestore.rules` & `firestore.indexes.json`):** acesso negado por padrão; leitura de contatos/dispositivos/eventos/sessões restrita ao proprietário autenticado (`isAuthenticated()` rejeita `role == 'tracking_contact'`, `sign_in_provider == 'anonymous'` e `sign_in_provider == 'custom'`); proteção contra alteração indevida de campos protegidos em `contacts` (ex.: `isVerified` não pode ser promovido pelo cliente e mudar `email` ou `phoneE164` exige `isVerified == false`); coleções `trackingTokens`, `notificationTasks`, `webhookEvents` e `auditEvents` com escrita/leitura bloqueadas para clientes. Índices compostos declarados em `firestore.indexes.json`, incluindo `sosEvents (deviceId ASC, deviceSequence DESC)` e `auditEvents (emergencyId ASC, occurredAtMs DESC)`.
- **Realtime Database (`database.rules.json`):** `/trackingSessions/{emergencyId}` permite leitura controlada apenas quando `serviceStatus.status` está ativo e `now < expiresAt`, validando `tokenControl` e `customToken` com claim `emergencyId` + `role === "tracking_contact"`; amostras escritas pelo app (`origin === "PHONE"`, `isMock === false`, sequência monotônica, `endedAt + 86400000 ms`) respeitam exatamente a retenção de 24 horas.

---

## 4. Portal Web Privado (`public/`)

- **`portal-session-client.js`**:
  - Migra `?token=` para fragmento `#token=` (`window.history.replaceState`) antes de trafegar ou inicializar bibliotecas externas.
  - Valida `backendBaseUrl` exigindo HTTPS em produção e aceitando HTTP apenas em `localhost`/`127.0.0.1`.
  - Suporta fluxo primário (`/v1/public/tracking/exchange` + Firebase Auth + listeners RTDB) e fallback automático via **`/v1/public/tracking/snapshot`** com polling periódico quando o Firebase client SDK não estiver configurado no ambiente.
  - Classifica frescor das coordenadas em `PENDING`, `CURRENT` e `STALE` (`MAX_FRESH_LOCATION_AGE_MS = 120_000 ms`) e sanitiza o rótulo do dispositivo (`sanitizePublicDeviceLabel`) ocultando IDs brutos de sessão/hardware.
- **`app.js` & `index.html`**:
  - Painel Leaflet + OpenStreetMap (sem chave paga de mapas), marcador pulsante, círculo de precisão, histórico recente de até 200 pontos, atualização do indicador de idade a cada segundo, bloqueio/revogação imediata quando a sessão encerra ou expira e Modo Demo isolado em `#demo=1`.
