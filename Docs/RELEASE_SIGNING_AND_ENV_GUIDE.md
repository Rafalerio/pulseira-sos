# Guia de Assinatura Release e Ambiente Java/Gradle — Pulseira SOS

## 1. Diagnóstico do problema anterior

Anteriormente, [android/app/build.gradle.kts](../android/app/build.gradle.kts) não definia `signingConfigs.create("release")` nem atribuía `signingConfig` em `buildTypes.release`. Por esse motivo, o Android Gradle Plugin (AGP) empacotava apenas `android/app/build/outputs/apk/release/app-release-unsigned.apk`, que o Android bloqueia na instalação convencional em dispositivos físicos (como o Samsung Galaxy S23).

A configuração atual:
- Preserva integralmente `applicationId` (`br.edu.pulseirasos.android.dev` configurável por `pulseiraSos.applicationId`), `versionCode = 3`, `versionName = "0.3.0-etapa04"`, permissões e identidade visual.
- Preserva os builds `debug` (`app-debug.apk`) e `demo` (`app-demo.apk`) sem alterá-los.
- Nunca utiliza a keystore `debug` para `release`.
- Nunca injeta senhas, alias ou caminhos de keystore no `BuildConfig`, APK ou repositório Git.
- Bloqueia a geração de APK Release sem assinatura por meio da task `verifyReleaseSigningConfig`, exibindo mensagem clara do que falta configurar.

---

## 2. Geração da keystore Release (uso exclusivo do proprietário)

Não invente nem versione keystores dentro do repositório. Crie um diretório seguro fora do projeto (por exemplo, `C:\Users\SeuUsuario\pulseira-sos-secrets\`) e gere sua keystore PKCS12 com **JDK 21**:

```powershell
mkdir "$HOME\pulseira-sos-secrets" -Force
& "C:\Program Files\Java\jdk-21\bin\keytool.exe" -genkeypair `
  -v `
  -keystore "$HOME\pulseira-sos-secrets\pulseira-sos-release.jks" `
  -storetype PKCS12 `
  -alias pulseira-sos-release `
  -keyalg RSA `
  -keysize 4096 `
  -validity 10000
```

### Política obrigatória de proteção e continuidade
- **Nunca faça commit** de arquivos `.jks`, `.keystore`, `.p12` ou `keystore.properties` (todos bloqueados em [.gitignore](../.gitignore)).
- **Backup seguro:** guarde uma cópia da keystore e de suas senhas em cofre criptografado / backup offline seguro (ex.: gerenciador de senhas + mídia externa criptografada).
- **Atualização de instalações existentes:** o Android exige que qualquer atualização de um APK já instalado (mesmo `applicationId`) utilize **exatamente a mesma chave de assinatura**. Se a keystore for perdida, dispositivos com versão anterior precisarão desinstalar o app antes de instalar nova versão assinada por outra chave.

---

## 3. Como configurar as credenciais localmente

Há duas formas suportadas por [android/app/build.gradle.kts](../android/app/build.gradle.kts) (ambas sem modificar código Gradle):

### Opção A — Arquivo local `android/keystore.properties` (ignorado pelo Git)
1. Copie [android/keystore.properties.example](../android/keystore.properties.example) para `android/keystore.properties`.
2. Preencha os campos com o caminho e as senhas reais da sua keystore:

```properties
storeFile=C:/Users/SeuUsuario/pulseira-sos-secrets/pulseira-sos-release.jks
storePassword=SUA_SENHA_DA_KEYSTORE
keyAlias=pulseira-sos-release
keyPassword=SUA_SENHA_DA_CHAVE
```

### Opção B — Variáveis de ambiente (CI/CD ou sessão local)
Defina as 4 variáveis antes de executar o Gradle (têm prioridade sobre `android/keystore.properties`):
- `PULSEIRA_SOS_KEYSTORE_FILE`
- `PULSEIRA_SOS_KEYSTORE_PASSWORD`
- `PULSEIRA_SOS_KEY_ALIAS`
- `PULSEIRA_SOS_KEY_PASSWORD`

---

## 4. Como gerar e verificar estaticamente o APK Release assinado

Com `JAVA_HOME` apontando para o **JDK 21** e a keystore configurada (Opção A ou B):

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
Set-Location "c:\Users\Jessica\Documents\Projetos\pulseira-sos\android"
.\gradlew.bat assembleRelease --console=plain
```

- **Saída gerada quando configurado:** `android/app/build/outputs/apk/release/app-release.apk`.
- **Verificação estática da assinatura (Android Build Tools):**

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0\apksigner.bat" verify --verbose --print-certs `
  "c:\Users\Jessica\Documents\Projetos\pulseira-sos\android\app\build\outputs\apk\release\app-release.apk"
```

---

## 5. Compatibilidade Java, Gradle, AGP e erro no VS Code (`25.0.4.1`)

### Causa do erro no VS Code (`The supplied phased action failed with an exception. 25.0.4.1`)
O sistema operacional possui **JDK 25** (`java -version` = `25.0.3`, com toolchain/extensão reportando `25.0.4.1`) como Java padrão no `PATH`.
Entretanto, o projeto utiliza:
- **Gradle Wrapper:** `8.13` ([gradle-wrapper.properties](../android/gradle/wrapper/gradle-wrapper.properties))
- **Android Gradle Plugin (AGP):** `8.13.2` ([libs.versions.toml](../android/gradle/libs.versions.toml))
- **Kotlin:** `2.1.21` / **KSP:** `2.1.21-2.0.2`

O Gradle `8.13` não suporta executar seu daemon sobre **JDK 25** — isso causa falha imediata na ação faseada do Language Support for Java / Gradle for Java no VS Code.

### Diferença entre Runtime do Gradle e Target de Compilação
- **Target de compilação (`sourceCompatibility`, `targetCompatibility`, `kotlinOptions.jvmTarget`):** permanece **`17`**, definindo o bytecode Android compatível.
- **JDK que executa o Gradle/AGP (`JAVA_HOME` / daemon Gradle):** deve ser **JDK 21 LTS** (nesta máquina: `C:\Program Files\Java\jdk-21`).

### Configuração recomendada de desenvolvimento
1. **Terminal:** definir `$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"` (ou nas variáveis de usuário do Windows).
2. **Gradle global do usuário (`$HOME\.gradle\gradle.properties`):** opcionalmente fixar `org.gradle.java.home=C:/Program Files/Java/jdk-21` para todas as builds locais sem poluir o repositório.
3. **VS Code (`.vscode/settings.json`, ignorado pelo Git):** configurar `"java.import.gradle.java.home": "C:\\Program Files\\Java\\jdk-21"`.
