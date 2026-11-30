# Guia de Testes do Aplicativo Android — Pulseira SOS (Sem Terminal)

Este guia foi escrito para que você consiga abrir, instalar e testar o aplicativo **Pulseira SOS** diretamente pelo **Android Studio**, usando um emulador ou um celular Android físico, **sem precisar editar arquivos Gradle nem rodar comandos no terminal**.

> **O que esperar nesta etapa (Etapa 04):**
> - Não existe pulseira Arduino conectada nem envio real de mensagens WhatsApp nesta fase.
> - Você testará todo o fluxo usando o **Simulador BLE (`DEMO / MOCK`)**, as permissões reais do Android, as notificações e a localização do smartphone.
> - Na parte superior do aplicativo na variante `demo`, aparecerá sempre um aviso claro informando que o modo **`DEMO / MOCK`** está ativo e que nenhum alerta real é enviado.

---

## 1. Como abrir o projeto no Android Studio

1. Abra o **Android Studio**.
2. Na tela inicial, clique em **Open** (ou no menu superior **File → Open...**).
3. **Atenção — escolha a subpasta correta:** navegue até a pasta do repositório e selecione a pasta **`android`** dentro dela:
   - Exemplo: `C:\Users\Jessica\Documents\Projetos\pulseira-sos\android`
   - **Não** abra a pasta raiz `pulseira-sos`, pois o projeto Android Gradle fica dentro de `android\`.
4. Clique em **OK** e aguarde a barra inferior concluir o carregamento (**Gradle sync**).
5. Confira se o Java do Gradle está configurado para **JDK 21** (caso apareça erro de versão Java):
   - Abra **File → Settings...** (Windows) ou **Android Studio → Settings...** (Mac).
   - Vá em **Build, Execution, Deployment → Build Tools → Gradle**.
   - Em **Gradle JDK**, selecione uma opção **21** (por exemplo `jbr-21` ou `jdk-21`).
   - Clique em **OK** e clique no ícone de elefante com seta (**Sync Project with Gradle Files**) no topo direito.

---

## 2. Como selecionar a variante `demo`

1. No menu inferior esquerdo do Android Studio, clique na aba **Build Variants** (ou acesse via menu **Build → Select Build Variant...**).
2. Na linha do módulo **`:app`**, clique na coluna **Active Build Variant**.
3. Altere de `debug` para **`demo`**.
4. Aguarde alguns segundos até o Android Studio terminar de sincronizar a variante selecionada.

> **Diferença prática para seus testes:**
> - **`demo`**: ativa o **Simulador BLE (`DEMO / MOCK`)** e permite testar o acionamento simulado da pulseira e amostras simuladas de localização sem exigir hardware físico ou backend remoto.
> - **`debug`**: mantém apenas o adaptador BLE físico (em estado `UNCONFIGURED` enquanto não houver módulo BLE definido) e permite testar a localização real do emulador/aparelho quando você acionar o simulador BLE disponível em desenvolvimento.

---

## 3. Como criar e rodar em um Emulador Android

1. No menu direito ou barra superior do Android Studio, abra o **Device Manager** (ícone de celular com o logo Android).
2. Clique em **Create Virtual Device** (`+`).
3. Em **Phone**, escolha **Pixel 7** (ou outro aparelho com o ícone da Play Store para testes com Google Play services) e clique em **Next**.
4. Em **System Image**, escolha **Android 14 (API 34)** ou **Android 15 (API 35)** — se houver uma seta de download ao lado do nome, clique nela e aguarde o download concluir — depois clique em **Next**.
5. Em **Finish**, o emulador aparecerá na lista do **Device Manager**.
6. Na barra superior do Android Studio:
   - Confirme que **`app`** está selecionado no seletor de execução;
   - Selecione o emulador recém-criado ao lado;
   - Clique no botão verde **▶ Run 'app'**.
7. Aguarde o emulador ligar e o aplicativo **Pulseira SOS** abrir automaticamente na tela.

---

## 4. Como instalar e testar em um Telefone Android Físico

1. No celular Android:
   - Abra **Configurações → Sobre o telefone**.
   - Toque **7 vezes** seguidas em **Número da versão** (ou *Número de compilação*) até ver *"Agora você é um desenvolvedor"*.
   - Volte para **Configurações → Sistema → Opções do desenvolvedor** (em alguns aparelhos fica diretamente em *Configurações → Opções do desenvolvedor*).
   - Ative **Depuração USB**.
2. Conecte o celular ao computador com um cabo USB de dados.
3. No celular, quando aparecer a janela **"Permitir depuração USB?"**, marque *Sempre permitir neste computador* e toque em **Permitir**.
4. No Android Studio, selecione o nome do seu celular no seletor de dispositivos no topo e clique em **▶ Run 'app'**.

---

## 5. Roteiro de Teste — Simulação BLE (`DEMO / MOCK`)

Com o aplicativo aberto na variante **`demo`**:

1. Na tela inicial (**Onboarding**), clique em **Ir para o Painel Principal** (ou conceda as permissões primeiro seguindo a Seção 7).
2. Na barra inferior, toque na aba **Contatos** e cadastre um contato de segurança de teste (ex.: Nome `Contato Teste`, Telefone `+5511999990001`, marcando os dois checkboxes) e clique em **Salvar contato local**.
3. Na barra inferior, toque na aba **Pulseira**:
   - Verifique que o cartão **Estado do Transporte BLE** exibe o selo **`DEMO / MOCK`**.
   - Clique em **Criar Demo (MOCK)** para cadastrar a pulseira lógica `DEMO-WRIST-001` (repare que o campo `bluetoothAddress` permanece vazio/`Não configurado`).
   - Clique no botão **Conectar**.
   - Confirme que a **Fase GATT** muda para **`READY`** e a **Conexão** passa para **`CONNECTED`**.
4. Ainda no cartão **Simulador BLE (DEMO / MOCK)** na aba **Pulseira**:
   - **Teste 1 (`Emitir SOS válido`):** toque em **Emitir SOS válido**. Em seguida confira no quadro **Diagnóstico Sanitizado BLE** os registros `EVENT_PERSISTED` seguido de `ACK_CONFIRMED`, e confira que **ACKs enviados** aumentou para `1`.
   - **Teste 2 (`Repetir duplicado`):** toque em **Repetir duplicado**. Confira no diagnóstico o registro `DUPLICATE_ACK_SENT` e na aba **Histórico** que **apenas 1 sessão** foi criada (idempotência).
   - **Teste 3 (`DEVICE_STATUS`):** toque em **DEVICE_STATUS** e confira `DEVICE_STATUS_UPDATED` no diagnóstico e atualização de firmware na pulseira cadastrada.
   - **Teste 4 (Rejeição segura de falhas):** toque em **Payload inválido**, **Versão v99**, **Disp. intruso** e **Seq. regressiva** (após encerrar a sessão ativa na aba SOS). Confirme que nenhum deles cria sessão nem incrementa os ACKs.
   - **Teste 5 (`Falhar próximo envio de ACK`):** ative a chave **Falhar próximo envio de ACK**, encerre eventual sessão aberta e toque em **Emitir SOS válido**. Confira que o diagnóstico registra `ACK_WRITE_FAILED`, mas o evento continuou salvo na aba **Histórico** e entrou na **Fila Outbox** (`SEND_BLE_ACK`).
   - **Teste 6 (`Queda de link`):** toque em **Queda de link** e veja a **Fase GATT** mudar para **`ERROR`** e a pulseira mudar para **`DISCONNECTED`**.

---

## 6. Roteiro de Teste — Simulação de Localização do Smartphone

> **Importante:** O app **só** coleta localização quando existe uma sessão SOS ativa. Antes de iniciar um SOS, nenhuma localização é exibida ou solicitada.

### Opção A — Usando os botões `DEMO / MOCK` dentro do app (mais rápida)
1. Na aba **SOS** (ícone de alerta na barra inferior), se não houver emergência ativa, toque em **Acionar SOS via Simulador BLE (DEMO / MOCK)**.
2. Observe o cartão **Estado da Sessão SOS** em andamento (`WAITING_LOCATION` ou `RETRY_PENDING`).
3. Toque em **Emitir posição simulada do Smartphone (DEMO / MOCK)**.
4. Confira no cartão **Localização do Smartphone Associado**:
   - O selo mostra explicitamente **`DEMO / MOCK (SIMULADA)`** (nunca apresentada como posição real).
   - A origem informa **`SMARTPHONE ANDROID (PHONE — pode divergir da pulseira)`**.
   - Aparecem a precisão (`± 9,5 m`), os horários de captura e recebimento e a contagem de amostras aceitas.
5. Para finalizar, toque no botão vermelho **Encerrar sessão SOS e parar localização** e confirme no diálogo.
6. Confira que a captura volta imediatamente para **`INACTIVE`** e na aba **Histórico** o campo **Link público** mostra **`Revogado / Inativo`** e aparece a validade **Retenção coordenadas até** (`endedAt + 96h`).

### Opção B — Simulando GPS no Emulador (variante `debug`)
1. Se quiser testar o **provedor real do Android** (`FusedLocationProviderClient` / `LocationManager`) sem marcação `isMock`:
   - Altere a variante para **`debug`** no Android Studio e rode no emulador.
   - No **Onboarding**, autorize Bluetooth, Notificações e Localização.
   - Na aba **SOS**, toque em **Acionar SOS via Simulador BLE (DEMO / MOCK)** (disponível em builds de desenvolvimento).
   - Na barra lateral flutuante do Emulador, clique nos três pontinhos **`...`** (**Extended Controls**) → **Location**, selecione um ponto no mapa de exemplo e clique em **Set Location** (ou reproduza uma rota).
   - Observe que, na sessão operacional, coordenadas simuladas injetadas como *mock* pelo sistema seriam rejeitadas, enquanto coordenadas fornecidas como provedor do emulador são validadas com o selo **`POSIÇÃO REAL VÁLIDA`** (exibindo `Amostras aceitas / fila offline` gravadas na outbox local).

---

## 7. Roteiro de Teste — Permissões e Notificações

1. Ao abrir o aplicativo pela primeira vez na tela **Onboarding**:
   - Toque em **Conceder Bluetooth e Notificações** e aceite as permissões na janela do Android.
   - Leia a explicação da **Etapa 2 — Permissão de Localização para Emergências SOS** e toque em **Autorizar permissão para uso futuro em SOS**, escolhendo **"Durante o uso do app"** e **"Precisa"**.
2. **Testando falta de permissão durante SOS:**
   - Acesse os ajustes do Android (**Configurações → Apps → Pulseira SOS → Permissões → Localização**) e selecione **Não permitir**.
   - Volte ao aplicativo e acione um SOS simulado (ou abra a aba **SOS** e clique em **Atualizar estado de permissões e provedor**).
   - **Resultado esperado:** o aplicativo **não trava**, mantém a sessão SOS ativa em **`MODO DEGRADADO — Sem localização válida atual`** e informa permissão negada/pendente sem impedir o registro do evento no Room.
3. **Testando GPS desligado durante SOS:**
   - Com a permissão concedida, baixe a barra de notificações do Android e desligue o botão **Local / GPS** do telefone.
   - Acione um SOS na aba **SOS**: o app deve permanecer com a emergência registrada, sinalizar **`PROVIDER_DISABLED`** (`MODO DEGRADADO`) e não mostrar notificação enganosa dizendo que está compartilhando coordenadas.

---

## 8. Roteiro de Teste — Tela Bloqueada e Segundo Plano

1. **Cenário 1 — SOS iniciado com o app aberto e depois tela bloqueada:**
   - Com as permissões de Notificação e Localização concedidas e o GPS do aparelho ligado, inicie uma sessão SOS ativa na aba **SOS**.
   - Na aba **SOS**, observe a notificação persistente na barra superior (**Emergência SOS Ativa**).
   - Bloqueie a tela do emulador ou celular (botão **Power**).
   - Olhe a notificação na tela de bloqueio: verifique que ela tem visibilidade privada e **nunca exibe latitude, longitude ou número de telefone**.
   - Desbloqueie a tela, entre na aba **SOS** e encerre a sessão: confirme que a notificação persistente desaparece imediatamente.
2. **Cenário 2 — Evento recebido com o aplicativo minimizado (segundo plano):**
   - Minimize o aplicativo tocando no botão **Home** do Android (sem usar *Forçar parada*).
   - Enquanto não houver aprovação da estratégia definitiva de localização em segundo plano (`ACCESS_BACKGROUND_LOCATION` vs. alternativa documentada), caso o Android 12–15 bloqueie o início automático do serviço `location` vindo de segundo plano, o aplicativo:
     - preserva a sessão SOS ativa em estado **`DEGRADED`**;
     - exibe uma notificação privada de alta prioridade informando **"Emergência SOS ativa — localização indisponível / Abra o aplicativo para iniciar ou retomar a localização do smartphone"**;
     - ao tocar na notificação e trazer o app de volta ao primeiro plano, retoma automaticamente a validação e a captura da posição do smartphone.

---

## 9. Como gerar os APKs `debug` e `demo` pelo Android Studio

Sem usar nenhum comando de terminal:

1. Selecione a variante desejada em **Build Variants** (`debug` ou `demo`).
2. No menu superior do Android Studio, clique em **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
3. Aguarde a conclusão na barra inferior. Quando aparecer o balão no canto inferior direito (**APK(s) generated successfully**), clique em **locate**.
4. Os arquivos estarão em:
   - **Variante `debug`:** `android\app\build\outputs\apk\debug\app-debug.apk`
   - **Variante `demo`:** `android\app\build\outputs\apk\demo\app-demo.apk`

---

## 10. Como coletar Logs (Logcat) e Capturas de Tela em caso de falha

### Captura de Tela
- **No Emulador:** na barra lateral do emulador, clique no ícone de **câmera fotográfica** (*Take Screenshot*).
- **No Celular:** use a combinação padrão de captura de tela do aparelho (normalmente **Power + Volume Menos**).

### Coleta de Logs (Logcat) no Android Studio
1. No menu inferior do Android Studio, clique na aba **Logcat** (ou menu **View → Tool Windows → Logcat**).
2. No campo de seleção de dispositivo no topo do Logcat, escolha o emulador ou celular onde você testou.
3. No campo de filtro, digite **`package:mine`** para exibir apenas mensagens do Pulseira SOS.
4. Se houver algum travamento ou erro vermelho, clique com o botão direito na área dos logs → **Select All** → **Copy** e salve em um arquivo `.txt`.
5. **Privacidade:** por exigência arquitetural do projeto, latitude, longitude, tokens e telefones completos **não** são gravados no Logcat.
