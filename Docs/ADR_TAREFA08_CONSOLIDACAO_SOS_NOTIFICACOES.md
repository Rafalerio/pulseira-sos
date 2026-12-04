> [!NOTE] Registro arquitetural histórico (Tarefa 08) — complementado pela Tarefa 10
> As decisões desta ADR continuam válidas quanto à fronteira de confiança Android ↔ Backend ↔ Portal e `/trackingSessions/{emergencyId}`, tendo sido expandidas na Tarefa 10 com **canal automático por e-mail (Resend/Brevo)**, **retenção fixa de 24 horas**, **snapshot público fallback** e `auditEvents`. Consulte [`Docs/ARQUITETURA_E_CONTRATOS.md`](ARQUITETURA_E_CONTRATOS.md).

# ADR — Tarefa 08: Consolidação do Fluxo SOS Real, Migração para v1.2 e Serviço de Notificações

- **Status:** Aceito e implementado na branch `feat/sos-consolidation-and-notifications` (base `retoques` `3303b2b`)
- **Data:** 03/12/2026
- **Referências normativas:**
  - `Docs/Pulseira_SOS_Android_v1.2.md`
  - `Docs/Pulseira_SOS_Backend_Firebase_Etapa01.md`
  - `Docs/ADR_BLUETOOTH_CLASSIC_SPP.md`

---

## 1. Contexto e Divergência Encontrada na Branch `retoques`

Durante a auditoria da branch `retoques` (`3303b2b`), foram identificadas quatro divergências estruturais críticas em relação à especificação consolidada `v1.2`:

1. **Modelo de sessão no Realtime Database (`/privateSessions/{accessToken}` vs. `v1.2` `/trackingSessions/{emergencyId}`):**
   - A branch `retoques` introduziu o caminho `/privateSessions/{accessToken}` escrito diretamente pelo app Android, armazenando o token privado em texto claro como chave do nó RTDB, sem registro correspondente no Firestore (`emergencySessions`, `trackingTokens/{tokenHash}`, `sosEvents`), permitindo que o portal web lesse diretamente sem Custom Auth Token e incluindo `deviceId` dentro das amostras `current`/`samples`.
2. **Cliente não confiável executando operações privilegiadas e autenticação anônima:**
   - O `AndroidFirebaseRealtimeSessionClient` autenticava o proprietário via `signInAnonymously()` e gravava `authMeta` e `session` diretamente no RTDB, quebrando o limite de confiança da arquitetura `v1.2` (§2.2 de `Pulseira_SOS_Backend_Firebase_Etapa01.md`).
3. **Acionamento manual SOS pelo smartphone (`triggerAppInitiatedSos()` e `PULSEIRA-SMARTPHONE`):**
   - A UI e o coordenador BLE permitiam iniciar emergências reais pelo smartphone, inclusive gerando o identificador artificial `"PULSEIRA-SMARTPHONE"` sem dispositivo físico associado.
4. **Ausência de backend confiável, verificação de contatos e notificações WhatsApp:**
   - Não existiam fila persistente, validação OTP de telefone dos contatos, integração preparada para WhatsApp Cloud API nem endpoint de webhook assinado para atualização dos estados `ALERT_PENDING` → `ALERT_ACCEPTED` → `ALERT_SENT` → `ALERT_DELIVERED` / `FAILED`.

---

## 2. Comparação Técnica das Abordagens

