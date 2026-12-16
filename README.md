# KMP ONVIF

Kotlin Multiplatform ONVIF client library for Android, iOS, and Web/JS.

This project was built using [sproctor/ONVIF-Camera-Kotlin](https://github.com/sproctor/ONVIF-Camera-Kotlin) as the main reference for the SOAP shapes and high-level device workflow, then adapted into a commonMain-first library that compiles for Android, iOS, and Web.

## Current scope

- Connect to an ONVIF device from a device-service URL.
- Load available ONVIF services.
- Fetch device information.
- Fetch media profiles.
- Resolve stream and snapshot URIs.
- Fetch hostname information.
- Find cameras on the local network with WS-Discovery (Android, iOS, JVM desktop).

## Not in this first cut

- WS-Discovery on JS and Wasm (browsers cannot open UDP sockets; Node is not wired up yet).
- Full ONVIF service coverage beyond the core device/media calls above.
- Browser-specific CORS workarounds for cameras that do not expose ONVIF endpoints to web apps.

## Module

```kotlin
implementation("com.achozen:kmp-onvif:0.1.5")
```

## Example

```kotlin

suspend fun loadCamera() {
    val result = OnvifDevice.connect(
        baseUrl = "http://192.168.1.10/onvif/device_service",
        credentials = OnvifCredentials("admin", "admin123"),
    )

    val device = result.device
    val profiles = device.getProfiles()
    val info = device.getDeviceInformation()
    val streamUri = device.getStreamUri(profiles.first(), addCredentials = true)

    println(info)
    println(streamUri)

    device.close()
}
```

## Discovering cameras

```kotlin
suspend fun findCameras() {
    if (!OnvifDiscovery.isSupported) return // false on JS and Wasm

    val cameras = OnvifDiscovery.discover(OnvifDiscoveryConfig(timeoutMillis = 3_000))
    cameras.forEach { camera ->
        println("${camera.name} (${camera.hardware}) at ${camera.preferredXAddr}")
    }

    val first = cameras.firstOrNull()?.preferredXAddr ?: return
    val device = OnvifDevice.connect(first, OnvifCredentials("admin", "admin123")).device
}
```

Discovery sends a WS-Discovery Probe to `239.255.255.250:3702` over UDP and collects the
answers. Platform notes:

- **Android**: the app needs the `INTERNET` permission. The probe goes out on the default
  network, so a phone on Wi-Fi without internet may route it over mobile data instead.
- **iOS 14+**: the app needs the `com.apple.developer.networking.multicast` entitlement
  (request it from Apple) and an `NSLocalNetworkUsageDescription` entry in `Info.plist`.
  Without the entitlement, `discover()` throws `OnvifDiscoveryException`.

## Build

```bash
./gradlew :kmp-onvif:check
```

## Publish To Maven Local

To publish the library to your local Maven repository:

```bash
./gradlew :kmp-onvif:publishToMavenLocal
```

Gradle will install the artifacts into your local Maven cache:

- Windows: `%USERPROFILE%\\.m2\\repository`
- macOS/Linux: `~/.m2/repository`

You can then consume it from another project with:

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation("com.achozen:kmp-onvif:0.1.5")
}
```

If you want to verify the artifact was published, check for:

```text
com/achozen/kmp-onvif/0.1.5
```

Under your local Maven repository.
