/*
 * ============================================================================
 * Pulseira SOS — Esqueleto de Firmware de Bancada (Arduino Uno R3 / ATmega328P)
 * Referência normativa: Docs/Pulseira_SOS_Android_v1.2.md (§3.1–3.8, §16)
 * ============================================================================
 *
 * AVISO CRÍTICO — PINAGEM EXEMPLIFICATIVA NÃO VALIDADA NO ESQUEMÁTICO:
 * 1. O esquemático `SHEI LA.pdf` confirma os componentes (Arduino Uno R3, botão S1,
 *    LED vermelho D1 + R1 220 ohm, motor de vibração M1 + transistor NPN T1 +
 *    resistor de base R2 1 kohm), mas NÃO confirma inequivocamente os números de
 *    pinos conectados nem proteção contra tensão reversa (diodo flyback).
 * 2. Os valores `EXAMPLE_BENCH_PIN_*` abaixo são APENAS PLACEHOLDERS DE BANCADA.
 *    NÃO energize o circuito sem antes:
 *      - confirmar os pinos reais na montagem física;
 *      - confirmar modelo/pinagem (E-B-C) do transistor NPN T1;
 *      - confirmar tensão/corrente de partida do motor M1 (NUNCA ligar M1 direto em GPIO);
 *      - instalar diodo de roda-livre (flyback, ex.: 1N4148/1N4007 conforme corrente)
 *        em antiparalelo com o motor M1;
 *      - confirmar fonte/bateria e GND comum;
 *      - selecionar módulo BLE externo com suporte a BLE Peripheral / GATT Server
 *        (Notify + Write) e compatibilizar nível lógico (Uno R3 = 5 V; maioria dos
 *        módulos BLE = 3,3 V nos pinos RX/IO).
 * 3. A pulseira NÃO possui GPS/GNSS e NUNCA gera ou transmite coordenadas.
 */

#warning "PINAGEM DE EXEMPLO NAO VALIDADA: confirme pinos fisicos, diodo flyback no motor M1 e nivel logico do modulo BLE antes de energizar."

#include <Arduino.h>

// --- Placeholders explícitos de bancada (NÃO confirmados por SHEI LA.pdf) ---
static const uint8_t EXAMPLE_BENCH_PIN_BUTTON_S1 = 2;   // Exemplo: entrada com pull-up
static const uint8_t EXAMPLE_BENCH_PIN_LED_D1    = 4;   // Exemplo: D1 via R1 = 220 ohm
static const uint8_t EXAMPLE_BENCH_PIN_MOTOR_T1  = 5;   // Exemplo: base de T1 NPN via R2 = 1 kohm

// --- Parâmetros temporais iniciais de referência (v1.2 §3.7 — sujeitos a calibração) ---
static const unsigned long DEBOUNCE_MS          = 50UL;
static const unsigned long SOS_HOLD_REFERENCE_MS = 2000UL;
static const unsigned long ACK_WAIT_TIMEOUT_MS  = 5000UL;

// Identificador provisório de bancada (substituir por provisionamento oficial — v1.2 §16)
static const char* BENCH_DEVICE_ID = "UNO-BENCH-UNPROVISIONED";
static const char* BENCH_FW_VER    = "0.3.0-bench-skeleton";

enum BenchState : uint8_t {
  STATE_IDLE = 0,
  STATE_BUTTON_HELD,
  STATE_WAITING_BLE_ACK,
  STATE_ACK_CONFIRMED_LOCAL
};

static BenchState currentState = STATE_IDLE;
static bool lastRawButtonPressed = false;
static bool debouncedButtonPressed = false;
static unsigned long lastDebounceChangeMs = 0UL;
static unsigned long buttonHoldStartMs = 0UL;
static unsigned long ackWaitStartMs = 0UL;
static uint32_t eventSequence = 0UL;
static char activeEventId[32] = {0};

// Ponte abstrata para o futuro módulo BLE externo (GATT Server: SOS_EVENT / DEVICE_STATUS / APP_COMMAND).
// Enquanto o módulo BLE externo não está definido, escreve no Serial apenas para inspeção de bancada.
static void sendBleSosEventFrame(const char* eventId, uint32_t sequence) {
  // Envelope semântico de referência v1.2 §3.5 — ZERO campos de localização/GPS!
  Serial.print(F("{\"protocol_version\":1,\"message_type\":\"SOS_TRIGGER\",\"device_id\":\""));
  Serial.print(BENCH_DEVICE_ID);
  Serial.print(F("\",\"event_id\":\""));
  Serial.print(eventId);
  Serial.print(F("\",\"sequence\":"));
  Serial.print(sequence);
  Serial.println(F("}"));
}