| Critério | Abordagem em `retoques` (`/privateSessions/{token}`) | Arquitetura `v1.2` Adotada (`Firestore` + `/trackingSessions` + Backend Confiável) |
| --- | --- | --- |
| **Controle do token de acesso (SEG05)** | Token em texto claro como chave no RTDB (`/privateSessions/$accessToken`). Qualquer cliente autenticado/observador de URL ou backup tem a chave direta. | CSPRNG de 256 bits no backend; somente `SHA-256(token)` é gravado em `trackingTokens/{tokenHash}` (100% bloqueado para clientes) e `tokenControl/activeTokenId`. |
| **Fronteira de confiança (SEG03 / SEG06)** | App Android (cliente não confiável) cria sessão, define status/expiração, gera token e pode encerrar unilateralmente com `CLOSED`. | Apenas backend confiável via Firebase Admin SDK cria sessões (`emergencySessions` + `trackingSessions`), emite Custom Tokens, verifica contatos (`isVerified`), grava `CLOSED`/`EXPIRED`/`endedAt`/`coordinateRetentionUntil` e revoga tokens. |
| **Idempotência de eventos e posse de pulseira** | Sem verificação no servidor de `devices/{deviceId}.ownerId == uid` ou deduplicação `sosEvents/{eventId} -> emergencyId`. | Backend valida ID Token Firebase, posse da pulseira em `devices/{deviceId}`, unicidade `1:1` de `eventId` e sequência monotônica em `sosEvents/{eventId}`. |
| **Autenticação de contatos no portal** | Leitura anônima no RTDB autorizada pela posse da URL. | Contato troca `#token=...` no endpoint `POST /v1/public/tracking/exchange`, recebe Custom Token (`role: "tracking_contact"`, `emergencyId`, `tokenId`) e lê via `signInWithCustomToken()` somente `serviceStatus`, `publicStatus`, `current` e `samples` (nunca `/meta`). |
| **Esquema `PhoneLocationSample`** | Incluía `deviceId` dentro de `current` e `samples/$seq`, rejeitado pelas regras de `/trackingSessions`. | Estritamente normalizado (`latitude`, `longitude`, `accuracyMeters?`, `capturedAt`, `receivedAt`, `provider?`, `isMock: false`, `origin: "PHONE"`, `sequence`, `sessionEventId`). |
| **Notificações e auditoria** | Ausentes (`alertState` permanecia em `ALERT_PENDING`). | Fila persistente em disco/Admin (`notificationTasks`), verificação por OTP temporário com HMAC, `WhatsAppCloudApiGateway` + webhook HMAC `X-Hub-Signature-256` e resumo por contato sem falhas parciais ocultas. |

**Decisão:** Adotar integralmente a arquitetura `v1.2` documentada em `Docs/Pulseira_SOS_Backend_Firebase_Etapa01.md` e `Docs/Pulseira_SOS_Android_v1.2.md`.

---

## 3. Plano de Migração Sem Exclusão Silenciosa de Dados

Para preservar compatibilidade e evitar perda silenciosa de registros já criados sob `/privateSessions`:

1. **Bloqueio de novas escritas e leituras públicas em `/privateSessions` (`database.rules.json`):**
   - Todo `.write` em `/privateSessions` é definido como `false`.
   - O acesso anônimo/público via `$accessToken` em `/privateSessions` é revogado imediatamente (`.read` restrito exclusivamente ao `ownerId` autenticado dentro da janela de retenção de 96 horas).
   - Registros pré-existentes no RTDB não são apagados automaticamente pelas regras.
2. **Script administrativo auditável (`backend/scripts/migrate-private-sessions.mjs`):**
   - Executa com privilégios de Admin SDK para inventariar nós em `/privateSessions`.
   - Para cada registro legado: gera registro equivalente de auditoria no Firestore (`emergencySessions/{emergencyId}` + `trackingTokens/{sha256(token)}` marcado como `MIGRATED_REVOKED`) e estrutura `/trackingSessions/{emergencyId}/meta` sem apagar dados históricos dentro da janela de 96h.
   - Somente remove coordenadas legadas de `/privateSessions` após `coordinateRetentionUntil <= now` e registro de auditoria explícito (`--apply-purge`).

---

## 4. Compatibilidade com Firebase Spark e Hospedagem Externa

- **Plano Firebase Spark mantido:**
  - Não são utilizadas **Cloud Functions for Firebase** nem extensões pagas do Google Cloud; portanto, o projeto não exige migração para o plano **Blaze**.
  - Auth, Firestore, Realtime Database e Firebase Hosting permanecem integralmente dentro da camada gratuita do plano **Spark**.
