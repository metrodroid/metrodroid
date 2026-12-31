# AGENTS.md — Metrodroid / RicaricaMi (2024) su MIFARE Ultralight EV1

> Documento di lavoro per agenti (e umani) che operano su questo checkout.
> Descrive la struttura del progetto e, in dettaglio, la parte
> **RicaricaMi 2024 / biglietti MIFARE Ultralight EV1**.
> Aggiornarlo a ogni modifica sostanziale del supporto RicaricaMi.
> Ultima analisi: branch `ricaricami-ultralight-ev1`.

## 1. Identità del repo

| Voce | Valore |
|---|---|
| Progetto | Metrodroid (fork di Farebot) — lettura NFC di carte di trasporto |
| Versione app | 3.1.0 (`README.md`, bump `04a603ba6`) |
| Linguaggi | Kotlin (multiplatform), Java/Groovy per la build, C++/Obj-C solo in `native/` (iOS) |
| Stack build | Kotlin 2.0.0, AGP 8.12.0, Android SDK 36, minSdk 16, Java 17 in CI, Gradle wrapper in radice |
| Branch corrente | `ricaricami-ultralight-ev1` (HEAD = `origin/ricaricami-ultralight-ev1`, tracking `origin/master` come base) |
| Diff vs `origin/master` | 12 file, ~934 inserzioni: solo la parte RicaricaMi 2024 + supporto EV1 generico + workflow release |
| Sottomoduli | `third_party/{vpereira_bilhete, material-design-icons/icons, ovc-tools, RejsekortReader, protobuf, kotlin-pcsc}` (vedi `.gitmodules`) |
| File non tracciati | `Dumps2.xlsm` in radice: foglio con i dump reali usati per la decodifica. **Non committare alla cieca**: contiene UID veri. `.claude/`, `.gemini/`, `.mcp.json`, `.envrc` in `git status` sono artefatti locali, ignorarli |

### Commit rilevanti del branch (ordine cronologico)

| Commit | Contenuto |
|---|---|
| `8a610a989` | Skeleton `Ricaricami2004UltralightTransitFactory` (Ultralight EV1) |
| `6aac9e682` | Fixture JSON dei dump (poi rimossa, vedi sotto) |
| `f5526ce70` | Registrazione factory in `UltralightTransitRegistry` |
| `00193b548` | Stringhe `strings_ricaricami.xml` (poi spostate in `strings.xml`) |
| `e0a84b74f` | Test `Ricaricami2004Test` |
| `2125b6000` | Rework completo: la prima versione non compilava (vedi §10) |
| `6d17896a1` | Lettura contatori one-way EV1 + decodifica validazioni |
| `128ce2890`, `5008fb361` | Aggiornamento puntatori sottomoduli (`ovc-tools`, `vpereira_bilhete`, `RejsekortReader`) |
| `d4bf570f7` | "MFU ev1 update": rifinitura factory/tap/test, nomi tariffe e stazioni |
| `8f7b2fa88` | `.github/workflows/release.yml`: build+release APK/AAB su tag `v*` |

Riferimenti esterni citati nel codice: issue
<https://github.com/metrodroid/metrodroid/issues/875> (dump `atm3.txt` =
carta appena caricata, `trenoricaricato.txt` = carta validata e ricaricata).

## 2. Struttura del progetto

```
build.gradle              # build Android+KMP, versioni, task jacoco/localize, tutto in radice
settings.gradle           # moduli: root + :lintchecks + :leaflet + :material-design-icons + :jvmcli + :proto
gradlew / gradle/         # wrapper e plugin
buildSrc/                 # LocalizeGenerator: genera R.* da src/androidMain/res/values/strings.xml
src/
  commonMain/kotlin/au/id/micolous/metrodroid/
    card/                 # protocolli fisici: classic, desfire, ultralight, felica, iso7816,
                          #   nfcv, calypso, cepas, emv... + CardProtocol/CardTransceiver comuni
    transit/              # un package per sistema di trasporto (~70): parser/dati per agenzia
      ricaricami/         # <-- FOCUS: vecchio RicaricaMi Classic + nuovo RicaricaMi 2024 EV1
      ultralight...       #   (nessun package: le factory Ultralight stanno in transit/<sistema>)
    multi/                # astrazioni KMP: R, Localizer, Parcelize, Log (shim Android/iOS/JVM)
    ui/                   # ListItem, HeaderListItem...: modello della schermata dettaglio carta
    serializers/ util/ key/ time/
  androidMain/            # codice Android + res/values/strings.xml (unica fonte stringhe, vedi §10)
  main/                   # vecchie sorgenti Android (Java) ereditate da Farebot
  iOSMain/ iOSTest/       # target iOS (KMP)
  jvmCliMain/ jvmCommonMain/ jvmCliTest/  # CLI JVM per leggere carte via PC/SC (kotlin-pcsc)
  commonTest/ androidUnitTest/ androidCommonTest/ androidInstrumentedTest/ dev/
    assets/               # fixture dump serializzati per i test (farebot/, mfu/, parsed/...)
cardimages/{svg,android/drawable,android/drawable-hdpi}/  # immagini carte -> R.drawable generati in build
data/<sistema>/           # DB fermate (sqlite) per lookup stazioni, generati da Makefile
proto/                    # definizioni protobuf (modulo :proto)
lintchecks/               # lint custom
jvmcli/                   # modulo Gradle CLI desktop
native/metrodroid/        # progetto Xcode iOS
third_party/              # leaflet (mappa), kotlin-pcsc (incluso via includeBuild), sottomoduli git
docs/ .github/workflows/ fastlane/ stops-dot-farebot-m/ extra/ mdst/
```

Punti architetturali che contano per il lavoro futuro:

- **Kotlin Multiplatform**: il codice di parsing sta in `commonMain` e deve
  compilare per Android, JVM (CLI) e iOS/Native. Niente API `java.*` lì dentro.
- **Pattern factory**: per ogni tecnologia esiste un registry
  (es. `UltralightTransitRegistry.allFactories`, lista **ordinata**: il primo
  `check()` che risponde vince). Ogni agenzia ha una `*TransitFactory`
  (`check` + `parseTransitIdentity` + `parseTransitData`) e una
  `*TransitData` (`@Parcelize`, estende `TransitData`).
