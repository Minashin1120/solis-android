# Android APK Signing Configuration

Solis separates **CI/development debug signing** from **official release signing** so that contributors and forks can build verifiable APKs out of the box while maintaining key isolation for production releases.

## Signing Resolution Order (`release` build type)

`app/build.gradle.kts` resolves the signing key in the following priority order:

1. **Environment variables / GitHub Actions Secrets (Recommended for official releases & forks)**
   - `SOLIS_RELEASE_KEYSTORE_PATH`
   - `SOLIS_RELEASE_KEYSTORE_PASSWORD`
   - `SOLIS_RELEASE_KEY_ALIAS`
   - `SOLIS_RELEASE_KEY_PASSWORD`
2. **Local gitignored override file (`signing/local.keystore.properties`)**
   - Same format as `signing/keystore.properties`, ignored by `.gitignore`.
3. **Bundled CI debug keystore (`signing/ci-debug.jks` + `signing/keystore.properties`)**
   - Public test/CI key used as a fallback for PR verification, CI builds, and quick local testing.

## Creating Your Own Release Key

```bash
keytool -genkeypair -v \
  -keystore signing/my-release.jks \
  -storetype PKCS12 \
  -alias solis-release \
  -keyalg RSA -keysize 2048 -validity 10000
```

### Option A: GitHub Actions Secrets (for `release.yml`)

Encode the keystore to Base64 and register these repository secrets:

```bash
base64 -w 0 signing/my-release.jks
```

- `SOLIS_RELEASE_KEYSTORE_BASE64`: Base64-encoded keystore file
- `SOLIS_RELEASE_KEYSTORE_PASSWORD`: Keystore password
- `SOLIS_RELEASE_KEY_ALIAS`: Key alias
- `SOLIS_RELEASE_KEY_PASSWORD`: Key password

### Option B: Local Build Override

Create `signing/local.keystore.properties` (never committed to Git):

```properties
storeFile=signing/my-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=solis-release
keyPassword=YOUR_KEY_PASSWORD
```

## Verifying a Signed APK

```bash
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```
