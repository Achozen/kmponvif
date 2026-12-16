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
- PTZ control: continuous and relative move, zoom, stop, and presets (list, go to, set, remove).
- Events: supported topics (`getEventProperties`), PullPoint subscriptions (create, pull, renew,
  unsubscribe) and ready-made `events()` / `motionDetected()` flows.
- Capability report: everything the camera says about itself in one call (`getCapabilityReport`).

## Authentication

`OnvifTransportConfig.authMode` picks HTTP Basic/Digest (`AUTO`, `BASIC_ONLY`, `DIGEST_ONLY`) or
`WS_USERNAME_TOKEN`, which signs every SOAP request with a WS-Security UsernameToken (password digest).
In WS-Security mode the library first reads the camera clock (unauthenticated `GetSystemDateAndTime`) and
uses the camera's time in the token, because cameras reject tokens when the clocks differ. Turn that off
with `syncClockWithDevice = false`.

## Media service versions

Media calls (profiles, stream URI, snapshot URI) use Media2 (ver20) when the camera advertises it and
Media1 (ver10) otherwise. Profiles include encoding, `width`/`height`, `fps` and `bitrateKbps` when the
camera reports them.

## Not in this first cut

- WS-Discovery on JS and Wasm (browsers cannot open UDP sockets; Node is not wired up yet).
- Full ONVIF service coverage beyond the core device/media calls above.
- Browser-specific CORS workarounds for cameras that do not expose ONVIF endpoints to web apps.

## Module

```kotlin
implementation("com.achozen:kmp-onvif:0.4.0")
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

## PTZ example

```kotlin
suspend fun panAround(device: OnvifDevice) {
    if (!device.supportsPtz) return
    val profile = device.getProfiles().first { it.canPtz() }

    // Pan right at half speed for up to 2 seconds, then stop.
    device.continuousMove(profile, PtzVector(pan = 0.5f), timeout = 2.seconds)
    device.stopMove(profile)

    // Zoom in, then stop zooming only.
    device.continuousZoom(profile, speed = 0.3f)
    device.stopMove(profile, panTilt = false, zoom = true)

    // Presets
    val token = device.setPreset(profile, name = "Front door")
    val presets = device.getPresets(profile)
    device.gotoPreset(profile, presets.first { it.token == token })
}
```

Values use the ONVIF generic spaces (-1.0..1.0 for velocity and translation).

## Events and motion detection

```kotlin
val device = OnvifDevice.connect(baseUrl, credentials, transportConfig = OnvifTransportConfig(authMode = OnvifAuthMode.WS_USERNAME_TOKEN)).device
if (device.supportsEvents) {
    device.getEventProperties().motionTopics.forEach { println(it.path) } // e.g. tns1:VideoSource/MotionAlarm

    // true while the camera reports motion (VideoSource/MotionAlarm, RuleEngine/CellMotionDetector/Motion, ...)
    device.motionDetected()
        .retryWhen { _, attempt -> delay(5.seconds); true } // resubscribe after network loss
        .collect { moving -> println("motion: $moving") }
}
```

`events()` emits every notification (`OnvifEventMessage`: topic, source/key/data items, property
operation). Both flows create a PullPoint subscription, long-poll it, renew it before it expires and
unsubscribe when collection stops. Topic paths are normalized so the ONVIF topic namespace is always
written `tns1:`.

## Capability report

```kotlin
val report = device.getCapabilityReport()
report.services.forEach { println("${it.name} ${it.service.version}: ${it.capabilities}") }
report.eventProperties?.topics?.forEach { println(it.path) }
report.errors.forEach { (part, why) -> println("$part unavailable: $why") }
```

The report holds device information, hostname, scopes, every service with its flattened capabilities,
media profiles, video sources, imaging settings, PTZ nodes and event topics. Each part is read on its
own, so one refused call doesn't hide the rest.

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
- **iOS 14+**: the app needs an `NSLocalNetworkUsageDescription` entry in `Info.plist`.
  Multicast also needs the `com.apple.developer.networking.multicast` entitlement (request it
  from Apple). Without it the multicast send fails and discovery falls back to a unicast sweep
  (below), which only needs the Local Network permission.

When multicast can't be sent, `discover()` probes every address on the local IPv4 subnet
directly (`subnetScan = OnvifSubnetScan.WHEN_MULTICAST_UNAVAILABLE`, the default; subnets wider
than /24 are limited to the /24 around the device). `unicastHosts` adds addresses that are
always probed directly, such as cameras the app already knows; that reaches them even where
multicast doesn't, for example from the Android emulator.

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
    implementation("com.achozen:kmp-onvif:0.4.0")
}
```

If you want to verify the artifact was published, check for:

```text
com/achozen/kmp-onvif/0.4.0
```

Under your local Maven repository.
