# Navodila za Claude

Projekt: nativna Android aplikacija (Kotlin, XML views) za prenos tekem NK Komen na YouTube s telefona Pixel 10 Pro XL. Uporabnik govori slovensko; UI je v slovenščini, ležeč način, veliki gumbi.

- Oddajanje in kamera: RootEncoder (`com.github.pedroSG94.RootEncoder:library`, jitpack), razred `RtmpCamera2` + `OpenGlView`.
- Gladek zoom: `SmoothZoom.kt` (logaritemska animacija prek Choreographer).
- Gradnja: brez Gradle wrapperja; GitHub Actions (`.github/workflows/build.yml`) zgradi debug APK in ga objavi kot izdajo "zadnja". Lokalno okolje morda nima dostopa do Maven/Google, zato preverjaj gradnjo prek Actions.
- `app/debug.keystore` je namerno v repozitoriju (fiksen podpis, da se APK posodablja).

Načrt faz je v README.md. Delaj po eno fazo naenkrat.
