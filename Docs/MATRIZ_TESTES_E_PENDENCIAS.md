# Matriz de Testes Executados e Pendências — Pulseira SOS

Este documento registra exclusivamente o que foi validado por execução automatizada sem runtime versus o que permanece **Pendente** para validação final em ambiente real (Console Firebase `pulseira-sos`, credenciais externas, emuladores/dispositivos físicos e hardware).

---

## 1. Verificações Automatizadas Executadas e Aprovadas (Sem Runtime)

| Camada | Comando Executado | Escopo Coberto | Resultado Observado |
|---|---|---|---|
| **Backend & Portal (Node.js)** | `npm run test:backend` | 6 suítes (`emergency-and-notifications`, `portal-session-client`, `security-and-integration`, `tarefa10-email-and-e2e`, `email-webhooks-and-queue-recovery`, `firebase-admin-storage`): transações reais `firestore.runTransaction()` com leituras antes de escritas, RTDB adiado pós-commit com retry otimista e `ref.transaction()`, validação fail-fast de `createFirebaseAdminRuntime`, índice composto `sosEvents (deviceId, deviceSequence)`, criação de sessão idempotente, OTP WhatsApp/e-mail + reset de `isVerified`, Resend (`Idempotency-Key` 24h) / Brevo (`headers.idempotencyKey` UUID determinístico 30m e `duplicate_parameter`), webhooks reais Resend/Svix e Brevo, recuperação segura da fila (`OUTCOME_UNCERTAIN`), fallback `/v1/emergencies/:id/location`, snapshot público sem PII, rate limit `429`, retenção 24h e helpers do portal | **27/27 aprovados** (`fail 0`, `skipped 0`) |
| **Sintaxe JS/ESM & JSON** | `node --check` + `ConvertFrom-Json` | `backend/src/storage/firebaseAdminStorage.mjs`, `backend/src/server.mjs`, `public/firebase-config.js`, `public/app.js`, `tests/backend/firebase-admin-storage.test.mjs`, `tests/rules/firestore.rules.test.mjs`, `tests/rules/database.rules.test.mjs`, `firebase.json`, `.firebaserc`, `firestore.indexes.json`, `database.rules.json`, `package.json` | **Código 0** (`ALL_STATIC_AND_JSON_OK`) |
| **Android — Debug JUnit** | `.\gradlew.bat testDebugUnitTest` (JDK 21) | 18 arquivos: `OwnerAuthRepository` / `SettingsViewModel` (isolamento Demo, estado não configurado, login/criação/logout não anônimo), máquina de estados SOS, framing/transporte Bluetooth Clássico SPP, localização e recuperação de sessão, Room migrations (`v1→v2→v3→v4`), retenção/expurgo exato de 24h em SQLite real, validação de e-mail, ViewModels, formatadores e segurança T09 | **123/123 aprovados** (`failed=0`, `skipped=0`) |
| **Android — Demo JUnit** | `.\gradlew.bat testDemoUnitTest` (JDK 21) | Mesmas 18 suítes compiladas e executadas para a variante `demo` (com tasks `DemoGoogleServices` desabilitadas automaticamente quando `google-services.json` existe) | **123/123 aprovados** (`failed=0`, `skipped=0`) |
| **Compilação & Lint Release Android** | `.\gradlew.bat compileReleaseKotlin lintVitalRelease` (JDK 21) | Compilação KSP/Kotlin Release e análise `lintVitalRelease` sem avisos de depreciação ou erros | **BUILD SUCCESSFUL** |

---

## 2. Itens Pendentes (Ação Manual no Console Firebase `pulseira-sos` / Hardware / Runtime)

> Conforme diretriz estrita de **proibição de execuções em runtime**, os itens abaixo não foram executados automaticamente e ficam pendentes para o responsável pelo ambiente:

1. **Provisionamento no Console Firebase (`pulseira-sos`):**
   - Ativar **Authentication** (E-mail/Senha obrigatório; Google opcional com SHA-1/SHA-256; **sem** login anônimo).
   - Criar/confirmar **Cloud Firestore** `(default)` e **Realtime Database** (copiando a `databaseURL` exata do Console).
   - Registrar apps Android (`br.edu.pulseirasos.android.dev` e `br.edu.pulseirasos.android.dev.debug`) e baixar `android/app/google-services.json` local (fora do Git).
   - Registrar Web App no Firebase Hosting (`pulseira-sos.web.app`) e configurar `window.PULSEIRA_BACKEND_BASE_URL` em `public/firebase-config.js` antes do deploy.
   - Gerar chave JSON da conta de serviço (Admin SDK) fora do Git e preencher `backend/.env` / `android/local.properties`.
2. **Deploy de Regras, Índices e Hosting:** executar `npx -y firebase-tools@latest deploy --only firestore:rules,firestore:indexes,database,hosting --project pulseira-sos` (**Pendente**).
3. **Testes das regras Firebase no Emulator Suite (`npm run test:rules`):** arquivos [`tests/rules/firestore.rules.test.mjs`](../tests/rules/firestore.rules.test.mjs) (incluindo bloqueio de `sign_in_provider == 'custom'`) e [`tests/rules/database.rules.test.mjs`](../tests/rules/database.rules.test.mjs) atualizados, aguardando execução local com Firebase Emulators (**Pendente**).
4. **Credenciais de e-mail e testes ao vivo (Resend / Brevo):** configurar `EMAIL_API_KEY`, `EMAIL_FROM_ADDRESS`, `RESEND_WEBHOOK_SECRET` (`whsec_...`) ou autenticação de webhook Brevo e validar entrega + retorno de webhook ao vivo (**Pendente**).
5. **Geração final do APK Release assinado (`app-release.apk`):** fornecer keystore `.jks` válida em `android/keystore.properties` (ou `PULSEIRA_SOS_KEYSTORE_*`) + `android/app/google-services.json` + `android/local.properties` e executar `.\gradlew.bat assembleRelease` (**Pendente**).
6. **Hardware físico e firmware (Arduino Uno R3 + HC-06):** pareamento Bluetooth Clássico SPP real em smartphone Android, disparo pelo botão físico da pulseira, captura de GPS ao vivo em campo e acompanhamento em navegador real no Portal Web (**Pendente**).
