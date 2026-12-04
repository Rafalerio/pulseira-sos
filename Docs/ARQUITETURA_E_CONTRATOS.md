# Arquitetura e Contratos de Integração — Pulseira SOS

Documento canônico dos contratos de dados, fronteiras de confiança, APIs HTTP, protocolo serial e regras de ciclo de vida do sistema **Pulseira SOS**.

---

## 1. Fronteira de Confiança e Responsabilidades

| Componente | Nível de Confiança | Responsabilidades Permitidas | Operações Proibidas |
|---|---|---|---|
| **Pulseira Física (Arduino + HC-06)** | Dispositivo periférico | Enviar `SOS_EVENT` e `DEVICE_STATUS` via serial Bluetooth Clássico SPP e receber `ACK` | Sem GNSS próprio; não acessa rede nem Firebase |
| **App Android (Proprietário)** | **Cliente não confiável** | Receber serial SPP, persistir localmente (`Room v4`), obter GPS do celular **somente em SOS ativo**, enviar localização em RTDB/HTTP fallback e solicitar operações autenticadas ao backend | Não gera `trackingToken` nem `customToken`; não auto-verifica contatos; não expõe disparo real sem pulseira |
| **Backend Confiável (`backend/`)** | **Autoridade central** | Validar Firebase ID Token, verificar associação dispositivo↔proprietário, gerenciar OTP de contatos, gerar tokens CSPRNG (`sha256`), assinar Custom Auth Tokens, enfileirar e-mails, validar webhooks HMAC, publicar snapshots públicos e expurgar dados após 24h | Nunca expõe chaves, `ownerId`, `deviceId` bruto, e-mails ou `tokenHash` em rotas públicas |
| **Portal Web (`public/`)** | **Cliente público restrito** | Ler sessão apenas mediante `#token=...` validado pelo backend; exibir mapa Leaflet/OSM, status da sessão e frescor da localização (`PENDING`/`CURRENT`/`STALE`) | Nunca acessa Firestore diretamente; nunca escreve em RTDB; nunca exibe e-mails de contatos ou IDs internos |

---

## 2. Protocolo Serial com a Pulseira (`Bluetooth Clássico SPP`)

- **Transporte:** Bluetooth Clássico RFCOMM SPP (`00001101-0000-1000-8000-00805f9b34fb`), enquadramento JSON delimitado por `\n` (máximo 1024 bytes por frame, detalhes em [`SERIAL_FRAMING_SPP.md`](SERIAL_FRAMING_SPP.md)).
- **Tipos de quadro:**
  - `SOS_EVENT` (Pulseira → App): `protocolVersion`, `eventId`, `deviceId`, `deviceSequence` (monotônico), `batteryPercentage` (opcional), `triggeredAtEpochMs` (opcional).
  - `DEVICE_STATUS` (Pulseira → App): telemetria periódica da pulseira.
  - `ACK` (App → Pulseira): confirmação correlacionada com `eventId`, `deviceSequence` e `status`.

---

## 3. Contratos HTTP do Backend Confiável (`/v1/*` e `/health`)

### 3.1 Saúde e Diagnóstico
- `GET /health`: retorna `{ status: "ok", gatewayMode, emailConfigured, emailProvider, coordinateRetentionHours: 24, ... }` sem vazar credenciais.

### 3.2 Rotas Autenticadas do Proprietário (`Authorization: Bearer <Firebase ID Token>`)
*(Rejeita sessões anônimas e Custom Tokens de acompanhamento.)*

