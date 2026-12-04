# Matriz de Testes Executados e Pendências — Pulseira SOS (Tarefa 10)

Este documento registra exclusivamente o que foi validado por execução automatizada sem runtime versus o que permanece **Pendente** para validação final em ambiente real (credenciais externas, emuladores/dispositivos físicos e hardware).

---

## 1. Verificações Automatizadas Executadas e Aprovadas (Sem Runtime)

| Camada | Comando Executado | Escopo Coberto | Resultado Observado |
|---|---|---|---|
| **Backend & Portal (Node.js)** | `npm run test:backend` | 5 suítes (`emergency-and-notifications`, `portal-session-client`, `security-and-integration`, `tarefa10-email-and-e2e`, `email-webhooks-and-queue-recovery`): criação de sessão idempotente, OTP WhatsApp/e-mail + reset de `isVerified`, Resend (`Idempotency-Key` 24h) / Brevo (`headers.idempotencyKey` UUID determinístico 30m e `duplicate_parameter`), webhooks reais Resend/Svix (`svix-id`/`svix-timestamp`/`svix-signature`, rotação e deduplicação) e Brevo (`Bearer`/`Basic`/header customizado), rejeição de `X-Email-Signature-256` não nativo, recuperação segura da fila (`OUTCOME_UNCERTAIN` para `IN_PROGRESS` sem ID em provedores não idempotentes ou fora do TTL), fallback `/v1/emergencies/:id/location`, snapshot público sem PII, rate limit `429`, retenção 24h e helpers do portal (`PENDING`/`CURRENT`/`STALE`, sanitização) | **24/24 aprovados** (`fail 0`, `skipped 0`) |
| **Sintaxe JS/ESM** | `node --check` nos módulos `.mjs` alterados/criados e portal `.js` | Validação sintática estática de portal, config, gateways, webhook de e-mail, fila e suítes | **Código 0** |
| **Android — Debug JUnit** | `.\gradlew.bat testDebugUnitTest` (JDK 21) | 17 arquivos: máquina de estados SOS, framing/transporte Bluetooth Clássico SPP, localização e recuperação de sessão, Room migrations (`v1→v2→v3→v4`), retenção/expurgo exato de 24h em SQLite real, validação de e-mail, ViewModels, formatadores (`ALERT_FAILED`, duração) e segurança T09 | **120/120 aprovados** (`failures=0`, `errors=0`, `skipped=0`) |
| **Android — Demo JUnit** | `.\gradlew.bat testDemoUnitTest` (JDK 21) | Mesmas 17 suítes compiladas e executadas para a variante `demo` | **120/120 aprovados** (`failures=0`, `errors=0`, `skipped=0`) |
| **Builds & Lint Android** | `.\gradlew.bat assembleDebug assembleDemo compileReleaseKotlin lintVitalRelease` (JDK 21) | Compilação KSP/Room schema (`4.json` gerado), Kotlin Debug/Demo/Release, `lintVitalRelease` e APKs `app-debug.apk` / `app-demo.apk` | **BUILD SUCCESSFUL** |
| **Guarda de Assinatura Release** | `.\gradlew.bat assembleRelease` (JDK 21) | Compilação Release (`compileReleaseKotlin`, `dexBuilderRelease`, `mergeDexRelease`) e validação de `verifyReleaseSigningConfig` | Bloqueado com segurança por `verifyReleaseSigningConfig` pois o arquivo `.jks` configurado no ambiente local não existe no caminho informado (impede APK Release sem assinatura) |
| **JSON das Regras RTDB** | Validação JSON de `database.rules.json` | Sintaxe JSON válida após atualização para retenção de 24h (`86400000 ms`) | **Válido** |

---

## 2. Itens Pendentes (Validação Externa / Hardware / Runtime)

> Conforme diretriz estrita da Tarefa 10 (**proibição absoluta de execuções em runtime**), os itens abaixo não foram executados nesta entrega e ficam pendentes para o checklist final em campo:

1. **Testes das regras Firebase no Emulator Suite (`npm run test:rules`):** arquivos [`tests/rules/firestore.rules.test.mjs`](../tests/rules/firestore.rules.test.mjs) e [`tests/rules/database.rules.test.mjs`](../tests/rules/database.rules.test.mjs) foram atualizados (contatos por e-mail, `auditEvents` e retenção de 24h), mas exigem Java/Firebase Emulators ativos para execução em runtime (**Pendente**).
2. **Provisionamento de credenciais de e-mail e testes ao vivo (Resend / Brevo):** configurar `EMAIL_API_KEY`, `EMAIL_FROM_ADDRESS`, `RESEND_WEBHOOK_SECRET` (`whsec_...`) ou credenciais de webhook Brevo (`Bearer`/`Basic`/header customizado + eventual whitelist de IP no proxy) e validar entrega real + retorno do webhook ao vivo (**Pendente**).
3. **Provisionamento e deploy Firebase:** configurar projeto real Firebase, `firebaseServiceAccountPath`, publicar `firestore.rules`, `database.rules.json` e Firebase Hosting (`public/`) (**Pendente**).
4. **Geração final do APK Release assinado (`app-release.apk`):** fornecer keystore `.jks` válida em `android/keystore.properties` (escapando barras como `/` ou `\\` no Windows) ou variáveis `PULSEIRA_SOS_KEYSTORE_*` e reexecutar `.\gradlew.bat assembleRelease` (**Pendente**).
5. **Hardware físico e firmware (Arduino Uno R3 + HC-06):** pareamento Bluetooth Clássico SPP real em smartphone Android (ex.: Samsung Galaxy S23), disparo pelo botão físico da pulseira, captura de GPS ao vivo em campo e acompanhamento em navegador real no Portal Web (**Pendente**).
