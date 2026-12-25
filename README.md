# NK Komen Stream

Android aplikacija (Pixel 10 Pro XL) za prenos nogometnih tekem NK Komen v živo na YouTube.

## Namestitev na telefon
1. Na telefonu odpri GitHub (aplikacija ali brskalnik, prijavljen) → ta repozitorij → **Releases → "zadnja"**.
2. Prenesi `nk-komen-stream.apk` in ga odpri. Ob prvi namestitvi dovoli "Namesti neznane aplikacije" za brskalnik/GitHub.
3. Nove različice se zgradijo samodejno ob vsaki spremembi kode; namestiš jih čez staro (nastavitve ostanejo).

## Priprava YouTube
- **Priporočeno:** dogodke ustvarjaj v aplikaciji (gumb *Dogodek*, glej »YouTube dogodki«) – nastavitve so pravilne samodejno.
- **Ročno (brez dogodka):** YouTube Studio (studio.youtube.com) → Ustvari → Prenos v živo → zavihek **Pretok** → kopiraj *ključ pretoka* v Nastavitve aplikacije. V istem zavihku pod *Nastavitve pretoka → Dodatne nastavitve* **vklopi samodejni zagon** in **izklopi samodejno ustavitev** (da izpad povezave ne konča prenosa). Na koncu tekme prenos zaključi v Studiu s »Končaj prenos«.

## Stanje
- [x] Faza 1: kamera, gladek zoom (ščip + gumbi z nastavljivo hitrostjo), RTMP na YouTube, 720p–4K, 30/60 fps, adaptivni bitrate, samodejno ponovno povezovanje
- [x] Faza 1b: nov upravljalnik zooma in diagnostika telefota (glej spodaj) – čaka na preizkus na telefonu
- [x] Faza 2: lokalno snemanje kot rezerva, prikaz temperature/baterije, RTMPS (glej spodaj) – čaka na preizkus na telefonu
- [x] Faza 3: YouTube dogodki prek API (ustvarjanje z vsemi nastavitvami, izbira dogodka za prenos, zaključek dogodka) – čaka na nastavitev Google Cloud in preizkus
- [x] Faza 4: grafika na prenosu (rezultat, ura, strelci, grb, slike, besedila), urejevalnik postavitve, povezava s spletnim overlayem (glej spodaj) – čaka na preizkus na telefonu
- [ ] Faza 5: SRT oddajanje v OBS (več kamer)
- [ ] Faza 6: samodejni zoom (zaznava žoge)

## Zoom (faza 1b)
Desni rob zaslona, za palec desne roke:
- **Gumbi nad in pod drsnikom** zumirajo zvezno s hitrostjo iz drsnika »Hitrost zooma«. Privzeto zgoraj **5x (telefoto), 2x, 1,8x**, spodaj **1,3x, 1,2x, 1x** (najvišja vrednost na vrhu, 1x na dnu). Spremeniš jih v Nastavitvah: vrednosti od zgoraj navzdol, ločene s presledkom, `T` = točka telefota tega telefona (npr. `T 2 1,8` in `1,3 1,2 1`). Gumba Dogodek in Nastavitve sta zato levo od stolpca za zoom.
- Med njima **drsnik** (kot »rocker« na kameri): palec na sredini = zoom miruje, gor = približuje, dol = oddaljuje; dlje od sredine = hitreje. Če palec med drsenjem zaide na gumbe, se zoom le še pospeši (gumb se ne sproži). Ob spustu se zoom takoj ustavi. Brez haptičnega odziva. Največjo hitrost (na robu drsnika) nastaviš v Nastavitvah.
- Ščip z dvema prstoma deluje kot prej.
- Zgoraj na sredini: trenutni zoom in aktivna leča, npr. `4,8x · GLAVNA` / `5,0x · TELE`.