| Método & Rota | Finalidade | Observações de Segurança |
|---|---|---|
| `POST /v1/devices` | Associa/atualiza pulseira do proprietário | Rejeita IDs sintéticos (`PULSEIRA-SMARTPHONE`, `DEMO-*`) |
| `POST /v1/contacts` | Cria/atualiza contato com `email` (primário, normalizado em minúsculas) e/ou `phoneE164` opcional | Alterar `email` ou `phoneE164` força `isVerified = false` no servidor |
| `POST /v1/contacts/:contactId/verify/request` | Gera OTP de 6 dígitos e envia por e-mail via gateway configurado | Cooldown por contato e limite por hora; OTP persistido apenas como HMAC+pepper |
| `POST /v1/contacts/:contactId/verify/confirm` | Confirma código OTP e marca `isVerified = true` | Limite estrito de tentativas (`OTP_MAX_ATTEMPTS`) |
| `POST /v1/emergencies` | Cria sessão SOS idempotente para dispositivo associado, gera token CSPRNG (`trackingUrl`), cria `/trackingSessions/{emergencyId}` no RTDB e enfileira e-mails para contatos elegíveis | Se houver 0 contatos elegíveis (`notificationOptIn && isVerified`), `alertState` inicia em `ALERT_FAILED`; registra evento em `auditEvents` |
| `GET /v1/emergencies/:emergencyId` | Consulta estado autoritativo da sessão | Restrito ao `ownerId` da sessão |
| `POST /v1/emergencies/:emergencyId/location` | Recebe coordenada real do smartphone (`origin = "PHONE"`, `isMock = false`, sequência monotônica) e atualiza RTDB | Rejeita amostras simuladas ou sessões encerradas/expiradas |
| `GET /v1/emergencies/:emergencyId/notifications` | Lista status por contato com destino mascarado (`maskedDestination`) e estágios/timestamps sem expor segredos ou tokens internos | Restrito ao `ownerId` da sessão |
| `POST /v1/emergencies/:emergencyId/close` | Encerra sessão, revoga token no Firestore e `tokenControl` no RTDB, calcula `endedAt + 86.400.000 ms` e interrompe novas entregas da fila | Registra auditoria `SESSION_CLOSED` |

### 3.3 Rotas Públicas e Webhooks
- `POST /v1/public/tracking/exchange`: valida `{ token }`, confere `status === 'ACTIVE'` em `trackingTokens/{tokenHash}` e sessão não encerrada/não expirada; retorna `{ customToken, emergencyId, deviceLabel, expiresAtMs }`. Protegido por rate limit em janela deslizante (`429 RATE_LIMIT_EXCEEDED`).
- `POST /v1/public/tracking/snapshot`: fallback completo para o portal quando o Firebase client SDK não está configurado; retorna `{ status, deviceLabel, startedAtMs, expiresAtMs, phoneLocationState, batteryPercentage, lastUpdatedAtMs, serviceStatus, publicStatus, current, samples }`. Sem PII nem IDs internos (`ownerId`, `deviceId`, `emergencyId`, e-mails ou `tokenHash`).
- `POST /v1/webhooks/email`: processa eventos de entrega (`sent`, `delivered`, `opened`, `bounced`, `failed`, `complained`) com verificação obrigatória **HMAC-SHA256** (`X-Email-Signature-256: sha256=...`), janela anti-replay (`webhookMaxAgeSeconds`) e deduplicação em `webhookEvents`.
- `GET/POST /v1/webhooks/whatsapp`: suporte legado preservado com verificação `X-Hub-Signature-256`.

---

## 4. Ciclo de Vida de Estados e Notificações

- **Estados de sessão (`SosState`):** `IDLE`, `MONITORING`, `TRIGGER_RECEIVED`, `LOCAL_EVENT_SAVED`, `SESSION_CREATING`, `SESSION_CREATED`, `WAITING_LOCATION`, `TRACKING`, `DEGRADED`, `RETRY_PENDING`, `CLOSING`, `CLOSED`, `EXPIRED`, `FAILED`.
- **Estágios honestos de notificação (`AlertDeliveryState`):**
  1. `NOT_REQUESTED` — persistido apenas localmente;
  2. `ALERT_PENDING` — sessão registrada, aguardando processamento da fila;
  3. `ALERT_ACCEPTED` — aceito pela API do provedor de e-mail (Resend/Brevo);
  4. `ALERT_SENT` — confirmado como enviado (`sent` via webhook);
  5. `ALERT_DELIVERED` — confirmado como entregue ao destinatário (`delivered` via webhook);
  6. `ALERT_FAILED` / `FAILED` — falha permanente, zero contatos elegíveis ou bounce no webhook.
  *(Eventos `opened` registram `openedAtMs` para auditoria sem regressão nem inferência falsa de entrega.)*

---

## 5. Política Fixa de Retenção (24 Horas) e Frescor de Coordenadas

- **Retenção pós-encerramento:** `retainUntil = endedAt + 24 horas` (`86.400.000 ms`, não configurável pelo cliente). Para sessões expiradas, `endedAt = expiresAt`.
- **Bloqueio e expurgo:** leitura de coordenadas após `retainUntil` é negada fail-closed no aplicativo (`Room v4`), backend (`SQLite`/`Admin`) e regras Firebase; expurgo físico remove amostras vencidas e sanitiza registros expirados.
- **Classificação de frescor no portal e app:** `PENDING` (sem coordenada válida), `CURRENT` (idade ≤ 120 s) e `STALE` (idade > 120 s — exibido explicitamente como última posição conhecida desatualizada).