- **UI generica**: `TransitData.info: List<ListItemInterface>` alimenta la
  schermata in `ui/`. Non esiste UI specifica per RicaricaMi: si aggiungono
  voci in `extraInfo`.
- **Localizzazione generata**: `LocalizeGenerator` (in `buildSrc`) legge
  **solo** `src/androidMain/res/values/strings.xml` e i drawable in
  `cardimages/android/drawable*` per generare la classe `R` multipiattaforma.
- **Serializzazione dump**: `UltralightCard` è `@Serializable`
  (`kotlinx-serialization`); i dump vecchi e nuovi devono continuare a
  deserializzarsi (campi nuovi con default).

## 3. Flusso di lettura di una carta Ultralight (generico)

```
NFC tag (AndroidPacsc / PC-SC in jvmcli)
  -> UltralightCardReader.dumpTag(PageReader)          card/ultralight/UltralightCardReader.kt
       1. UltralightProtocol.getCardType()
            - GET_VERSION (0x60): se risponde -> UltralightTypeRaw(versionCmd)
              byte 6 = 0x0E -> EV1_MF0UL21 (41 pagine), 0x0B -> EV1_MF0UL11 (20)
            - altrimenti AUTH_1 (0x1A) -> Ultralight C (MF0ICU2) o MF0ICU1 (16 pagine)
       2. Lettura pagine a blocchi di 4 (READ 0x30), pagina per pagina;
          pagina illeggibile -> UltralightPage.unauthorized()
       3. Solo se GET_VERSION ha risposto: GET_COUNTER (0x39) per contatori 0-2
  -> UltralightCard(cardModel, pages, cardRawModel, counters)
  -> parseTransitIdentity()/parseTransitData()
       -> UltralightCard.findTransitFactory(): itera UltralightTransitRegistry,
          primo check() == true vince (eccezioni IndexOutOfBounds/Unauthorized = "no")
  -> <Agenzia>TransitData.info -> schermata dettaglio
```

Tipi noti (`UltralightCard.UltralightType.pageCount`): `MF0ICU1`=16,
`MF0ICU2`=44, `EV1_MF0UL11`=20, **`EV1_MF0UL21`=41 (RicaricaMi 2024)**,
`NTAG213/215/216`=45/135/231, `UNKNOWN`=-1 (dumpTag ritorna null).

## 4. FOCUS — RicaricaMi (2024): cosa è

- Biglietto ricaricabile ATM (Azienda Trasporti Milanesi, Milano), redesign 2024.
- Hardware: **MIFARE Ultralight EV1 MF0UL21 (41 pagine da 4 byte)**.
- Nome visualizzato: `"RicaricaMi (2024)"` (costante `NAME`).
  Gli identificatori nel codice usano invece **`2004`**
  (`Ricaricami2004*`, stringhe `ricaricami2004_*`): è il nome storico del
  lavoro, non l'anno. Non rinominare senza migrazione di serializzazione.
- **Non esiste documentazione pubblica del formato**: tutto ciò che segue è
  ricavato da diff evento-per-evento dei dump in `Dumps2.xlsm`
  (Ticket 1–10: acquisti, corse, ricariche, feb–mag 2025) e dai dump
  dell'issue #875. La fonte autorevole è il KDoc in testa a
  `Ricaricami2004UltralightTransitFactory.kt` — tenerlo aggiornato.
- Stato UX: `Reason.MORE_RESEARCH_NEEDED` (via `SerialOnlyTransitData`):
  la carta è leggibile senza autenticazione (AUTH0 = 0x00) ma i dati
  contratto sono protetti da MAC e in gran parte non decodificati;
  l'app mostra valori decodificati + hex grezzo delle aree ignote.

### 4.1 File coinvolti (tutti e soli questi, oltre ai generici del §5)

| File | Ruolo |
|---|---|
| `src/commonMain/kotlin/.../transit/ricaricami/Ricaricami2004UltralightTransitFactory.kt` | `Ricaricami2004UltralightTransitData` (dati+UI) e `Ricaricami2004UltralightTransitFactory` (check/parse, layout, tariffe, stazioni) |
| `src/commonMain/kotlin/.../transit/ricaricami/Ricaricami2004Tap.kt` | Decodifica di una validazione (slot log A/B) |
| `src/commonTest/kotlin/.../transit/ricaricami/Ricaricami2004Test.kt` | 9 test su 4 dump reali inline (vedi §8) |
| `src/commonMain/kotlin/.../card/ultralight/UltralightTransitRegistry.kt:33` | Registrazione factory, **prima** di `NdefUltralightTransitFactory`, dopo `HSLUltralightTransitFactory` |
| `src/androidMain/res/values/strings.xml:2627-2642` | Stringhe `ricaricami2004_*` (rides, block, counter, ticket type, taps, tipi tap) |
| `cardimages/android/drawable-hdpi/ricaricami.jpeg` | Immagine carta (`R.drawable.ricaricami`, già esistente per il vecchio Classic) |

### 4.2 Riconoscimento — `check(card)`

```kotlin
page(4) primi 2 byte == 0x8608            // marker operatore ATM, costante su tutte le carte viste
&& page(36) byte 3 == 0xBD                // byte CHK della dynamic configuration (MF0UL21)
```
Protetto: `IndexOutOfBoundsException` (carte più corte, MF0ICU1 ha 16 pagine)
e `UnauthorizedException` → `false`. La stessa difesa serve in ogni
`getPage()`/`readPages()` del parser (pattern `try/catch -> null`).

### 4.3 Layout memoria MF0UL21 osservato (41 pagine)