- **Hospedagem do serviço externo confiável (`backend/`):**
  - O serviço Node.js (`>= 20`, validado em `v24.13.1`) utiliza apenas APIs nativas (`node:http`, `node:crypto`, `node:sqlite`) e `firebase-admin`.
  - **Alternativas sem custo imediato (tier gratuito / acadêmico):**
    1. **VM institucional/acadêmica ou servidor próprio com HTTPS reverso (Caddy/Nginx):** custo adicional R$ 0, recomendado para testes contínuos de webhook WhatsApp e fila persistente sem *cold start*.
    2. **PaaS com free tier (ex.: Render / Koyeb / Fly trial gratuito):** viável para validação pontual, sujeito a hibernação (*cold start*) que pode atrasar entregas ou exigir ping/reconciliação na retomada (`recoverAfterRestart()`).
  - **Alternativa paga sob demanda (NÃO contratada/assumida automaticamente):**
    - VPS dedicada ou Cloud Run / App Hosting com instância mínima ativa tem custo estimado de ~US$ 5–7/mês (ou cobrança por requisição + Cloud Build no Blaze). Qualquer contratação fica condicionada à aprovação explícita da equipe.
- **Custos externos do WhatsApp Cloud API:**
  - Números de teste em modo sandbox da Meta permitem validação gratuita limitada; envios em produção com templates aprovados seguem a tabela de tarifação por conversa/mensagem da Meta Business Platform. Enquanto as credenciais não forem configuradas, `ALERT_GATEWAY_MODE=disabled` garante que nenhuma mensagem seja falsamente reportada como enviada.

---

## 5. Configuração Necessária da WhatsApp Cloud API

1. **Conta Meta Business + App WhatsApp:**
   - Criar app no Meta for Developers com produto **WhatsApp**, obter `Phone Number ID`, **System User Access Token** (`WHATSAPP_ACCESS_TOKEN`) e **App Secret** (`WHATSAPP_APP_SECRET`).
2. **Templates aprovados (`pt_BR`):**
   - `WHATSAPP_SOS_TEMPLATE_NAME=pulseira_sos_alerta` com 3 variáveis de corpo (`{{1}}` identificação amigável quando consentida, `{{2}}` data/hora, `{{3}}` link privado `https://.../#token=...`, **sem** coordenadas geográficas).
   - `WHATSAPP_VERIFY_TEMPLATE_NAME=pulseira_sos_codigo` com 1 variável (`{{1}}` código OTP de 6 dígitos para verificação de telefone).
3. **Webhook assinado (`X-Hub-Signature-256`):**
   - Configurar callback HTTPS no Meta Developer Portal para `<BACKEND_URL>/v1/webhooks/whatsapp`, inscrito no campo `messages`, usando `WHATSAPP_WEBHOOK_VERIFY_TOKEN` para desafio `GET` e `WHATSAPP_APP_SECRET` para verificação HMAC SHA-256 nos eventos `POST`.
4. **Habilitação explícita:** definir `ALERT_GATEWAY_MODE=whatsapp` e `WHATSAPP_ENABLED=true` apenas nas variáveis de ambiente do servidor (ver modelo em `backend/.env.example`). Sem essas chaves, o backend inicia em `DisabledAlertGateway` e retorna falha explícita `PROVIDER_NOT_CONFIGURED`.

---

## 6. Instruções de Implantação e Operação

1. **Firebase (plano Spark):**
   - Publicar regras e portal estático com:
     ```bash
     firebase deploy --only firestore:rules,database,hosting
     ```
2. **Migração de registros legados (quando aplicável):**
   - Inventariar registros antigos em `/privateSessions` em modo *dry-run* antes de aplicar:
     ```bash
     node backend/scripts/migrate-private-sessions.mjs --dry-run
     node backend/scripts/migrate-private-sessions.mjs --apply
     ```
3. **Serviço externo confiável (`backend/`):**
   - Instalar dependências com `npm ci --omit=dev`, configurar `.env` fora do Git com chave JSON do Firebase Admin SDK (`FIREBASE_SERVICE_ACCOUNT_PATH` ou `GOOGLE_APPLICATION_CREDENTIALS`), `OTP_PEPPER` aleatório (`>= 32` bytes), `NODE_ENV=production` e credenciais WhatsApp quando aprovadas.
   - Subir atrás de proxy reverso HTTPS: `node backend/src/server.mjs`.
4. **Portal Web (`public/firebase-config.js`) e App Android (`android/local.properties`):**
   - Definir `window.PULSEIRA_BACKEND_BASE_URL = "https://..."` em `public/firebase-config.js`.
   - Definir `pulseiraSos.backendBaseUrl=https://...` em `android/local.properties` e incluir `google-services.json` real em `android/app/` (nunca versionado).