### Telefoto in diagnostika
- Aplikacija uporablja logično zadnjo kamero (kamera sama izbira širokokotno/glavno/telefoto lečo glede na zoom). Zoom in diagnostika gresta mimo RootEncoderja neposredno na Camera2 sejo (`CameraControl.kt`), ker knjižnica ne posreduje rezultatov zajema.
- Levo pod statusom je **diagnostika**: aktivna fizična kamera, zahtevan/dejanski zoom, razpon, način in stanje AF, razdalja ostrenja (in najmanjša za to lečo), ISO in čas osvetlitve, izračunana in naučena točka telefota. **Dotik = ponovno izostri.** Izklop: Nastavitve → »Diagnostika kamere na zaslonu«.
- V logcat (`adb logcat -s NKKamera`) se ob zagonu izpišejo vse kamere, fizični ID-ji, goriščnice, velikosti senzorjev, razpon `CONTROL_ZOOM_RATIO` in najmanjša razdalja ostrenja; ob vsakem preklopu leče pa ratio, pri katerem se je zgodil.
- **Gumb 5x** zvezno zumira do **točke telefota**, ki je **nastavljiva za vsak telefon** (Nastavitve → »Gumb 5x – točka telefota«: počasi zumiraj, dokler se ne pokaže TELE, in pritisni »Trenutni zoom«). Prazno = samodejno: na Pixel 10 Pro (XL) izmerjenih 4,83x (preklop v obe smeri pri 4,8x), na drugih telefonih izračunano iz leč, sicer 5x. Napis na gumbu je zaokrožen (npr. 3x na telefonu s 3x telefotom). Ob preklopu na telefoto se sproži ponovno ostrenje (AF trigger), nato se nadaljuje neprekinjen AF.
- **Šibka svetloba:** kamera namerno ostane na glavni leči (večji senzor, manj šuma) do ~9x; pri zmanjševanju nato telefoto obdrži do 4,8x. Gumb 5x se tudi takrat ustavi na točki telefota in pokaže obvestilo »TELE ni na voljo (šibka svetloba)«.
- Diagnostika pokaže izračunani »x« vsake leče (iz goriščnic in senzorjev; 1x = leča z največjim senzorjem) in zadnji opaženi preklop (smer ↑/↓).
- Odprto: če se bo na večernih tekmah izkazalo, da je telefoto (kljub šumu) boljši od povečane glavne leče med 4,8x in 9x, je naslednji korak neposredno odpiranje fizične telefoto kamere (večja predelava, lasten vir kamere za RootEncoder).

## Rezervni posnetek, stanje telefona, RTMPS (faza 2)
- **Zvok:** mikrofon za video (`CAMCORDER`), 48 kHz stereo, 128 kb/s. Časovni žigi zvoka se računajo iz števila vzorcev (ne iz ure), kar odpravi pokanje zaradi nepravilnih razmikov med paketi. Če bi zvok med dolgim prenosom začel zamujati ali prehitevati sliko, v Nastavitvah izklopi »Gladek zvok«.
- **Lokalni posnetek** se začne in konča samodejno skupaj s prenosom (izklop v Nastavitvah). Shrani se kot ena MP4 datoteka v **Galerija → Movies/NK Komen** (`NK_Komen_LLLL-MM-DD_HH-MM-SS.mp4`). Med kratkimi izpadi povezave snemanje teče naprej.
- **Kakovost posnetka** (Nastavitve): *Samodejno* = stopnjo višje od prenosa (pri prenosu 4K enako kot prenos), *Enako kot prenos* ali fiksno 720p/1080p/1440p/4K. Pri drugačni ločljivosti ima posnetek svoj kodirnik, zato ga prilagodljiv bitrate prenosa ne poslabša. Če telefon dveh kodirnikov ne zmore, aplikacija samodejno snema v kakovosti prenosa in to pove.
- ⚠️ Če se aplikacija sesuje ali telefon ugasne med snemanjem, je MP4 neberljiv (ena datoteka, brez delitve). Neuspel posnetek Android po 7 dneh sam izbriše.
- **Stanje telefona** (pod statusom): baterija in polnjenje, temperatura baterije, toplotno stanje sistema (normalno / toplo / vroče / PREGRETO …), čas snemanja in prost prostor z oceno, za koliko ur snemanja zadošča. Oranžno = opozorilo, rdeče = ukrepaj; ob pregretju se pokaže obvestilo.
- **RTMPS**: privzeto vklopljeno – YouTube strežnik se samodejno uporabi kot `rtmps://a.rtmps.youtube.com:443/live2` (🔒 v statusu). Za lastne strežnike se uporabi naslov, kot je vpisan.

