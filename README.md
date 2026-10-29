# Pingolin Track for Android

The code of the Android app. The servers aren't included.

## Build

Needs JDK 17 or newer and the Android SDK (platform 36).

```bash
./gradlew :app:assembleDevLibreDebug
./gradlew :app:testDevLibreDebugUnitTest
```

`libre` builds contain no Google code. `gms` builds do, and need an
`app/google-services.json` from a Firebase project of your own.

The native libraries and Kotlin bindings in `library/` come from `build-android.sh` in
[mobile-sdk](https://github.com/pingolindev/mobile-sdk-public).

## Contributing and security

One snapshot per release, tagged with its version. Development happens
elsewhere, so there are no pull requests or issues here.

Report security problems to **security@mail.pingolin.com**, not in public.

## Licence

GNU General Public License, version 3 or later: [LICENSE](LICENSE). Bundled
components have their own: [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

The Pingolin name and logos are trademarks of Pingolin LLC, not covered by the
licence. A modified version you distribute must not use them.
