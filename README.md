# Bodytone Emulator

App Android de desarrollo que se hace pasar por una máquina Bodytone (cinta, bicicleta, elíptica o climber). Sirve para probar MyBodytone y el backend sin una máquina real.

Solo funciona contra el entorno **develop** (`https://api-dev.bodytone.app/`).

## Qué hace

1. **Acceso de administrador**: usa las mismas credenciales que el MDM.
2. **Alta de la máquina**: igual que el MDM.
   - `GET api/device/options` da los tipos y modelos.
   - `GET api/company/{código}` comprueba el centro.
   - `POST api/device/register` da de alta la máquina y devuelve el `integration_token`.
   - El `deviceId` se forma igual que en el MDM: `<centro>_<modelo>_<timestamp>`.
3. **Heartbeat**: `POST machine/device` cada 10 minutos, con el `integrationtoken`, igual que CardiOS.
4. **Login del usuario por QR**:
   - Pide el QR con `POST machine/user/qr` (`type 1`) y lo muestra en pantalla.
   - Consulta `PATCH machine/user/qr` cada 2 s hasta que MyBodytone lo escanea.
   - Si el QR caduca, pide otro automáticamente.
5. **Entreno**: empezar, pausar, reanudar y terminar.
   - Al terminar, si hay un usuario identificado, sube el entreno con `POST machine/workouts`, igual que CardiOS. Así aparece en MyBodytone.
6. **Datos de la máquina**:
   - **Simulado**: inventa valores realistas (velocidad, inclinación, resistencia, cadencia, potencia y pulso, que sube con el esfuerzo).
   - **Manual**: tú pones cada valor (por ejemplo, resistencia = 5).
7. **Bluetooth FTMS**: el móvil se anuncia como máquina FTMS con el mismo servidor que CardiOS (`ftms/`, copiado de `bodytone-os/core/.../app/ftms`). MyBodytone o Kinomap pueden conectarse y recibir los datos en directo.
   - Respeta lo que pida el cliente: inicio, pausa, parada, velocidad, inclinación, resistencia y simulación de pendiente.
   - La cinta usa *Treadmill Data*. Bicicleta y elíptica usan *Indoor Bike Data*, como MyBodytone espera.
   - El climber no se anuncia por FTMS, porque MyBodytone no conecta con él.
   - Opcionalmente cambia el nombre Bluetooth del móvil a `EMU-<tipo>_<id>` mientras anuncia, y lo restaura al apagar.

## Compilar e instalar

Las credenciales de administrador no están en el repositorio. Añádelas a `local.properties` (no se sube a git), con las mismas que usa el MDM:

```properties
emulator.adminUser=...
emulator.adminPassword=...
```


```bash
export JAVA_HOME=/opt/homebrew/Cellar/openjdk@21/21.0.12.1/libexec/openjdk.jdk/Contents/Home
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Estructura

- `data/`: preferencias, cliente HTTP (OkHttp + kotlinx.serialization) y modelos.
- `ftms/`: servidor GATT FTMS y codificador.
- `engine/`: motor de la máquina (estado, simulación, entreno, QR, heartbeat, FTMS) y servicio en primer plano.
- `ui/`: Compose.