static void sendBleDeviceStatusFrame(const char* stateLabel) {
  // Bateria omitida porque o esquemático atual não inclui circuito medidor de bateria.
  Serial.print(F("{\"protocol_version\":1,\"message_type\":\"DEVICE_STATUS\",\"device_id\":\""));
  Serial.print(BENCH_DEVICE_ID);
  Serial.print(F("\",\"state\":\""));
  Serial.print(stateLabel);
  Serial.print(F("\",\"firmware_version\":\""));
  Serial.print(BENCH_FW_VER);
  Serial.println(F("\"}"));
}

static void pulseFeedbackActuators(unsigned int durationMs) {
  digitalWrite(EXAMPLE_BENCH_PIN_LED_D1, HIGH);
  digitalWrite(EXAMPLE_BENCH_PIN_MOTOR_T1, HIGH);
  delay(durationMs);
  digitalWrite(EXAMPLE_BENCH_PIN_MOTOR_T1, LOW);
}

void setup() {
  pinMode(EXAMPLE_BENCH_PIN_BUTTON_S1, INPUT_PULLUP);
  pinMode(EXAMPLE_BENCH_PIN_LED_D1, OUTPUT);
  pinMode(EXAMPLE_BENCH_PIN_MOTOR_T1, OUTPUT);

  digitalWrite(EXAMPLE_BENCH_PIN_LED_D1, LOW);
  digitalWrite(EXAMPLE_BENCH_PIN_MOTOR_T1, LOW);

  Serial.begin(9600);
  sendBleDeviceStatusFrame("BOOT_BENCH_UNVALIDATED_PINS");
}

void loop() {
  const unsigned long nowMs = millis();
  const bool rawPressed = (digitalRead(EXAMPLE_BENCH_PIN_BUTTON_S1) == LOW);

  if (rawPressed != lastRawButtonPressed) {
    lastDebounceChangeMs = nowMs;
    lastRawButtonPressed = rawPressed;
  }

  if ((nowMs - lastDebounceChangeMs) >= DEBOUNCE_MS) {
    if (rawPressed != debouncedButtonPressed) {
      debouncedButtonPressed = rawPressed;
      if (debouncedButtonPressed && currentState == STATE_IDLE) {
        currentState = STATE_BUTTON_HELD;
        buttonHoldStartMs = nowMs;
      } else if (!debouncedButtonPressed && currentState == STATE_BUTTON_HELD) {
        // Pressão menor que 2 s: nenhum SOS válido é emitido (AT01)
        currentState = STATE_IDLE;
        digitalWrite(EXAMPLE_BENCH_PIN_LED_D1, LOW);
      }
    }
  }

  if (currentState == STATE_BUTTON_HELD && debouncedButtonPressed) {
    if ((nowMs - buttonHoldStartMs) >= SOS_HOLD_REFERENCE_MS) {
      eventSequence += 1UL;
      snprintf(activeEventId, sizeof(activeEventId), "uno-evt-%lu", (unsigned long)eventSequence);

      pulseFeedbackActuators(180);
      sendBleSosEventFrame(activeEventId, eventSequence);

      currentState = STATE_WAITING_BLE_ACK;
      ackWaitStartMs = nowMs;
    }
  }

  // Leitura simplificada de ACK correlacionado vindo do futuro módulo BLE (APP_COMMAND Write)
  if (Serial.available() > 0) {
    String inbound = Serial.readStringUntil('\n');
    inbound.trim();
    if (currentState == STATE_WAITING_BLE_ACK &&
        inbound.indexOf(F("\"message_type\":\"ACK\"")) >= 0 &&
        inbound.indexOf(activeEventId) >= 0) {
      // ACK confirma APENAS persistência local no Android (LOCAL_PERSISTED), não entrega remota!
      currentState = STATE_ACK_CONFIRMED_LOCAL;
      pulseFeedbackActuators(120);
      digitalWrite(EXAMPLE_BENCH_PIN_LED_D1, LOW);
      currentState = STATE_IDLE;
    }
  }

  if (currentState == STATE_WAITING_BLE_ACK && (nowMs - ackWaitStartMs) >= ACK_WAIT_TIMEOUT_MS) {
    // Falha/ausência de ACK: sinaliza localmente e retorna a IDLE sem duplicar sequence
    digitalWrite(EXAMPLE_BENCH_PIN_LED_D1, LOW);
    sendBleDeviceStatusFrame("ACK_TIMEOUT");
    currentState = STATE_IDLE;
  }
}