| Pagine | Contenuto | Note |
|---|---|---|
| 0–1 | UID ISO 14443 (7 byte) | 3 byte pag.0 + 4 byte pag.1 = `serialNumber` |
| 2 | UID residuo + BCC | `32480000` in tutti i dump; non esposto |
| 3 | OTP | vuoto in tutti i dump |
| 4 | `86080000` | marker ATM (base del `check()`) |
| 5 | vuoto | |
| 6 | MAC slot log A | riscritto a ogni validazione |
| 7 | MAC slot log B | riscritto a ogni validazione |
| 8 | vuoto su singolo, ≠0 su carnet | significato ignoto |
| 9 | dato per-carta (4 byte) | es. `CEEDBD7F`; significato ignoto, mostrato come "Card data (page 9)" |
| 10–14 | **Contract area X** (slot 2) | header `38071203`, 20 byte MAC-protetti; scritta all'acquisto carnet e alle ricariche alterne, insieme a pag. 8 |
| 15–16 | vuote | |
| 17–21 | **Contract area Y** (slot 1) | header `38071203`, 20 byte MAC-protetti; scritta all'acquisto singolo e alle ricariche alterne (in pratica cambiano pag. 19–21, insieme a pag. 9) |
| 22–23 | vuote | |
| 24–26 | **Log slot A**: MAC è pag.6; poi timestamp/evento/info | alternati con slot B |
| 27–29 | vuote, eccetto pag.29 | pag.29 = byte di stato: `0` dopo acquisto/ricariche dei singoli, `1` dopo la scrittura successiva dello slot A; sul carnet resta `0` per tutto il primo blocco (stato, non contatore) |
| 30–32 | **Log slot B**: MAC è pag.7; poi timestamp/evento/info | |
| 33–34 | vuote | |
| 35 | byte di stato `00000000/00000001` | **non** è fisso per tipo: cambia in alcune ricariche e alla prima scansione dopo una ricarica (Ticket 9 ev. 8 e 14, Ticket 10 ev. 23) |
| 36 | dynamic configuration | ultimo byte `0xBD` = CHK (base del `check()`) |
| 37 | configuration `000000FF` | AUTH0 è il **primo** byte (0x00 ⇒ lettura pubblica); `0xFF` è l'ultimo byte pagina, non AUTH0 |
| 38–40 | configuration / PWD / PACK | non letti (`00050000 00000000 00000000` nei dump) |

### 4.4 Contatori one-way EV1 (il cuore del supporto 2024)

Lettura lato reader (§5): `GET_COUNTER 0x39 n`, risposta 4 byte
(3 byte contatore LSB-first + 1 byte tearing/PACK). Costruiti in
`UltralightCardReader` come `List<Int?>` **posizionale**: `null` = lettura
fallita, gli indici non scalano mai. Carte pre-EV1/dump vecchi: lista vuota.

| Contatore | Significato decodificato | Uso nel codice |
|---|---|---|
| 0, 16 bit bassi | **complemento** delle corse rimaste del blocco corrente: `rides = 65535 - (c0 & 0xFFFF)` | `ridesOf()`; se `null` o `(c0&0xFFFF)==0` (cancellato) → `rides = null` (mai 65535) |
| 0, 16 bit alti | blocchi biglietto caricati: `block = c0 >>> 16`, sale a ogni ricarica | `blockOf()` |
| 1 | sempre 0 nei dump | non esposto in UI (solo in raw se qualche contatore è `null`) |
| 2 | contatore eventi: cresce di 256/512/768 per evento (valori visti: 1792, 2816, 13312) | `eventCounter`, mostrato grezzo ("Event counter (raw)"), semantica ignota |

Esempi dai test: singolo usato `c0=131071 (0x1FFFF)` → rides 0, block 1;
carnet ricaricato `c0=262133 (0x3FFF5)` → rides 10, block 3.

### 4.5 Contract slot e tariffe

- Header primo word dei 5 word (20 byte): `0x38071203` (`CONTRACT_HEADER`).
- Le ricariche **alternano** le due aree: X = pag. 8 + 10–14 (+ azzera/specchia
  lo slot log A), Y = pag. 9 + 19–21 (+ riscrive/azzera lo slot log B).
  Eccezione: la ricarica carnet `x10` scrive l'area Y ma azzera lo slot A.
