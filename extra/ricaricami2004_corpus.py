"""Regenerate Ricaricami2004CorpusTest.kt from the Dumps2.xlsm spreadsheet.

Usage (requires openpyxl):
    python extra/ricaricami2004_corpus.py [Dumps2.xlsm] [output.kt]

Defaults: spreadsheet at the repo root, output the corpus test in
src/commonTest. Each sheet (except Template) is one ticket, each column one
event snapshot (41 pages + counters + sheet expectations). Expected taps use
the deduplicated, time-ordered semantics of the factory; the descriptor uses
the sequence-byte active-area rule. Anomalies are printed as
NO-SHEET-CORRESPONDENCE / DESCRIPTOR-AREA-DIFFERS lines. See AGENTS.md
sections 6 and 12 for the dump format and known anomalies.
"""
import openpyxl, collections, re, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "Dumps2.xlsm"
DST = Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "src/commonTest/kotlin/au/id/micolous/metrodroid/transit/ricaricami/Ricaricami2004CorpusTest.kt"
wb = openpyxl.load_workbook(SRC, data_only=True)
def cell(ws,r,c):
    v=ws.cell(r,c).value
    return None if v is None else (str(v).strip() if isinstance(v,str) else v)
def toint(v):
    try: return int(float(v))
    except Exception: return None
def parse_time(t):
    t=str(t).strip()
    if not t or t=="-": return None
    if "." in t:
        h,mm=t.split(".",1); return int(h)*60+int((mm+"0")[:2])
    return int(float(t))*60