## YouTube dogodki (faza 3)
Gumb **Dogodek** (zgoraj desno) odpre seznam napovedanih in aktivnih dogodkov na tvojem kanalu.
- **+ NOV DOGODEK** – naslov se sestavi sam, npr. `Komen : Košana | 13. krog, Primorska članska liga 2026/27 | 29.11.2026`:
  - gumb **Komen DOMA ⇄ V GOSTEH** zamenja vrstni red ekip;
  - **tekmovanje** (npr. *Primorska članska liga 2026/27*, *Liga MNZ Koper U-13 B 2026/27*): hitri gumbi z že uporabljenimi ali vnos s samodokončanjem. Ob izbiri tekmovanja se nastavijo njegov naslednji krog, zadnja ura, predvajalni seznam in nasprotniki iz tega tekmovanja;
  - **nasprotnik**: hitri gumbi z nasprotniki izbranega tekmovanja (dolg pritisk = odstrani) ali vnos s samodokončanjem;
  - **krog**: samodejno naslednji za izbrano tekmovanje, gumba −/+, »brez kroga« ali besedilo (npr. *Polfinale*);
  - **datum**: gumbi Danes / Jutri / Sob / Ned ali koledar; **ura** si zapomni zadnjo;
  - naslov je predogled, ki ga lahko ročno popraviš; **Uredi predlogo naslova** spremeni obliko (oznake `{doma} {gostje} {ekipa} {nasprotnik} {krog} {tekmovanje} {datum} {ura}`; prazna polja se izpustijo z ločilom) in ime ekipe.
- **Zgodovina s kanala**: ob odprtju seznama dogodkov (in z *Osveži*) aplikacija prebere naslove vseh prenosov na kanalu in iz njih sestavi tekmovanja, nasprotnike po tekmovanjih, zadnji krog, običajno uro in predvajalni seznam za vsako tekmovanje. Tako imajo vsi telefoni in uporabniki enake predloge, tudi za dogodke, ustvarjene ročno v Studiu. Upoštevajo se naslovi v obliki predloge (npr. `Komen : Košana | 13. krog, Primorska članska liga 2026/27 | 29.11.2026`, krog je lahko izpuščen); ostali se preskočijo.
- Ostale nastavitve dogodka: opis (iz predloge), thumbnail (slika se obreže na 1280×720), zasebnost, kategorija (privzeto Šport), zamik (normalen / nizek / zelo nizek), oznake, predvajalni seznam, DVR, »namenjeno otrokom«. Nastavitve se shranijo kot privzete za naslednjič.
- Dogodek se ustvari s **samodejnim zagonom** (gre v živo, ko pritisneš ZAČNI PRENOS) in **brez samodejne ustavitve** (izpad povezave ga ne konča).
- **Dotik na dogodek** → *Izberi za prenos* (aplikacija ga poveže s svojim pretokom »NK Komen Stream (aplikacija)«, ki ga ustvari ob prvi uporabi, s spremenljivo ločljivostjo do 4K), *Odpri v Studiu*, *Odpri na YouTubu*, *Izbriši*.
- Ob **USTAVI** aplikacija vpraša, ali naj dogodek zaključi na YouTubu (ali le prekine, da lahko nadaljuješ).
- *Brez dogodka* = prenos z ročnim ključem iz Nastavitev (kot prej).
- **Ni mogoče prek API:** monetizacija (velja privzeta nastavitev kanala v Studiu), kartice in zaključni zasloni. Thumbnail zahteva preverjen kanal.
- Zelo nizek zamik ne podpira 1440p/4K – za 4K izberi normalen zamik.

### Enkratna nastavitev Google Cloud (≈15 min, na računalniku)
1. Odpri <https://console.cloud.google.com/> (prijavljen z Google računom, ki upravlja YouTube kanal) → zgoraj **Izberi projekt → Nov projekt**, ime npr. `NK Komen Stream` → Ustvari.
2. **APIs & Services → Library** → poišči **YouTube Data API v3** → **Enable**.
3. **APIs & Services → OAuth consent screen** (ali *Google Auth Platform → Branding*): tip **External**, ime aplikacije `NK Komen Stream`, tvoj e-naslov kot podporni in kontaktni → shrani. Pod **Audience** klikni **Publish app** (»In production«). Preverjanja ni treba oddati – ob prijavi bo Google pokazal opozorilo »Google te aplikacije ni preveril«: klikni *Napredno → Nadaljuj*. (Če ostane v načinu *Testing*, prijava poteče vsakih 7 dni.)
4. **APIs & Services → Credentials → Create credentials → OAuth client ID** → tip **Android**:
   - Package name: `si.nkkomen.stream`
   - SHA-1: `AC:CF:7C:24:C5:00:E1:57:21:76:CF:9D:0D:24:91:AE:FC:B6:0D:0A`
   → Create. (Ničesar ni treba kopirati v aplikacijo.)