- `contractDescriptor` = 4° word (byte 12..15) dell'area attiva. Per scegliere
  l'area attiva: il 3° word (primo byte a offset 8, pag. 19/12) è un byte di
  sequenza globale che avanza di `0x10` (mod 256) a ogni scrittura; l'area con
  sequenza esattamente `0x10` avanti è quella scritta per ultima. Fallback:
  slot 2 se presente (copre la ricarica `x10`, dove il salto non è un passo
  singolo: il Ticket 10 ev. 22+ è l'unico disallineamento noto su 92 istantanee).
- Il descrittore **non è un ID tariffa statico**: il suo 3° byte segue la
  sequenza `EC02 → FC02 → 0C02` a ogni ricarica dei singoli. Valori con nome
  (mappa `TARIFFS`, tutto il resto = hex grezzo, mai indovinare):

| Descrittore | Nome mostrato |
|---|---|
| `0xF923EC02` | `Ordinario Mi1-Mi3 90 min` (singolo all'acquisto, in tutti i singoli visti) |
| `0xF9526C02` | `Carnet 10 corse (Mi1-Mi3)` (area X del carnet) |
| `0xF9525C02` | `Carnet 10 corse (Mi1-Mi3)` (area Y dopo la ricarica x10 del Ticket 10) |

- `0xF923EC04` (solo Ticket 7, "Trenord x metro" da distributore Trenord):
  nessun nome finché non è confermato da altri dump.

- Gli altri byte dei contract sono MAC-protetti e **non decodificati**:
  mostrati come hex dump "Contract 1/2 (pages …)".

### 4.6 Log validazioni — `Ricaricami2004Tap`

Due slot alternati A (pag. 6 + 24-26) e B (pag. 7 + 30-32). Slot vuoto se
timestamp ed evento sono entrambi zero. Struttura per evento:

| Pagina | Byte | Significato |
|---|---|---|
| timestamp (24/30) | byte 1-2 (bit 8..23) | word 16 bit: bit bassi 13 = `4 × minuti-dall-mezzanotte`; bit 13-15 = codice di stato per-validazione **irrisolto** (`stateCode`, solo diagnostico) |
| | byte 3 | reader: `0x04` = ATM (metro/Passante), `0x08` = Trenord (FS) |
| | byte 0 | status/MAC-correlato (`0xFB..0xFF`), non decodificato |
| evento (25/31) | byte 0 | tipo: `0x61` tap-in ATM, `0x62` tap-out ATM, `0x66` tap-in (di nuovo dopo uscita), `0xA1`/`0xA2` tap-in/out Trenord, `0xA6` scan extra Trenord |
| | byte 1-2 | costanti viste `0x58 0x20` |
| | byte 3 | codice stazione (ATM `0x3x`, Trenord `0x5x`) |
| info (26/32) | byte 0 = tipo evento, byte 2 ≈ `0x5C/0x9C/0x7C`, byte 3 = `0x40` | byte centrali per-reader, **non decodificati** |

Fatti chiave:

- **La carta non memorizza la data di validazione**, solo l'ora del giorno.
  I 3 bit alti della word timestamp **non** sono una data (cambiano tra
  eventi dello stesso giorno; biglietti emessi in giorni consecutivi
  condividono lo stesso valore). Non usarli mai per derivare un giorno.
- `unwrapTime()`: valida solo se `raw % 4 == 0 && raw/4 < 1440`, altrimenti
  `timeMinutes = null` e la UI mostra la word grezza.
- Ordinamento (`orderTaps`): A/B si alternano, quindi dopo un numero dispari
  di validazioni lo slot A è più recente di B. La lista è ordinata per ora
  del giorno, con regola 12 ore per la coppia a cavallo di mezzanotte
  (differenza > 12h ⇒ il più grande è del giorno prima). Tempo ignoto ⇒
  ordine slot A,B invariato.
- Ricostruzione ricarica: una ricarica azzera lo slot A ma il MAC (pag.6)
  resta ≠ 0 e lo slot B conserva l'ultima validazione del blocco precedente.
- **Deduplica post-ricarica** (`dedupTaps`): una ricarica può specchiare
  l'ultima validazione nell'altro slot con `stateCode` incrementato (Ticket 2
  ev. 7–8, Ticket 9 ev. 7). Tap con stessa ora/tipo/stazione/reader collassano
  in uno, tenendo la copia con `stateCode` più basso. Tap con ora non
  decodificabile non collassano mai.
- Stazioni note (`STATIONS`, byte 3 evento; sconosciute ⇒ hex grezzo):
  `0x32`=Rho Fiera (ATM), `0x33`=Lima (M1), `0x34`=Rondò (M1), `0x36`=Piola (M2),
  `0x3A`=Lambrate (M2), `0x51`=Porta Venezia (Trenord), `0x52`=Rho Fiera (Trenord).
  Collisioni risolte dal codice banco (primi 3 bit del byte 0 della pagina
  info, appendice §12.3): San Babila `0x33`/banco 6, Garibaldi `0x36`/banco 3,
  Loreto `0x3A`/banco 0 — una osservazione ciascuno, nomi provvisori in
  `STATION_BANKS`. La coppia (codice, banco) è pura su 75/75 scansioni.
  Se un tap ha stazione fuori mappa (codice e banco), `hasUnknownStations = true`.

### 4.7 Output UI (`Ricaricami2004UltralightTransitData.extraInfo`)

In ordine: Rides remaining, Ticket block, Event counter (raw),
Ticket type (nome tariffa o descrittore hex), header "Recent validations"
con una riga per tap (`"<tipo> (<slot>)"` / `"<ora> — <stazione>"`),
poi hex dump: Card data (page 9), Contract 2, Contract 1,
Validation slot A, Validation slot B. La riga "One-way counters (raw)"
compare solo se almeno un contatore è `null`. In coda, il footer standard
`SerialOnlyTransitData`+`Reason.MORE_RESEARCH_NEEDED`.
Campi pubblici per test/futuri usi: `rides`, `block`, `eventCounter`,
`contractDescriptor`, `tariffName`, `taps` (con `slot`, `timeMinutes`,
`stateCode`, `stationCode`, `reader`, `kindCode`, `displayText`).
I campi sono `m*` privati `@Parcelize`: non rinominare i tipi senza
considerare la deserializzazione dei dump salvati.

### 4.8 Da non confondere: il vecchio RicaricaMi (MIFARE Classic)

Nello stesso package `transit/ricaricami/` vivono anche i file storici del
RicaricaMi su **MIFARE Classic** (`CardType.MifareClassic`, `keysRequired`,
key bundle `ricaricami`, formato EN1545): `RicaricaMiTransitData.kt`,
`RicaricaMiTransaction.kt`, `RicaricaMiSubscription.kt`,
`RicaricaMiLookup.kt`. Sono un sistema diverso (settori Classic, chiavi,
abbonamenti EN1545 con date vere). Il supporto 2024 è solo
`Ricaricami2004*` (Ultralight EV1). Condividono nome visuale, immagine
(`R.drawable.ricaricami`), regione `ITALY`, `location_milan`, e alcune
stringhe `ricaricami_*` (quelle senza `2004`). Non toccare i file Classic
per modifiche al 2024, e viceversa.

## 5. Supporto EV1 generico aggiunto da questo branch

Prima di `6d17896a1` Metrodroid non leggeva mai i contatori one-way: il
codice seguente è nuovo ed è la parte da riusare per qualsiasi altra
carta Ultralight EV1/NTAG, non solo RicaricaMi.

| File | Modifica |
|---|---|
| `card/ultralight/UltralightProtocol.kt` | `getCounter(address: Byte)` → `sendRequest(GET_COUNTER=0x39, address)`. GET_VERSION era già presente |
| `card/ultralight/UltralightCard.kt` | nuovo campo `counters: List<Int?> = emptyList()` (`@Serializable`, posizionale, `null`=illegibile). `UltralightTypeRaw.parse()` già distingueva MF0UL11/MF0UL21 da `versionCmd[6]` |
| `card/ultralight/UltralightCardReader.kt` | dopo le pagine, solo se `versionCmd != null`: legge contatori 0-2, assembla 24 bit LSB-first da 3 byte; `CardTransceiveException` → `null`+`reconnect()`, `CardLostException` → `null`+`reconnect()`+stop |
| `card/ultralight/UltralightTransitRegistry.kt` | factory RicaricaMi registrata prima del fallback NDEF |

Nota: `UltralightCardReader.dumpTag` ritorna `isPartialRead=false` anche
con contatori `null`; le factory devono trattare `counters` corto/vuoto
(dump vecchi) come "ignoto", mai come zero.

## 6. Test (`Ricaricami2004Test` + corpus + reader)

I dump sono costanti stringa inline (41 word hex da 4 byte), convertite in
`UltralightCard(cardModel="MF0UL21", pages, counters)` da `pagesOf/cardOf`.
Niente fixture su disco né `java.io.File` (rompe Kotlin/Native).

| Dump | Scenario | Asserzioni chiave |
|---|---|---|
| `DUMP_SINGLE_USED` (UID `04FD8732881D95`) | singolo, tap-in 08:10 Rondò + tap-out 08:59 Rho Fiera, `counters=[131071,0,1792]` | check ✓, seriale UID, rides 0, block 1, eventCounter 1792, tap 490′/`0x61`/`0x34` e 539′/`0x62`/`0x32`, descrittore `0xF923EC02` → "Ordinario Mi1-Mi3 90 min", hex slot/contract in UI |
| `DUMP_SINGLE_THIRD_VALIDATION` | stesso biglietto, 3ª validazione 09:01 | ordinamento cronologico: slot B (08:59 `0x62`) prima di slot A (09:01 `0x66`) |
| `DUMP_CARNET_RECHARGED` | carnet 10 corse ricaricato, `c0=262133` | rides 10, block 3, descrittore `0xF9526C02` → "Carnet 10 corse (Mi1-Mi3)", slot A azzerato dalla ricarica ma MAC pag.6 presente, 1 solo tap (00:48 Rondò, word `0x00C0` senza marker `0x4000`) |
| `DUMP_TRENORD_SCAN` | reader Trenord | reader `0x08`, kind `0xA6`, stazione `0x52`, tempi 542′/544′ |

Casi limite coperti: `counters[0]=null` ⇒ rides/block ignoti ma
eventCounter preservato (nessuno shift); `c0=0` (cancellato) ⇒ rides
`null`, block 0; `stateCode` esposto (=2 per `0x47A8`); carta bianca ⇒
`check()==false`; MF0ICU1 a 16 pagine ⇒ `false` senza crash; pagine 4/36
`unauthorized()` ⇒ `false`.

Per aggiungere un dump: nuova costante con le 41 word nella stessa
notazione, `cardOf(dump, counters = ...)`, asserzioni su
`rides/block/taps/tariffName` e, se serve, sulla presenza delle voci
`extraInfo`. Evitare dump in formato Proxmark3 JSON: rimossi nel rework
perché `CardSerializer.fromPersist` non li legge.

### Corpus golden (`Ricaricami2004CorpusTest`, 92 casi)

Generato da `Dumps2.xlsm` (Ticket 1–10, ogni evento = un caso: 41 pagine +
contatori + attesi da foglio). Verifica su ogni istantanea: fingerprint,
rides/block/eventCounter, descrittore attivo, nome tariffa, tap dedupati e
ordinati. Prima delle correzioni Phase 2/3 falliva su 17 istantanee (solo
duplicati post-ricarica e descrittore slot sbagliato); ora è verde.
Anomalie note: Ticket 10 ev. 0–2 (slot A pre-acquisto e dump mescolato con
clone Proxmark: gli attesi seguono le pagine, non il foglio), contatori
assenti del Ticket 1 (attesi `null`). Rigenerare con
`python extra/ricaricami2004_corpus.py` (richiede `openpyxl`; argomenti
opzionali: percorso xlsm e file di output) quando il foglio cambia; non
editare gli attesi a mano. Il foglio resta fuori repo (UID reali, macro):
nel repo finisce solo il corpus generato.

### Reader EV1 (`UltralightCardReaderTest`)

Transceiver fake per `UltralightCardReader.dumpTag`: verifica GET_VERSION →
MF0UL21 (41 pagine), assemblaggio LSB dei contatori 0–2, contatore fallito =
`null` senza shift + reconnect, fallback non-EV1 a MF0ICU1 senza contatori,
e il percorso completo reader → factory RicaricaMi. Non copre il transceiver
reale Android/iOS: serve verifica su device (vedi §9).

## 7. Build e test

```bash
# Android debug + unit test (includes commonTest) — CI: .travis.yml
./gradlew assembleDebug lintDebug testDebugUnitTest --stacktrace -PLINT_FATAL=1
# Release
./gradlew assembleRelease lintRelease testReleaseUnitTest --stacktrace -PLINT_FATAL=1
# Solo JVM CLI (più veloce, niente Android SDK per i test KMP)
./gradlew :jvmcli:installShadowDist jvmCliTest --stacktrace
# Singola classe (sintassi standard Gradle/Android)
./gradlew testDebugUnitTest --tests "*Ricaricami2004Test*"
# Release GitHub: push di un tag v* -> .github/workflows/release.yml -> APK/AAB
```

Su Windows usare `.\gradlew.bat` se presente, stessa sintassi.
Stato di verifica (sessione di implementazione Phase 0–7):
`jvmCliTest --tests "*Ricaricami2004*"` e `--tests "*UltralightCardReaderTest*"`
**verdi** (BUILD SUCCESSFUL). Due blocchi ambientali noti su questa macchina:
(1) `testDebugUnitTest` fallisce in `mergeDebugResources` perché
`values-en/strings.xml` è un symlink git (mode `120000`) materializzato come
testo su Windows — su Linux/CI funziona. Con un workaround locale temporaneo
(copia di `values/strings.xml` al suo posto, poi ripristino verificato con
`git hash-object`) la build arriva al linking e fallisce solo per il
sottomodulo `material-design-icons/icons` non checkouttato: nessun errore
attribuibile al codice RicaricaMi. La verifica Android resta quindi da fare
su Linux/CI; (2) gli SHA registrati di
`ovc-tools` e `RejsekortReader` non sono recuperabili da upstream
("not our ref", clone shallow con storia riscritta): `git submodule update
--init` li lascia alle head upstream. Sistemare quei puntatori è un commit
separato, fuori scope RicaricaMi.

## 8. Trappole e convenzioni imparate dai commit (non ripetere gli errori)

1. **Stringhe solo in `src/androidMain/res/values/strings.xml`.**
   `LocalizeGenerator` legge solo quel file: un `strings_ricaricami.xml`
   separato generava `R.string.*` inesistenti e non compilava (`2125b6000`).
   I drawable invece vengono solo da `cardimages/android/drawable*`.
2. **Codice `commonMain` = multipiattaforma.** Niente `java.math.BigInteger`,
   `java.io.File` e simili: il primo tentativo di decodifica seriale euristica
   sui contract (`decodeSerial`) è stato rimosso perché non compilava e
   perché quelle pagine non sono un seriale (è l'UID, pag. 0-1).
3. **Ordine nel registry conta.** Factory specifiche prima dei fallback
   generici: RicaricaMi 2024 sta prima di `NdefUltralightTransitFactory`;
   `Blank`/`Unauthorized` restano ultimi. `NextfareUnknown` ha un vincolo
   analogo documentato in testa alla lista.
4. **Difensivo su carte corte/bloccate.** Ogni accesso pagina può lanciare
   `IndexOutOfBoundsException`/`UnauthorizedException`: in `check()` e nei
   parser va catturato e degradato a `false`/`null`, mai propagato.
5. **Valori ignoti ≠ valori inventati.** Sconosciuto ⇒ `null`, hex grezzo o
   nome solo se presente in mappa. Mai derivare date dai 3 bit timestamp,
   mai 65535 corse da un contatore cancellato, mai nomi stazione indovinati.
6. **Compatibilità dump salvati.** `UltralightCard.counters` e i campi
   `m*` di `Ricaricami2004UltralightTransitData` hanno default: i dump
   vecchi devono restare leggibili. Rinominare tipi/stringhe `2004` ha
   impatto su serializzazione e traduzioni Weblate.
7. **MAC-protetto ≠ decodificato.** Contract e byte centrali delle pagine
   info/log si mostrano in hex (scope "sviluppi"): non presentare
   interpretazioni non verificate come fatti in UI o KDoc.

## 9. Ignoti / lavoro di ricerca aperto

- Semantica completa dei contract slot (20 byte MAC-protetti): date,
  importo/tariffa oltre al descrittore, differenza slot 1 vs slot 2.
- Significato: pag. 8 (vuota al primo acquisto singolo / ≠0 dopo ricarica X),
  pag. 9 (dato per-carta che cambia alle ricariche Y), byte di stato pag. 29 e
  pag. 35 (non più statici per tipo, ma senza un'interpretazione come flag),
  byte 0 pagina timestamp, byte centrali pagina info, codice di stato 3 bit
  del timestamp, contatore 1 (sempre 0), passo esatto del contatore 2
  (256/512/768 per evento: dipende dal tipo?).
- Descrittori tariffa oltre i 3 noti con nome (altri tagli carnet, abbonamenti
  2024, il `F923EC04` del Ticket 7): la struttura a sequenza del descrittore è
  nota, il significato dei byte restanti no.
- Mappa stazioni: confermare con dump mirati i banchi delle tre stazioni a
  singola osservazione (San Babila, Garibaldi, Loreto) e completare ATM
  `0x3x`/Trenord `0x5x` con i banchi osservati per stazione (appendice §12.3).
- Campi a 3 bit `stateCode` e `tsLow3` e flag pagina info: nessuna formula
  trovata su 75 scansioni (risultati negativi in appendice §12.5); servono
  biglietti seguiti per più settimane e più biglietti lo stesso giorno.
- Verifica su device reale: `GET_VERSION`/`GET_COUNTER` via transceiver
  Android (`MifareUltralight.transceive`) e CoreNFC iOS su un MF0UL21 vero.
  Se iOS rifiuta i comandi EV1, il reader ripiega a MF0ICU1 (16 pagine) e
  RicaricaMi non viene riconosciuta: serve un piano B di detection.
- CLI JVM (`SmartCard.kt`): nessun ramo Ultralight/MIFARE (lancia
  "Unhandled card type"); raccolta dump da PC/SC non supportata.
- Comportamento su MF0UL11 (20 pagine): il layout 2024 usa pagine 24-40,
  quindi in pratica il supporto è MF0UL21; non dichiarare compatibilità UL11.
- Eventi/kind non ancora visti (`0xA1`/`0xA2` Trenord sono mappati in UI ma
  non coperti da dump nei test).

## 10. Checklist per una nuova modifica RicaricaMi (2024)

1. Riprodurre con un dump: aggiungere il caso in `Ricaricami2004Test`
   prima del fix (41 word hex separate da spazi, come i dump esistenti);
   se il dump viene da `Dumps2.xlsm`, rigenerare il corpus (§6) e far fallire
   prima `Ricaricami2004CorpusTest`.
2. Se serve un campo UI: stringa in `strings.xml` sezione
   `ricaricami2004_*` + voce in `extraInfo`; se serve un tipo tap: anche
   in `Ricaricami2004Tap.kindString`.
3. Se il dato sta nei contatori: verificare che `UltralightCardReader`
   lo popoli (posizionale, `null` su errore) e che dump vecchi senza
   `counters` degradino a "ignoto".
4. Se si allarga il `check()`: mantenere le protezioni §8.4 e i test
   negativi (bianca, corta, unauthorized).
5. Aggiornare il KDoc in testa a `Ricaricami2004UltralightTransitFactory.kt`
   e la sezione corrispondente di questo file (§4.x) con la nuova evidenza.
6. Lanciare i test (§7) e riportare l'esito reale.

## 11. Stato dopo l'implementazione Phase 0–7

Fatto (da verificare con `git diff`): corpus golden dai 92 dump; dedup dei
tap specchiati post-ricarica; selezione area contratto attiva per byte di
sequenza (fallback slot 2 documentato per la ricarica carnet x10);
`hasUnknownStations`; test reader EV1 con fake; KDoc/AGENTS aggiornati;
label `0x66` chiarita ("Tap-in (re-entry, same ride)"). Ricerca bit (appendice
§12): decodificati inizio viaggio e codice banco stazione dalla pagina info,
risolte le collisioni stazione; `stateCode`/`tsLow3`/flag info restano
irrisolti con risultati negativi documentati.
Non fatto, richiede hardware/utente: verifica device Android/iOS dei comandi
EV1, conferma banchi San Babila/Garibaldi/Loreto, chiarimento Ticket 10
ev. 0–2, fix puntatori sottomodulo `ovc-tools`/`RejsekortReader` (commit
separato). Lavoro salvato in commit locali separati per fase (factory+test,
corpus+generatore, test reader, stringhe+questo file); push non eseguito in
questa sessione. Per nuovi dump seguire §12.7.

## 12. Appendice — mappa bit e generazione dei campi

Base dati: 92 istantanee da `Dumps2.xlsm`, 75 eventi di scansione con data e
stazione da foglio. Censimento su 1.312 bit (41 pagine × 4 × 8):
812 sempre a 0, 78 sempre a 1, 64 costanti per biglietto, 358 dinamici entro
lo stesso biglietto.

### 12.1 Censimento per pagina (bit su 32: 0 / 1 / per-biglietto / dinamici)

| Pag. | 0 | 1 | per-bigl. | dinam. | Stato semantico |
|---|---|---|---|---|---|
| 0 | 7 | 1 | 24 | 0 | UID byte 0–2 (+fase) |
| 1 | 8 | 5 | 19 | 0 | UID byte 3–6 |
| 2 | 22 | 2 | 8 | 0 | residuo UID / lock (datasheet) |
| 3 | 32 | 0 | 0 | 0 | OTP, mai scritta |
| 4 | 28 | 4 | 0 | 0 | marker ATM `86080000` |
| 5 | 32 | 0 | 0 | 0 | vuota |
| 6 | 0 | 0 | 0 | 32 | MAC slot log A: output crittografico |
| 7 | 0 | 0 | 0 | 32 | MAC slot log B: output crittografico |
| 8 | 4 | 0 | 2 | 26 | valore area X a ogni ricarica X (MAC-like) |
| 9 | 0 | 0 | 1 | 31 | valore per-biglietto, cambia a ricariche Y (MAC-like) |
| 10 | 22 | 0 | 0 | 10 | header area X o zero |
| 11 | 9 | 0 | 3 | 20 | word2 area X: quasi costante, payload ignoto |
| 12 | 15 | 0 | 0 | 17 | word3 area X: byte sequenza + `6103D3` |
| 13 | 11 | 0 | 2 | 19 | descrittore area X (sequenza nel 3° byte) |
| 14 | 19 | 0 | 0 | 13 | word5 area X: coda `…2000`, primi byte ignoti |
| 15 | 32 | 0 | 0 | 0 | vuota (sep. aree) |
| 16 | 32 | 0 | 0 | 0 | vuota (sep. aree) |
| 17 | 22 | 10 | 0 | 0 | header area Y `38071203`, sempre presente |
| 18 | 9 | 18 | 0 | 5 | word2 area Y: quasi costante, ultimo byte sequenza |
| 19 | 15 | 13 | 1 | 3 | word3 area Y: byte sequenza + `6103D3` |
| 20 | 10 | 7 | 2 | 13 | descrittore area Y |
| 21 | 17 | 2 | 2 | 11 | word5 area Y |
| 22 | 32 | 0 | 0 | 0 | vuota |
| 23 | 32 | 0 | 0 | 0 | vuota |
| 24 | 8 | 0 | 0 | 24 | timestamp A (vedi §12.2) |
| 25 | 15 | 0 | 0 | 17 | evento A: tipo + `5820` + stazione |
| 26 | 11 | 0 | 0 | 21 | info A (vedi §12.3) |
| 27 | 32 | 0 | 0 | 0 | vuota |
| 28 | 32 | 0 | 0 | 0 | vuota |
| 29 | 31 | 0 | 0 | 1 | byte di stato (1 bit dinamico) |
| 30 | 8 | 0 | 0 | 24 | timestamp B |
| 31 | 15 | 0 | 0 | 17 | evento B |
| 32 | 11 | 0 | 0 | 21 | info B |
| 33 | 32 | 0 | 0 | 0 | vuota |
| 34 | 32 | 0 | 0 | 0 | vuota |
| 35 | 31 | 0 | 0 | 1 | byte di stato (1 bit dinamico) |
| 36 | 26 | 6 | 0 | 0 | dynamic config, CHK `0xBD` |
| 37 | 24 | 8 | 0 | 0 | config, AUTH0 = 0 (lettura pubblica) |
| 38 | 30 | 2 | 0 | 0 | config `00050000` |
| 39 | 32 | 0 | 0 | 0 | PWD: zero in tutti i dump |
| 40 | 32 | 0 | 0 | 0 | PACK: zero in tutti i dump |

I 358 bit dinamici si dividono in: 64 di MAC log (pagine 6–7), 124 di log
timestamp/evento/info, 168 di aree contratto (8–14, 18–21), 2 di stato
(pagine 29 e 35). Le pagine MAC hanno 40–46 valori distinti per byte su 92
istantanee: distribuzione da output crittografico, non da campo dati.

### 12.2 Pagina timestamp (24/30), bit per bit

- byte 3: reader (`0x04` ATM, `0x08` Trenord; `0x00` = slot vuoto)
- byte 1–2: `[stateCode 3 bit][minuti×4, 13 bit]`
- byte 0: `0xF8 | tsLow3`, campo a 3 bit (valori 3–6 nelle scansioni);
  costante per data nel dataset, semantica irrisolta (§12.5)

### 12.3 Pagina info (26/32), bit per bit — DECODIFICATA

```
byte 0: [banco stazione 3 bit][0x11 = 10001]
byte 1: minuti inizio viaggio, bit 10..3
byte 2: [minuti inizio viaggio, bit 2..0][0x1C = 11100]
byte 3: [0x40][flag 1 bit irrisolto]
```

- `journeyStart = (byte1 << 3) | (byte2 >> 5)`: **75/75** eventi. Per tap-in
  (`0x61`/`0xA1`) coincide con l'ora del tap stesso; per tap-out, rientri
  (`0x66`) e scan Trenord (`0xA6`) contiene l'ora del tap-in che ha aperto il
  viaggio. Implementato come `Ricaricami2004Tap.journeyStartMinutes`.
- Banco stazione: la coppia (codice stazione della pagina evento, banco)
  mappa in modo puro sulla stazione da foglio in 75/75 eventi:

| Codice | Banco | Stazione | Eventi |
|---|---|---|---|
| 0x32 | 5 | Rho Fiera (ATM) | 8 |
| 0x33 | 7 | Lima (M1) | 10 |
| 0x33 | 6 | San Babila | 1* |
| 0x34 | 4 | Rondò (M1) | 35 |
| 0x36 | 1 | Piola (M2) | 10 |
| 0x36 | 3 | Garibaldi | 1* |
| 0x3A | 2 | Lambrate (M2) | 5 |
| 0x3A | 0 | Loreto | 1* |
| 0x51 | 4 | Porta Venezia (Trenord) | 1 |
| 0x52 | 7 | Rho Fiera (Trenord) | 3 |

(* = singola osservazione: nome provvisorio in `STATION_BANKS`. Il codice
banco `0x11` in chiaro e il flag del byte 3 restano costanti per forma:
byte 2 bassi sempre `0x1C`, byte 3 sempre `0x40|flag`.)

### 12.4 Come vengono generati i campi

1. **Fabbrica (chip MF0UL21):** UID 7 byte, configurazione pagine 36–38,
   firma di originalità ECC (leggibile via comando dedicato, non è nelle
   pagine dump). Il chip offre 3 contatori one-way da 24 bit e protezione
   password a 32 bit + PACK; qui AUTH0 = 0 e PWD/PACK sono zero.
2. **Personalizzazione ATM:** il distributore scrive il contratto iniziale
   (area Y per il singolo, X+Y per il carnet), imposta il counter 0
   (blocco + complemento corse) e il counter 2 iniziale (512 singolo,
   2560 carnet), e scrive i valori MAC-like delle pagine 8/9 e dei contratti.
   Le chiavi sono diversificate per UID lato sistema ATM.
3. **Validazione (tornelli ATM/Trenord):** il lettore scrive lo slot log
   alternato (timestamp/evento/info con banco e inizio viaggio) e la pagina
   MAC (6 o 7) calcolata a livello applicativo sui dati dell'evento;
   incrementa il counter 2 sempre e il counter 0 basso solo se consuma una
   corsa (tap-in `0x61`/`0xA1`; rientri `0x66` e scan `0xA6` no).
4. **Ricarica:** alterna le aree contratto X/Y (§4.5), fa avanzare sequenza
   e descrittore, aggiorna i valori MAC-like di pagina 8/9, azzera o
   specchia lo slot log, incrementa il blocco nel counter 0.

### 12.5 Risultati negativi (75 scansioni) — non insistere senza nuovi dati

- `stateCode`: unico per (biglietto, data, blocco), ma nessuna formula
  lineare mod 8 su coppie di 14 feature raggiunge 70/75. Non è la data da
  sola (2025-04-03: Ticket 5 = 1, Ticket 6 = 2) ed è incrementato dalla
  ricarica entro lo stesso giorno (Ticket 9 il 2025-04-08: 3 prima, 4 dopo).
- `tsLow3`: unico per data nel dataset (22 date, quasi tutte a biglietto
  singolo), valori 3–6. Le ipotesi additivo/XOR con chunk del giorno
  (doy, doy>>3, doy>>6) valgono solo per i biglietti seguiti pochi giorni e
  falliscono sulla serie lunga del Ticket 10.
- Concatenazioni `(tsLow3, stateCode, flagInfo)` come contatore giorni:
  nessuna permutazione è costante per biglietto sulle serie multi-settimana.
- Flag pagina info (byte 3, bit 0): vale 1 solo nel Ticket 10 dal
  2025-05-06 in poi (14 eventi); confonde biglietto e data, nessuna formula
  a bit singolo (giorno, minuti, blocco, `tsLow3==3` a 69/75) lo spiega.
- Ipotesi comune: i tre campi sono frammenti di un codice/MAC applicativo
  per (giorno, biglietto, blocco), non un timestamp in chiaro. La data di
  validazione non è recuperabile da questi bit con i dati attuali.

### 12.6 Cosa richiede le chiavi ATM (non invertibile dai dump)

Pagine MAC 6–7 (64 bit dinamici), payload dei contratti (word2 e primi byte
della word5, e i valori di pagina 8/9 a ogni scrittura di ricarica). Senza
le chiavi diversificate del sistema ATM si può classificare e descrivere la
generazione (§12.4), ma non prevedere né verificare quei valori. La nota
applicativa NXP AN11340 descrive schemi CMAC applicativi per biglietti EV1;
in questa sessione il PDF non è stato recuperabile (404), quindi il dettaglio
algoritmico resta da fonte secondaria. Fatti di chip verificati sul
datasheet MF0UL21: memoria utente 128 byte, 3 contatori da 24 bit, password
32 bit + PACK, firma di originalità ECC.

### 12.7 Come raccogliere nuovi dump (continuità del lavoro)

Formato del foglio (segue il `Template` in `Dumps2.xlsm`): un foglio per
biglietto, una colonna per evento, righe Operation/Date/Time/Available
rides/Station name/Extra information/Counter 1–3, poi le 41 pagine hex.

Regole per dump utili:

- Stazione annotata al tornello, separando tap-in (stazione di ingresso) e
  tap-out (stazione di uscita); ora reale dell'evento, non arrotondata.
- Contatori letti con GET_COUNTER a ogni istantanea, oppure `-` esplicito
  se ignoti (mai valori copiati da un evento precedente).
- Clone e originale in fogli separati: mescolarli ha reso inaffidabili gli
  eventi 0–2 del Ticket 10.
- Eventi singoli a variabile controllata quando si cerca una semantica:
  stessa stazione in giorni diversi, stesso giorno su biglietti diversi.

Priorità di raccolta:

1. Ripetizioni a San Babila, Garibaldi, Loreto (conferma banchi §12.3).
2. Un biglietto seguito per più settimane e più biglietti nello stesso
   giorno (separare biglietto/data/blocco per `stateCode`, `tsLow3`, flag).
3. Altri prodotti: il biglietto del descrittore `0xF923EC04`, altri tagli
   carnet, eventuali abbonamenti 2024.

Flusso dopo la raccolta: nuovo foglio → `python
extra/ricaricami2004_corpus.py` → `jvmCliTest --tests "*Ricaricami2004*"` →
classificare i fallimenti (regola parser vs anomalia del foglio) → aggiornare
KDoc del factory e questa appendice → commit separato per il corpus.


