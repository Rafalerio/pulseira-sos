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

> **Regra inegociável:** O aplicativo **nunca** consulta, captura, persiste ou transmite localização antes de um evento SOS válido recebido e aceito com sessão SOS iniciada (nem na abertura do app, nem ao conceder permissões, nem durante `DEVICE_STATUS`, nem no monitoramento BLE). A localização para imediatamente ao encerrar ou expirar a sessão.

### Opção A — Usando os botões `DEMO / MOCK` dentro do app (variante `demo`)
1. Na aba **SOS** (ícone de alerta na barra inferior), se não houver emergência ativa, toque em **Acionar SOS via Simulador BLE (DEMO / MOCK)**.
2. Observe o cartão **Estado da Sessão SOS** em andamento (`WAITING_LOCATION` ou `RETRY_PENDING`) e o campo **Notificação SOS** mostrando **`DEMO / MOCK (notificação local visível na barra)`**.
3. Toque em **Emitir posição simulada do Smartphone (DEMO / MOCK)**.
4. Confira no cartão **Localização do Smartphone Associado**:
   - O selo mostra explicitamente **`DEMO / MOCK (SIMULADA)`** (nunca apresentada como posição real).
   - A origem informa **`SMARTPHONE ANDROID (PHONE — pode divergir da pulseira)`**.
   - Aparecem a precisão (`± 9,5 m`), os horários de captura e recebimento e a contagem de amostras aceitas.
   - Neste fluxo **não** há leitura do GPS real e **não** é iniciado `SosLocationForegroundService`.
5. Para finalizar, toque no botão vermelho **Encerrar sessão SOS e parar localização** e confirme no diálogo.
6. Confira que a captura volta imediatamente para **`INACTIVE`**, a notificação `DEMO / MOCK` desaparece na hora da barra superior e, na aba **Histórico**, o campo **Link público** mostra **`Revogado / Inativo`** com **Retenção coordenadas até** (`endedAt + 96h`).

### Opção B — Provedor de localização Android real no Emulador (variante `debug`)
1. Se quiser validar o **provedor Android real** (`FusedLocationProviderClient` / `LocationManager`) em build de desenvolvimento:
   - Selecione a variante **`debug`** no Android Studio e rode no emulador.
   - No **Onboarding**, autorize Bluetooth, Notificações e Localização.
   - Garanta que o dispositivo cadastrado tenha `isSimulatedDemo = false` ou acione o fluxo operacional quando o módulo BLE físico estiver disponível; caso utilize o botão de simulação na aba **SOS**, o app alterna automaticamente para sessão marcada como `DEMO / MOCK` para não misturar dados simulados com dados reais.
   - Na barra lateral flutuante do Emulador, em **`...` (Extended Controls) → Location**, selecione um ponto no mapa e clique em **Set Location** (coordenadas reais do provedor do emulador sem marcação `isMock` são validadas em sessões operacionais, enquanto amostras marcadas como *mock* pelo sistema são rejeitadas fora do modo DEMO).

---

## Quadro Comparativo — Os 4 Tipos de Notificação do Pulseira SOS

| Notificação | Quando aparece | Serviço / Canal | O que informa na barra e na tela bloqueada | Quando some |
| :--- | :--- | :--- | :--- | :--- |
| **1. Notificação `DEMO / MOCK`** | Somente após evento SOS simulado válido na UI/simulador. | Notificação local (`NotificationManager`), **sem** Foreground Service `location`, canal **`Emergência SOS Ativa`** (`pulseira_sos_emergency`). | Título **`DEMO / MOCK — Emergência SOS Simulada`** deixando explícito que é simulação local sem alerta real nem localização real; na tela bloqueada usa versão pública sanitizada sem coordenadas nem telefone. | Imediatamente ao encerrar ou expirar a sessão simulada. |
| **2. Notificação persistente de Localização Real** | Somente após evento SOS BLE real válido com sessão iniciada e serviço ativo. | Foreground Service **`SosLocationForegroundService`** (`foregroundServiceType="location"`), canal **`Emergência SOS Ativa`**. | Título **`Emergência SOS Ativa`** refletindo o estado efetivo da captura do smartphone; sem latitude/longitude/tokens na tela bloqueada (`VISIBILITY_PRIVATE`). | Imediatamente ao encerrar ou expirar a sessão, ou se o sistema destruir/restringir o serviço. |
| **3. Notificação de SOS Degradado** | Quando uma sessão SOS ativa está sem localização (permissão negada, GPS desligado ou FGS restrito em segundo plano). | Notificação local no canal **`Emergência SOS Ativa`** (identificada como `DEMO / MOCK` quando simulada). | **`Emergência SOS Ativa — Localização Indisponível`** (ou versão `DEMO / MOCK`), pedindo para abrir o app — **nunca** afirma que há coordenadas sendo compartilhadas. | Quando a captura é retomada com sucesso ou quando a sessão encerra/expira. |
| **4. Notificação de Monitoramento BLE** | Somente quando há ligação BLE **física** configurada e ativa com a pulseira real. | Foreground Service **`BleMonitorForegroundService`** (`foregroundServiceType="connectedDevice"`), canal **`Monitoramento da Pulseira`** (`pulseira_sos_monitoring`). | **`Pulseira SOS — Monitoramento BLE`**; **nunca** aparece em modo `DEMO / MOCK` nem com contrato BLE `UNCONFIGURED`. | Ao desconectar ou encerrar o monitoramento físico. |

