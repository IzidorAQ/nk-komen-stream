# NK Komen Stream

Android aplikacija (Pixel 10 Pro XL) za prenos nogometnih tekem NK Komen v živo na YouTube.

## Namestitev na telefon
1. Na telefonu odpri GitHub (aplikacija ali brskalnik, prijavljen) → ta repozitorij → **Releases → "zadnja"**.
2. Prenesi `nk-komen-stream.apk` in ga odpri. Ob prvi namestitvi dovoli "Namesti neznane aplikacije" za brskalnik/GitHub.
3. Nove različice se zgradijo samodejno ob vsaki spremembi kode; namestiš jih čez staro (nastavitve ostanejo).

## Priprava YouTube
- YouTube Studio → Ustvari → Prenos v živo → **Pretok** → kopiraj *ključ pretoka* v Nastavitve aplikacije.
- V nastavitvah prenosa **izklopi "Samodejni zagon" in "Samodejna ustavitev" (Auto-start / Auto-stop)**, da dogodek ob izpadu povezave ostane odprt.

## Stanje
- [x] Faza 1: kamera, gladek zoom (ščip + gumbi z nastavljivo hitrostjo), RTMP na YouTube, 720p–4K, 30/60 fps, adaptivni bitrate, samodejno ponovno povezovanje
- [x] Faza 1b: nov upravljalnik zooma in diagnostika telefota (glej spodaj) – čaka na preizkus na telefonu
- [ ] Faza 2: lokalno snemanje kot rezerva, prikaz temperature/baterije, RTMPS
- [ ] Faza 3: urejevalnik overlayev + web overlay (repozitorij Overlay)
- [ ] Faza 4: SRT oddajanje v OBS (več kamer)
- [ ] Faza 5: samodejni zoom (zaznava žoge)

## Zoom (faza 1b)
Desni rob zaslona, za palec desne roke:
- **1x** (zgoraj) in **5x** (spodaj) zumirata zvezno s hitrostjo iz drsnika »Hitrost zooma«.
- Med njima **kolo**: poteg gor = približaj, dol = oddalji. Kolo nima konca, zoom se ustavi le na min/max (rahel odboj). Ob spustu se zoom ustavi takoj (brez vztrajnosti). Rahel klik vsakih 0,1x, močnejši ob 1x in ob točki telefota. Občutljivost: Nastavitve → »Občutljivost kolesa«.
- Ščip z dvema prstoma deluje kot prej.
- Zgoraj na sredini: trenutni zoom in aktivna leča, npr. `4,8x · GLAVNA` / `5,0x · TELE`.

### Telefoto in diagnostika
- Aplikacija uporablja logično zadnjo kamero (kamera sama izbira širokokotno/glavno/telefoto lečo glede na zoom). Zoom in diagnostika gresta mimo RootEncoderja neposredno na Camera2 sejo (`CameraControl.kt`), ker knjižnica ne posreduje rezultatov zajema.
- Levo pod statusom je **diagnostika**: aktivna fizična kamera, zahtevan/dejanski zoom, razpon, način in stanje AF, razdalja ostrenja (in najmanjša za to lečo), ISO in čas osvetlitve, izračunana in naučena točka telefota. **Dotik = ponovno izostri.** Izklop: Nastavitve → »Diagnostika kamere na zaslonu«.
- V logcat (`adb logcat -s NKKamera`) se ob zagonu izpišejo vse kamere, fizični ID-ji, goriščnice, velikosti senzorjev, razpon `CONTROL_ZOOM_RATIO` in najmanjša razdalja ostrenja; ob vsakem preklopu leče pa ratio, pri katerem se je zgodil.
- **Gumb 5x** zumira do točke, kjer telefoto snema brez digitalnega zooma, izračunane iz goriščnic in velikosti senzorjev (referenca 1x = glavna leča, tj. fizična kamera z največjim senzorjem). Če kamera tam še ne preklopi, počaka 0,7 s in nato počasi nadaljuje (največ +15 %), dokler ne izbere telefota. Ob vsakem preklopu na telefoto se sproži ponovno ostrenje (AF trigger), nato se nadaljuje neprekinjen AF.
- Diagnostika pokaže tudi izračunani »x« vsake leče in zadnji opaženi preklop (smer ↑/↓). Pri hitrem zumiranju kamera preklopi z zamikom, zato se točka preklopa ne »uči« več samodejno.
- Če telefoto v šibki svetlobi ali na kratki razdalji ne preklopi (kamera ostane na glavni leči z digitalnim zoomom), to pokaže diagnostika; naslednji korak bi bil neposredno odpiranje fizične telefoto kamere.

## Gradnja
GitHub Actions zgradi APK ob vsakem pushu na `main` in na veje `claude/**`. Izdaja »zadnja« (za namestitev na telefon) se objavi samo iz `main`; za druge veje je APK v artefaktih zagona.