def slot(pg,start):
    ts,ev,info=pg[start],pg[start+1],pg[start+2]
    if ts=="00000000" and ev=="00000000": return None
    t16=int(ts[2:6],16); raw=t16 & 0x1FFF
    mins=(raw//4) if (raw%4==0 and raw//4<1440) else None
    return dict(mins=mins,kind=int(ev[0:2],16),station=int(ev[6:8],16),reader=int(ts[6:8],16),state=(t16>>13)&7)
def order_taps(taps):
    if len(taps)!=2: return taps
    a,b=taps[0]["mins"],taps[1]["mins"]
    if a is None or b is None or a==b: return taps
    if a-b>720: return taps
    if b-a>720: return [taps[1],taps[0]]
    return taps if a<b else [taps[1],taps[0]]
def dedup(taps):
    # taps: list of (slotletter, slotdict); identical decoded event -> keep lower stateCode
    by={}
    for letter,s in taps:
        key=(s["mins"],s["kind"],s["station"],s["reader"])
        if key not in by or (s["state"] or 99) < (by[key][1]["state"] or 99):
            by[key]=(letter,s)
    return list(by.values())
def parse_sheet_time(t): return parse_time(t)

TARIFFS={0xF923EC02:"Ordinario Mi1-Mi3 90 min",0xF9526C02:"Carnet 10 corse (Mi1-Mi3)",0xF9525C02:"Carnet 10 corse (Mi1-Mi3)"}
cases=[]; report=[]
for name in wb.sheetnames:
    if name=="Template": continue
    ws=wb[name]; lab={}
    for r in range(1, ws.max_row+1):
        v=cell(ws,r,1)
        if v and v not in lab: lab[v]=r
    R=lambda k: lab[k]
    evs=[]
    for c in range(3, ws.max_column+1):
        op=cell(ws,R("Operation"),c)
        if not op: continue
        pages=[str(cell(ws,R(f"Page {i}"),c) or "00000000").upper().zfill(8)[:8] for i in range(41)]
        evs.append(dict(op=op,date=str(cell(ws,R("Date"),c) or ""),time=str(cell(ws,R("Time"),c) or ""),
            rides=toint(cell(ws,R("Availabe rides"),c)),station=str(cell(ws,R("Station name"),c) or ""),
            c1=toint(cell(ws,R("Counter 1"),c)),c2=toint(cell(ws,R("Counter 2"),c)),c3=toint(cell(ws,R("Counter 3"),c)),pages=pages))
    # scan records for correspondence
    scans=[]
    for i in range(1,len(evs)):
        e=evs[i]
        if not e["op"].startswith("Scanned"): continue
        a=evs[i-1]["pages"]; pg=e["pages"]
        s=slot(pg,24) if pg[24:27]!=a[24:27] else slot(pg,30) if pg[30:33]!=a[30:33] else None
        if s: scans.append((s, parse_sheet_time(e["time"]), e["station"], e["op"]))
    active_gt=None  # ground truth active area: 1 or 2
    for i,e in enumerate(evs):
        pg=e["pages"]
        # ground truth active area
        if i==0:
            active_gt = 2 if (pg[10]=="38071203" and pg[17]=="38071203") else 1
        elif "Recharged" in e["op"]:
            a=evs[i-1]["pages"]
            if any(a[j]!=pg[j] for j in range(10,15)): active_gt=2
            elif any(a[j]!=pg[j] for j in range(17,22)): active_gt=1
        # slots -> expected taps (intended semantics)
        raw=[]
        for letter,st_ in (("A",24),("B",30)):
            s=slot(pg,st_)
            if s: raw.append((letter,s))
        dd=dedup(raw)
        ordered=order_taps([s for _,s in dd]) if len(dd)==2 else [s for _,s in dd]
        # slot letter after ordering: rebuild mapping by identity
        letter_of={id(s):l for l,s in dd}
        exp_taps=[]
        for s in ordered:
            exp_taps.append(dict(slot=letter_of[id(s)],mins=s["mins"],kind=s["kind"],station=s["station"],reader=s["reader"]))
            # correspondence with a sheet scan
            corr=any(sc[0]["kind"]==s["kind"] and sc[0]["station"]==s["station"] and sc[0]["reader"]==s["reader"] and sc[1] is not None and s["mins"] is not None and abs(sc[1]-s["mins"])<=1 for sc in scans)
            if not corr:
                report.append(f"NO-SHEET-CORRESPONDENCE {name} ev{i} {e['op'][:30]} tap={s}")
        # descriptor by intended rule
        s1 = pg[17]=="38071203" and any(x!="00000000" for x in pg[17:22])
        s2 = pg[10]=="38071203" and any(x!="00000000" for x in pg[10:15])
        desc=None; rule_area=None
        if s1 and s2:
            seq1=int(pg[19][0:2],16); seq2=int(pg[12][0:2],16)
            if (seq1-seq2)%256==0x10: rule_area=1
            elif (seq2-seq1)%256==0x10: rule_area=2
            else: rule_area=2  # fallback documented (carnet recharge x10)
        elif s2: rule_area=2
        elif s1: rule_area=1
        if rule_area==1: desc=int(pg[20],16)
        elif rule_area==2: desc=int(pg[13],16)
        if active_gt is not None and rule_area is not None and rule_area!=active_gt:
            report.append(f"DESCRIPTOR-AREA-DIFFERS {name} ev{i} {e['op'][:28]} rule=slot{rule_area} lastwritten=slot{active_gt} desc={desc:08X}")
        counters=[] if e["c1"] is None else [e["c1"],e["c2"],e["c3"]]
        cases.append(dict(name=f"{name.strip()} ev{i} {e['op']}",pages=pg,counters=counters,
            rides=(e["rides"] if counters else None),block=(e["c1"]>>16) if e["c1"] is not None else None,
            event_counter=e["c3"],desc=desc,tariff=TARIFFS.get(desc) if desc is not None else None,taps=exp_taps))
print(f"cases={len(cases)}")
for r in report: print(r)
print(f"descriptor mismatches vs last-written: {sum(1 for r in report if r.startswith('DESCRIPTOR'))}")

def kstr(s): return '"' + s.replace('\\','\\\\').replace('"','\\"') + '"'
lines=[]
lines.append("/*")
ntickets = len(set(cs["name"].split(" ev")[0] for cs in cases))
lines.append(f" * Ricaricami2004CorpusTest.kt - GENERATED golden corpus from Dumps2.xlsm ({ntickets} tickets, {len(cases)} snapshots).")
lines.append(" * Regenerate with extra/ricaricami2004_corpus.py; do not edit expectations by hand")
lines.append(" * without updating the spreadsheet or the documented anomalies (Ticket 10 ev0-ev2).")
lines.append(" */")
lines.append("")
lines.append("package au.id.micolous.metrodroid.transit.ricaricami")
lines.append("")
lines.append("import au.id.micolous.metrodroid.card.ultralight.UltralightCard")
lines.append("import au.id.micolous.metrodroid.card.ultralight.UltralightPage")
lines.append("import au.id.micolous.metrodroid.util.ImmutableByteArray")
lines.append("import kotlin.test.Test")
lines.append("import kotlin.test.assertEquals")
lines.append("import kotlin.test.assertTrue")
lines.append("")
lines.append("private data class ExpectedTap(val slot: String, val minutes: Int, val kind: Int, val station: Int, val reader: Int)")
lines.append("")
lines.append("private data class CorpusCase(")
lines.append("        val name: String, val dump: String, val counters: List<Int?>,")
lines.append("        val rides: Int?, val block: Int?, val eventCounter: Int?,")
lines.append("        val descriptorHex: String?, val tariff: String?, val taps: List<ExpectedTap>)")
lines.append("")
lines.append("private val CORPUS = listOf(")
for cs in cases:
    dump=" ".join(cs["pages"])
    ctr=", ".join("null" if x is None else str(x) for x in cs["counters"])
    rides="null" if cs["rides"] is None else str(cs["rides"])
    block="null" if cs["block"] is None else str(cs["block"])
    ec="null" if cs["event_counter"] is None else str(cs["event_counter"])
    desc=kstr(f"{cs['desc']:08X}") if cs["desc"] is not None else "null"
    tariff=kstr(cs["tariff"]) if cs["tariff"] else "null"
    taps=", ".join(f'ExpectedTap("{t["slot"]}", {t["mins"]}, 0x{t["kind"]:02X}, 0x{t["station"]:02X}, 0x{t["reader"]:02X})' for t in cs["taps"])
    lines.append(f'    CorpusCase({kstr(cs["name"])},')
    lines.append(f'        {kstr(dump)}, listOf({ctr}), {rides}, {block}, {ec}, {desc}, {tariff},')
    lines.append(f'        listOf({taps})),')
lines.append(")")
lines.append("")
lines.append("class Ricaricami2004CorpusTest {")
lines.append("    @Test")
lines.append("    fun corpusSnapshots() {")
lines.append("        val failures = mutableListOf<String>()")
lines.append("        fun check(caseName: String, what: String, expected: Any?, actual: Any?) {")
lines.append("            if (expected != actual) failures += \"$caseName $what expected=$expected actual=$actual\"")
lines.append("        }")
lines.append("        for (case in CORPUS) {")
lines.append("            val pages = case.dump.trim().split(Regex(\"\\\\s+\")).map {")
lines.append("                UltralightPage(ImmutableByteArray.fromHex(it))")
lines.append("            }")
lines.append("            val card = UltralightCard(cardModel = \"MF0UL21\", pages = pages, counters = case.counters)")
lines.append("            check(case.name, \"check\", true, Ricaricami2004UltralightTransitFactory.check(card))")
lines.append("            val data = Ricaricami2004UltralightTransitFactory.parseTransitData(card)")
lines.append("            check(case.name, \"rides\", case.rides, data.rides)")
lines.append("            check(case.name, \"block\", case.block, data.block)")
lines.append("            check(case.name, \"eventCounter\", case.eventCounter, data.eventCounter)")
lines.append("            val expectedDesc = case.descriptorHex?.toLong(16)?.toInt()")
lines.append("            check(case.name, \"descriptor\", expectedDesc, data.contractDescriptor)")
lines.append("            check(case.name, \"tariff\", case.tariff, data.tariffName)")
lines.append("            check(case.name, \"tapCount taps=${data.taps}\", case.taps.size, data.taps.size)")
lines.append("            case.taps.zip(data.taps).forEach { (exp, tap) ->")
lines.append("                check(case.name, \"tap slot\", exp.slot, tap.slot)")
lines.append("                check(case.name, \"tap minutes\", exp.minutes, tap.timeMinutes)")
lines.append("                check(case.name, \"tap kind\", exp.kind, tap.kindCode)")
lines.append("                check(case.name, \"tap station\", exp.station, tap.stationCode)")
lines.append("                check(case.name, \"tap reader\", exp.reader, tap.reader)")
lines.append("            }")
lines.append("        }")
lines.append("        assertTrue(failures.isEmpty(), failures.joinToString(\"\\n\"))")
lines.append("    }")
lines.append("}")
open(DST,"w",encoding="utf-8",newline="\n").write("\n".join(lines)+"\n")
print("wrote", DST)