---

## 7. Roteiro de Teste — Permissões, Canais de Notificação e Modo Degradado

1. **Concessão inicial no Onboarding e leitura de canais:**
   - Ao abrir o aplicativo pela primeira vez, no cartão **Etapa 1 — Permissões de Bluetooth e Notificações**, confirme que aparecem separadamente:
     - `Bluetooth (BLUETOOTH_CONNECT)`
     - `Notificações (POST_NOTIFICATIONS)`
     - `Notificações do app` (`Habilitadas` / `Bloqueadas pelo usuário`)
     - `Canal 'Emergência SOS Ativa'` (`Ativo (Importância Alta)`, `Importância Reduzida`, `Desabilitado pelo usuário` ou `Não registrado`)
   - Toque em **Conceder Bluetooth e Notificações** e aceite as permissões no Android.
   - Em **Etapa 2 — Permissão de Localização para Emergências SOS**, leia o aviso (nenhuma coordenada é consultada antes de um SOS) e toque em **Autorizar permissão para uso futuro em SOS**, escolhendo **"Durante o uso do app"** e **"Precisa"**.
2. **Testando falta de permissão de localização durante SOS:**
   - Acesse **Configurações → Apps → Pulseira SOS → Permissões → Localização** e selecione **Não permitir**.
   - Volte à aba **SOS** e toque em **Acionar SOS via Simulador BLE (DEMO / MOCK)** (ou, com sessão já aberta, toque em **Atualizar estado de permissões e provedor**).
   - **Resultado esperado:** o app não fecha nem trava, mantém a sessão SOS ativa em **`DEGRADED`** (**`MODO DEGRADADO — Sem localização válida atual`**), não lê coordenadas e altera a notificação para **`DEMO / MOCK — SOS Simulado (Localização Indisponível)`**.
3. **Testando GPS desligado durante SOS:**
   - Conceda novamente a permissão de localização, baixe a barra do Android e desligue o botão **Local / GPS**.
   - Na aba **SOS**, acione um SOS simulado ou toque em **Atualizar estado de permissões e provedor**.
   - **Resultado esperado:** o app preserva a emergência registrada, sinaliza **`PROVIDER_DISABLED` (`DEGRADED`)** e exibe a notificação de localização indisponível sem afirmar compartilhamento de posição.
4. **Testando bloqueio de notificações do app ou do canal `Emergência SOS Ativa`:**
   - Reative o GPS e acesse **Configurações → Apps → Pulseira SOS → Notificações**:
     - Primeiro teste desabilitando apenas a chave do canal **`Emergência SOS Ativa`** (`pulseira_sos_emergency`), mantendo `POST_NOTIFICATIONS` concedida;
     - Depois volte ao aplicativo (abas **Onboarding**, **Painel Principal**, **SOS** ou **Ajustes** e toque em **Atualizar diagnóstico** / **Atualizar estado de permissões e provedor**).
   - **Resultado esperado:**
     - O aplicativo **detecta o canal desabilitado** (`Desabilitado pelo usuário`), mesmo com a permissão geral concedida, e exibe o alerta explícito na interface sem recriar canais com IDs alternativos para burlar sua preferência;
     - Se você acionar um SOS nesse estado, o app **não trava**, mantém a sessão SOS registrada e exibe **`Suprimida por permissão/canal bloqueado`** no cartão **Estado da Sessão SOS**.
     - Reative o canal **`Emergência SOS Ativa`** antes de prosseguir para o Roteiro 8.

---

