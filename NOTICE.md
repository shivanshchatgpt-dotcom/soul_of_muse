# Third-Party Licences & Notices

`Soul of Muse` (`dev.hydra.soulofmuse`) contains original Kotlin, XML, and Python code written for this repository.

## Conceptual References (No Code Copied)

The design was informed conceptually by open-source Android agent projects listed in `docs/PLAN.md`:
- **OpenPhoneUse** (MIT Licence) — studied conceptually only; no source code copied.
- **Buddy** (Apache Licence 2.0) — studied conceptually only; no source code copied.
- **SecondPhone** (MIT Licence) — studied conceptually only; no source code copied.

Before copying any snippet from an external repository in the future, verify its exact licence and add its required copyright notice here.

## Runtime & Test Dependencies

| Library | Version | Licence | Purpose |
| --- | --- | --- | --- |
| AndroidX Core KTX (`androidx.core:core-ktx`) | 1.13.1 | Apache-2.0 | Android compat utilities (`ContextCompat`, `NotificationCompat`). |
| AndroidX Biometric (`androidx.biometric:biometric`) | 1.1.0 | Apache-2.0 | `BiometricPrompt` PIN/biometric gate for unblocking sensitive apps. |
| AndroidX Lifecycle (`androidx.lifecycle:*`) | 2.8.4 | Apache-2.0 | Lifecycle-aware state collection in Compose. |
| AndroidX Activity Compose (`androidx.activity:activity-compose`) | 1.9.1 | Apache-2.0 | Compose hosting, permission & SAF document launchers. |
| Jetpack Compose BOM (`androidx.compose:compose-bom`) | 2024.06.00 | Apache-2.0 | UI toolkit and Material 3 components. |
| OkHttp (`com.squareup.okhttp3:okhttp`) | 4.12.0 | Apache-2.0 | Outbound TLS `wss://` WebSocket client with heartbeat ping/pong. |
| ZXing Core (`com.google.zxing:core`) | 3.5.3 | Apache-2.0 | Local QR matrix rendering (zero `CAMERA` permission). |
| JUnit (`junit:junit`) *(test only)* | 4.13.2 | EPL-1.0 | JVM unit test runner. |
| Python 3 Standard Library (`relay/relay.py`) | 3.11+ | PSF License | Zero-dependency stateless blind relay server. |