5. V aplikaciji: **Dogodek → Osveži** → izberi Google račun in YouTube kanal → potrdi dostop.

### Objava aplikacije (da prijava ne poteče vsakih 7 dni)
Domača stran in politika zasebnosti sta na spletni strani kluba (repozitorij `nk-komen`, `site/src/stream-app.ts`):
- domača stran: <https://nkkomen.si/stream>
- politika zasebnosti: <https://nkkomen.si/stream/zasebnost>

1. V repozitoriju `nk-komen` zaženi **Actions → Postavitev → production**, da sta strani objavljeni (preveri, da se odpreta).
2. Google Cloud → **Google Auth Platform → Branding**: *Application home page* = domača stran, *Application privacy policy link* = politika zasebnosti; pod *Authorised domains* dodaj `nkkomen.si`. **Logotipa ne nalagaj** (sproži obvezno preverjanje). → Save.
3. **Audience → Publish app** → potrdi (»In production«). Preverjanja ni treba oddati.

Dnevna omejitev API je 10.000 enot (ustvarjanje dogodka ≈ 150–200), kar zadošča za več dogodkov na dan.

## Grafika na prenosu (faza 4)
Vklopi z gumbom **Grafika: vklopi** spodaj desno. Grafika je v predogledu, prenosu in posnetku; gumbov na zaslonu gledalci ne vidijo. Videz table in pravila ure so enaka kot v repozitoriju Overlay.
- **Med tekmo:** `+ EKIPA` = gol (minuta se vpiše sama), srednji gumb = naslednji korak (*Začni 1. polčas*, *Konec 1. polčasa* …), **↶** razveljavi zadnji ukaz. Rezultat in ura preživita zaprtje aplikacije.
- **Več:** popravek in ustavitev ure, sodniški dodatek, goli (strelec, minuta, 11 m, avtogol, izbris), ekipi in barvi dresov, dolžina polčasa (zapomni si jo za tekmovanje), nova tekma, izklop.
- **Ekipi iz dogodka:** ob izbiri YouTube dogodka se tabla sama pripravi iz naslova. Če se prejšnja tekma na tabli še igra, ostane, dokler ne izbereš *Nova tekma*.
- **Uredi postavitev:** povleci element, ščip ali −/+ za velikost, *Skrij/Prikaži*, *+ Slika* (npr. sponzor, PNG s prosojnostjo), *+ Besedilo*, *Ponastavi*. Slike dodaj pred prenosom, ker galerija ustavi kamero. Postavitev se shrani na telefonu.
- **Vir rezultata:** prazno = vodi ta telefon. Naslov spletnega overlaya (`https://….onrender.com`) = rezultat, uro in strelce vodi druga oseba v `/admin`, ta telefon jih bere vsako sekundo. Ob izpadu povezave ostane zadnje stanje, ura teče naprej.
- Koda: `Match.kt` (logika, testi v `app/src/test`), `OverlayRenderer.kt` (izris), `OverlayFilter.kt` (en GL-filter za vso grafiko).

## Preizkus internetne povezave
**Nastavitve → Preveri internet in priporoči kakovost.** Približno 15 sekund meri hitrost nalaganja (ena povezava, kot pri prenosu; do 75 MB podatkov) in predlaga ločljivost ter sličice; *Uporabi priporočilo* ju izbere, potrdiš s *Shrani*. Med prenosom meritev ni mogoča.
- Odloča **stabilna** hitrost (najslabše tri zaporedne sekunde, ne povprečje) s 30 % rezerve: 720p ≥ 6,0 · 1080p ≥ 11,9 · 1440p ≥ 21,0 · 4K ≥ 39,2 Mb/s. 60 fps predlaga le ob dvakratni rezervi, pri 4K nikoli (segrevanje). Pod 3 Mb/s prenos odsvetuje.
- Meri do strežnika Cloudflare (`speed.cloudflare.com`), kamor gredo samo naključni podatki; pot do YouTuba je lahko nekoliko drugačna. Koda: `SpeedTest.kt`.

## Gradnja
GitHub Actions zgradi APK ob vsakem pushu na `main` in na veje `claude/**`. Izdaja »zadnja« (za namestitev na telefon) se objavi samo iz `main`; za druge veje je APK v artefaktih zagona.
