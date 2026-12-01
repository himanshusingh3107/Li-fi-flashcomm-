/*
 * FlashComm - Li-Fi Receiver (Arduino Uno)
 * Visible Light Communication (VLC) Text Receiver
 *
 * Hardware Connections:
 * - LDR Analog Output: Pin A0 (with 10k resistor pull-down or LDR module AO)
 * - 16x2 I2C LCD: SDA -> A4, SCL -> A5, VCC -> 5V, GND -> GND
 */

#include <Wire.h>
#include <LiquidCrystal_I2C.h>

// --- HARDWARE & TIMING CONSTANTS ---
const int LDR_PIN = A0;              // LDR Analog input pin
const unsigned long BIT_DELAY = 150; // Transmission bit delay in ms (matches phone)

// LCD Address: 0x27 is default for PCF8574. If LCD is blank/black blocks, change to 0x3F.
LiquidCrystal_I2C lcd(0x27, 16, 2);

// --- GLOBAL VARIABLES ---
int ambientLightLevel = 0;
int thresholdLightLevel = 0;
int charCount = 0;

// Function Prototypes
void calibrateAmbientLight();
bool detectPreamble();
void displayCharacter(char c);

void setup() {
  Serial.begin(115200);
  pinMode(LDR_PIN, INPUT);

  // Initialize LCD
  lcd.init();
  lcd.backlight();
  lcd.clear();
  lcd.setCursor(0, 0);
  lcd.print("FlashComm Li-Fi");
  lcd.setCursor(0, 1);
  lcd.print("Receiver v1.0");
  delay(1500);

  // Perform Auto-Calibration of Ambient Light
  calibrateAmbientLight();
}

void loop() {
  // Poll for Start Preamble (500ms ON, 300ms OFF)
  if (detectPreamble()) {
    Serial.println("\n--- NEW TRANSMISSION DETECTED ---");
    lcd.clear();
    lcd.setCursor(0, 0);
    charCount = 0;

    // Receive Character Byte Stream
    while (true) {
      // 1. Wait for Start Bit (Transition to HIGH) with 3s Timeout
      bool startBitFound = false;
      unsigned long waitStart = millis();

      while (millis() - waitStart < 3000) {
        if (analogRead(LDR_PIN) > thresholdLightLevel) {
          startBitFound = true;
          break;
        }
        delay(5);
      }

      if (!startBitFound) {
        Serial.println("\n[End of Transmission]");
        break; // Stream ended or timed out
      }

      // 2. Jump to Center of Start Bit (75ms)
      delay(BIT_DELAY / 2);

      // Verify valid Start Bit
      if (analogRead(LDR_PIN) <= thresholdLightLevel) {
        continue; // False glitch trigger, ignore
      }

      // 3. Read 8 Data Bits (MSB to LSB)
      byte decodedByte = 0;
      for (int i = 7; i >= 0; i--) {
        delay(BIT_DELAY); // Step to center of next bit window
        int sample = analogRead(LDR_PIN);
        bool bitState = (sample > thresholdLightLevel);
        if (bitState) {
          decodedByte |= (1 << i);
        }
      }

      // 4. Step to Center of Stop Bit
      delay(BIT_DELAY);
      // Stop bit is LOW (Torch OFF)

      // 5. Output Character
      char c = (char)decodedByte;
      Serial.print(c);
      displayCharacter(c);
    }
  }

  delay(10); // Polling loop delay
}

/**
 * Auto-Calibration Routine
 * Samples ambient room lighting for 2 seconds to calculate
 * dynamic baseline and detection threshold.
 */
void calibrateAmbientLight() {
  lcd.clear();
  lcd.setCursor(0, 0);
  lcd.print("Calibrating...");
  lcd.setCursor(0, 1);
  lcd.print("Keep Flash OFF");

  long sumReadings = 0;
  int minReading = 1023;
  int maxReading = 0;
  const int numSamples = 100;

  for (int i = 0; i < numSamples; i++) {
    int r = analogRead(LDR_PIN);
    sumReadings += r;
    if (r < minReading) minReading = r;
    if (r > maxReading) maxReading = r;
    delay(20); // 20ms * 100 = 2 seconds
  }

  ambientLightLevel = sumReadings / numSamples;

  // Calculate dynamic threshold
  int delta = 80;
  if ((maxReading - minReading) > 30) {
    delta = (maxReading - minReading) * 2;
  }
  thresholdLightLevel = ambientLightLevel + delta;

  if (thresholdLightLevel > 950) thresholdLightLevel = 900;

  Serial.print("Ambient Baseline: ");
  Serial.print(ambientLightLevel);
  Serial.print(" | Threshold: ");
  Serial.println(thresholdLightLevel);

  lcd.clear();
  lcd.setCursor(0, 0);
  lcd.print("Base:");
  lcd.print(ambientLightLevel);
  lcd.print(" Thr:");
  lcd.print(thresholdLightLevel);
  lcd.setCursor(0, 1);
  lcd.print("Ready for Flash!");
  delay(1500);

  lcd.clear();
  lcd.setCursor(0, 0);
  lcd.print("Waiting for msg...");
}

/**
 * Preamble Detector
 * Validates 500ms ON wake-up pulse followed by 300ms OFF calibration gap.
 */
bool detectPreamble() {
  int val = analogRead(LDR_PIN);
  if (val > thresholdLightLevel) {
    unsigned long pulseStart = millis();

    // Measure ON duration
    while (analogRead(LDR_PIN) > thresholdLightLevel) {
      if (millis() - pulseStart > 1000) return false;
      delay(5);
    }
    unsigned long onDuration = millis() - pulseStart;

    // Check ON duration (Nominal 500ms, tolerance 380ms - 650ms)
    if (onDuration >= 380 && onDuration <= 650) {
      // Measure OFF gap
      unsigned long gapStart = millis();
      while (analogRead(LDR_PIN) <= thresholdLightLevel) {
        if (millis() - gapStart > 600) break;
        delay(5);
      }
      unsigned long offDuration = millis() - gapStart;

      // Check OFF gap (Nominal 300ms, tolerance 180ms - 450ms)
      if (offDuration >= 180 && offDuration <= 450) {
        return true;
      }
    }
  }
  return false;
}

/**
 * Display Character on 16x2 LCD with Line Wrapping & Clear
 */
void displayCharacter(char c) {
  if (charCount >= 32) {
    lcd.clear();
    charCount = 0;
  }

  int col = charCount % 16;
  int row = charCount / 16;

  lcd.setCursor(col, row);
  lcd.print(c);
  charCount++;
}
