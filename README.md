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
- [x] Faza 2: lokalno snemanje kot rezerva, prikaz temperature/baterije, RTMPS (glej spodaj) – čaka na preizkus na telefonu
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
- **Gumb 5x** zvezno zumira do **4,83x** – izmerjene točke, kjer Pixel 10 Pro XL pri dobri svetlobi preklopi na telefoto (v obe smeri pri 4,8x). Ob preklopu na telefoto se sproži ponovno ostrenje (AF trigger), nato se nadaljuje neprekinjen AF.
- **Šibka svetloba:** kamera namerno ostane na glavni leči (večji senzor, manj šuma) do ~9x; pri zmanjševanju nato telefoto obdrži do 4,8x. Gumb 5x se tudi takrat ustavi pri 4,83x in pokaže obvestilo »TELE ni na voljo (šibka svetloba)«.
- Diagnostika pokaže izračunani »x« vsake leče (iz goriščnic in senzorjev; 1x = leča z največjim senzorjem) in zadnji opaženi preklop (smer ↑/↓).
- Odprto: če se bo na večernih tekmah izkazalo, da je telefoto (kljub šumu) boljši od povečane glavne leče med 4,8x in 9x, je naslednji korak neposredno odpiranje fizične telefoto kamere (večja predelava, lasten vir kamere za RootEncoder).

## Rezervni posnetek, stanje telefona, RTMPS (faza 2)
- **Lokalni posnetek** se začne in konča samodejno skupaj s prenosom (izklop v Nastavitvah). Shrani se kot ena MP4 datoteka v **Galerija → Movies/NK Komen** (`NK_Komen_LLLL-MM-DD_HH-MM-SS.mp4`). Med kratkimi izpadi povezave snemanje teče naprej.
- **Kakovost posnetka** (Nastavitve): *Samodejno* = stopnjo višje od prenosa (pri prenosu 4K enako kot prenos), *Enako kot prenos* ali fiksno 720p/1080p/1440p/4K. Pri drugačni ločljivosti ima posnetek svoj kodirnik, zato ga prilagodljiv bitrate prenosa ne poslabša. Če telefon dveh kodirnikov ne zmore, aplikacija samodejno snema v kakovosti prenosa in to pove.
- ⚠️ Če se aplikacija sesuje ali telefon ugasne med snemanjem, je MP4 neberljiv (ena datoteka, brez delitve). Neuspel posnetek Android po 7 dneh sam izbriše.
- **Stanje telefona** (pod statusom): baterija in polnjenje, temperatura baterije, toplotno stanje sistema (normalno / toplo / vroče / PREGRETO …), čas snemanja in prost prostor z oceno, za koliko ur snemanja zadošča. Oranžno = opozorilo, rdeče = ukrepaj; ob pregretju se pokaže obvestilo.
- **RTMPS**: privzeto vklopljeno – YouTube strežnik se samodejno uporabi kot `rtmps://a.rtmps.youtube.com:443/live2` (🔒 v statusu). Za lastne strežnike se uporabi naslov, kot je vpisan.

## Gradnja
GitHub Actions zgradi APK ob vsakem pushu na `main` in na veje `claude/**`. Izdaja »zadnja« (za namestitev na telefon) se objavi samo iz `main`; za druge veje je APK v artefaktih zagona.
