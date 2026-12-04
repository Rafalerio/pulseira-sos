# Pulseira SOS

Sistema de assistência e alerta de emergência composto por **aplicativo Android** (Kotlin / Jetpack Compose), **backend confiável** (Node.js ESM), **regras Firebase** (Cloud Firestore + Realtime Database) e **portal web privado** (Leaflet + OpenStreetMap) para acompanhamento em tempo real durante uma sessão SOS ativa.

> **Decisão central de produto:** somente a **pulseira física associada** (comunicação serial via **Bluetooth Clássico SPP / RFCOMM** — perfil alvo Arduino Uno R3 + módulo HC-06) inicia uma emergência SOS real. O aplicativo Android em Debug/Release não possui botão de acionamento manual pelo celular.

---

## Visão Geral do Fluxo Ponta a Ponta

1. **Acionamento na pulseira física:** a pulseira envia o evento serial `SOS_EVENT` delimitado por quebra de linha (`\n`) pelo canal **Bluetooth Classic SPP / RFCOMM** (módulo alvo Arduino Uno R3 + HC-06). *Nota arquitetural:* parte dos pacotes/classes internos no Android preserva nomenclatura histórica `ble`/`Ble` (`core/ble`, `BleSosCoordinator`, `BleTransport`, `SEND_BLE_ACK`), mas o transporte físico instanciado em produção é exclusivamente Bluetooth Classic SPP (`AndroidClassicSppTransport`), não BLE GATT.
2. **Recepção e persistência local no smartphone:** o aplicativo Android valida e persiste o evento idempotente em **Room (`v4`)**, transiciona a `SosStateMachine` e inicia a captura de localização do **próprio smartphone** exclusivamente enquanto a sessão estiver ativa.
3. **Criação da sessão no backend confiável (`POST /v1/emergencies`):** o servidor valida a autenticação Firebase do proprietário (rejeitando sessões anônimas e Custom Tokens), associa o dispositivo, gera um **token privado CSPRNG de 256 bits** (armazenando apenas seu **hash SHA-256** no Firestore) e cria o nó temporário `/trackingSessions/{emergencyId}` no Realtime Database.
4. **Notificações automáticas por e-mail:** o serviço de fila persistente dispara e-mails automáticos (via **Resend** ou **Brevo**) para contatos elegíveis (`notificationOptIn = true` e `isVerified = true` via OTP de 6 dígitos), contendo horário e o link privado `#token=...` — **nunca** coordenadas geográficas no corpo da mensagem. Webhooks autenticados pelos mecanismos reais de cada provedor (Resend via cabeçalhos **Svix** `svix-id`/`svix-timestamp`/`svix-signature`; Brevo via **Bearer Token**, **Basic Auth** ou **cabeçalho customizado**) atualizam os estados reais (`ALERT_PENDING` → `ALERT_ACCEPTED` → `ALERT_SENT` → `ALERT_DELIVERED` / `ALERT_FAILED`), enquanto quedas sem ID confirmado entram em estado seguro `OUTCOME_UNCERTAIN` para evitar reenvio cego.
5. **Acompanhamento em tempo real no Portal Web:** ao abrir `#token=...`, o portal valida o acesso sem vazar dados no histórico (`window.history.replaceState`), troca o token por **Custom Auth Token** em `/v1/public/tracking/exchange` para assinar `/trackingSessions/{emergencyId}` no RTDB — ou utiliza automaticamente o polling fallback em `/v1/public/tracking/snapshot` caso a configuração cliente Firebase não esteja presente — exibindo indicador explícito de atualização (`PENDING`, `CURRENT` ou `STALE > 120 s`) e sem expor identificadores internos ou PII.
6. **Encerramento, revogação imediata e retenção de 24 horas:** ao encerrar (`POST /v1/emergencies/{id}/close`) ou expirar a sessão, o link privado é **revogado imediatamente**, a captura GPS é interrompida e as coordenadas mantêm **retenção fixa de 24 horas (`86.400.000 ms`)** após `endedAt` antes do expurgo automático.

---

## Estrutura do Repositório

- [`android/`](android/) — Aplicativo Android (`br.edu.pulseirasos.android.dev`, variantes `debug`, `demo` e `release`), Room v4 com migrations `1→2→3→4`, Bluetooth Clássico SPP, máquina de estados SOS, coordenadas em foreground service e configuração de assinatura Release.
- [`backend/`](backend/) — Servidor HTTP Node.js sem frameworks pesados, SQLite em disco/Admin SDK, fila persistente com retentativa exponencial, gateways de e-mail (**Resend** / **Brevo** / `DisabledAlertGateway` / `MockAlertGateway`), webhook HMAC (`/v1/webhooks/email`), rate limiting e trilha de auditoria (`auditEvents`).
- [`public/`](public/) — Portal Web privado em HTML/CSS/ESM puro + Leaflet + OpenStreetMap (`index.html`, `app.js`, `portal-session-client.js`, `firebase-config.js`), com modo Demo explícito e isolado (`#demo=1`).
- [`tests/`](tests/) — Testes automatizados Node.js (contratos de segurança, e-mail E2E, portal client e webhooks) e testes de regras Firebase (`tests/rules/`).
- [`firestore.rules`](firestore.rules) & [`database.rules.json`](database.rules.json) — Regras de segurança fail-closed para Cloud Firestore e Firebase Realtime Database.
- [`Docs/`](Docs/) — Documentação técnica final, guia de configuração, contratos e matriz de testes/pendências.

---

## Documentação Canônica (Vigente)

- [**Documentação Técnica Completa**](Docs/DOCUMENTACAO_TECNICA.md)
- [**Guia de Instalação e Configuração**](Docs/GUIA_INSTALACAO_E_CONFIGURACAO.md)
- [**Arquitetura e Contratos de Integração**](Docs/ARQUITETURA_E_CONTRATOS.md)
- [**Matriz de Testes e Pendências**](Docs/MATRIZ_TESTES_E_PENDENCIAS.md)
- [**ADR Bluetooth Clássico SPP**](Docs/ADR_BLUETOOTH_CLASSIC_SPP.md) · [**Framing Serial SPP**](Docs/SERIAL_FRAMING_SPP.md) · [**Assinatura Release Android**](Docs/RELEASE_SIGNING_AND_ENV_GUIDE.md)

---

## Verificações Automatizadas Locais

> Todos os comandos abaixo executam exclusivamente verificações automatizadas offline/unitárias, sem iniciar servidores reais, emuladores, dispositivos físicos ou envios externos.

- **Backend e Portal Web (Node.js 22+):**
  ```powershell
  npm run test:backend
  ```
- **Aplicativo Android (JDK 21 requerido):**
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
  Set-Location android
  .\gradlew.bat testDebugUnitTest testDemoUnitTest lintVitalRelease --console=plain
  ```