## 8. Roteiro de Teste — Notificações na Barra, Tela Bloqueada e Segundo Plano

> **Importante — Escopo do que está sendo validado no Emulador (`DEMO / MOCK`):**
> A variante **`demo`** comprova no emulador a exibição, privacidade na tela bloqueada e remoção imediata da notificação **`DEMO / MOCK`** sem ler GPS real. Ela **NÃO comprova** execução real de `SosLocationForegroundService` (`location`), monitoramento BLE físico (`BleMonitorForegroundService`) nem disparo real por rádio BLE em segundo plano — esses pontos exigem build operacional com contrato BLE físico configurado e hardware/aparelho físico compatíveis.

### 8A. Roteiro executável no Emulador (variante `demo` — fluxo `DEMO / MOCK`)
1. Antes de iniciar qualquer emergência, baixe a barra de notificações do emulador e confirme que **não existe nenhuma notificação de emergência ou localização do Pulseira SOS**.
2. Na aba **Pulseira**, envie **`DEVICE_STATUS`** pelo simulador e confirme novamente que **nenhuma notificação de emergência foi criada**.
3. Na aba **SOS**, garanta que as notificações e o canal **`Emergência SOS Ativa`** estejam habilitados e toque em **Acionar SOS via Simulador BLE (DEMO / MOCK)**.
4. Baixe a barra de notificações do emulador e confirme a notificação **`DEMO / MOCK — Emergência SOS Simulada`** (sem menção de compartilhamento real ou FGS).
5. Bloqueie a tela do emulador (botão **Power**): confirme que na tela bloqueada aparece a versão sanitizada (`VISIBILITY_PRIVATE` / versão pública **`DEMO / MOCK — Simulação SOS em andamento`**), **sem jamais expor latitude, longitude, tokens ou telefone**.
6. Desbloqueie a tela, toque em **Encerrar sessão SOS e parar localização** → **Encerrar sessão** e baixe a barra novamente: confirme que a notificação **`DEMO / MOCK`** sumiu imediatamente.

### 8B. Ciclo real do serviço `location` e restrições de segundo plano (o que depende de aparelho/hardware físico)
- Quando houver hardware BLE configurado (contrato `BLE GATT` diferente de `UNCONFIGURED`) e evento SOS físico válido em sessão operacional (`!isSimulatedDemo`):
  - Em primeiro plano ou quando permitido pelo Android, `SosLocationForegroundService` (`foregroundServiceType="location"`) inicia e mantém a notificação **`Emergência SOS Ativa`**.
  - Em Android 12–15+, sem `ACCESS_BACKGROUND_LOCATION` aprovada pelo proprietário, se um evento SOS BLE físico chegar com o aplicativo minimizado e o sistema lançar `ForegroundServiceStartNotAllowedException` (ou se o sistema destruir o serviço), o app **não coleta localização sem serviço ativo**: preserva a sessão em **`DEGRADED`**, exibe a notificação privada **`Emergência SOS Ativa — Localização Indisponível`** convidando a abrir o app e retoma a captura automaticamente ao retornar para o primeiro plano.

| Capacidade | Validado no Emulador (variante `demo` / testes automatizados) | Depende de Aparelho Físico e/ou Hardware BLE |
| :--- | :--- | :--- |
| Rejeição de localização antes de SOS e após encerramento | Sim (UI `demo` + suíte unitária com 12 cenários) | Apenas validação final integrada com pulseira real |
| Notificação `DEMO / MOCK`, tela bloqueada privada e remoção no encerramento | Sim (UI `demo` + testes instrumentados `androidTest`) | Não requer hardware físico |
| Detecção de bloqueio de `POST_NOTIFICATIONS` e do canal `Emergência SOS Ativa` | Sim (UI + Ajustes Android + unitário + instrumentado) | Não requer hardware físico |
| Estado degradado sem localização (`PERMISSION_DENIED` / `PROVIDER_DISABLED` / falha de FGS) | Sim (permissão/GPS no emulador + simulação FGS em testes unitários) | Teste real de restrição OEM de segundo plano |
| FGS `connectedDevice` contínuo e disparo BLE físico real com rádio desligado/tela apagada | Não (contrato físico está `UNCONFIGURED`; rádio BLE real indisponível em `DEMO`) | **Sim** — requer módulo BLE externo com UUIDs + smartphone físico |
| Captura contínua de GPS/Rede via FGS `location` em deslocamento real | Parcial via `debug` / Extended Controls | **Sim** — acurácia e restrições reais dependem de smartphone físico |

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
