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
- [x] Faza 1: kamera, gladek zoom (ščip + gumbi 0,5/1/2/3/5x z nastavljivo hitrostjo), RTMP na YouTube, 720p–4K, 30/60 fps, adaptivni bitrate, samodejno ponovno povezovanje
- [ ] Faza 2: lokalno snemanje kot rezerva, prikaz temperature/baterije, RTMPS
- [ ] Faza 3: urejevalnik overlayev + web overlay (repozitorij Overlay)
- [ ] Faza 4: SRT oddajanje v OBS (več kamer)
- [ ] Faza 5: samodejni zoom (zaznava žoge)
