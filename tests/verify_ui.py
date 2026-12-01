"""Static constant propagation on the four route-preference methods in a baksmali dump."""
import ast
import re
import sys
from pathlib import Path

root = Path(sys.argv[1])
pkg = root / "com/easd/app"
src = (pkg / "audio/AudioRoute.smali").read_text()

def method(text, name):
    found = re.search(r'^\.method [^\n]* ' + re.escape(name) + r'\([^\n]*\n(.*?)^\.end method', text, re.M | re.S)
    assert found, name
    return found[1]

def graph(body):
    insns, labels = [], {}
    for line in body.splitlines():
        line = line.split("#",1)[0].strip()
        if line.startswith(":"):
            labels[line] = len(insns)
        elif line and not line.startswith("."):
            insns.append(line)
    return insns, labels

methods = {m:graph(method(src,m)) for m in ("load","setMode","set","loadedMixKind","isBtMix")}
def walk(m, args, prefs, fields):
    ins, labels = methods[m]
    reg = {f"p{i}":v for i,v in enumerate(args)}
    ip = 0
    result = None
    for _ in range(120):
        insn = ins[ip]
        ip += 1
        op, _, operands = insn.partition(" ")
        a = operands.split(", ")
        if op.startswith("const-string"):
            reg[a[0]] = ast.literal_eval(operands.split(", ",1)[1])
        elif op.startswith("const"):
            reg[a[0]]=int(a[1],0)
        elif op.startswith("move-result"):
            reg[a[0]] = result
        elif op == "move":
            reg[a[0]] = reg[a[1]]
        elif op.startswith("sget"):
            reg[a[0]] = fields.get(a[1].split("->")[1],0)
        elif op.startswith("sput"):
            fields[a[1].split("->")[1]] = reg[a[0]]
        elif op.startswith("goto"):
            ip=labels[a[0]]
        elif op.startswith("if-"):
            val=reg[a[0]]
            if len(a)==3:
                other=reg[a[1]]
                take={"if-eq":val==other,"if-ne":val!=other,"if-lt":val<other,"if-gt":val>other,"if-le":val<=other}[op]
            else:
                take={"if-eqz":val==0,"if-nez":val!=0,"if-gez":val>=0,"if-ltz":val<0}[op]
            if take:
                ip=labels[a[-1]]
        elif op.startswith("invoke"):
            name=operands.split("->")[1].split("(")[0]
            parms=[reg[v] for v in operands.split("{",1)[1].split("}")[0].split(", ") if v]
            if name in methods:
                result=walk(name,parms,prefs,fields)
            elif name=="prefs" or name=="edit":
                result=prefs
            elif name in ("getInt","getBoolean"):
                result=prefs.get(parms[1],parms[2])
            elif name=="contains":
                result=parms[1] in prefs
            elif name in ("putInt","putBoolean"):
                prefs[parms[1]]=parms[2]
                result=prefs
            elif name in ("commit","clearLegacyCallbacks"):
                result=None
            else:
                raise AssertionError(insn)
        elif op=="return-void":
            return None
        elif op=="return":
            return reg[a[0]]
        else:
            raise AssertionError(insn)
    raise AssertionError("cyclic path")

def state(fields):
    return tuple(fields.get(k,0) for k in ("mode:I","mixKind:I","btSelected:Z"))
counter=0
for pref, mode in [({},4),({"route_navi":True},0),({"route_navi":False},1),({"route_mode":-1},0)] + [
    ({"route_navi":False,"route_mode":choice},choice) for choice in range(5)
]:
    for kind in range(6):
        prefs=dict(pref)
        fields={}
        walk("load",[None],prefs,fields)
        fields["mixKind:I"]=walk("loadedMixKind",[kind],prefs,fields)
        assert state(fields)==((3,6,1) if mode==4 else (mode,kind,0)),(prefs,fields)
        walk("set",[None,4],prefs,fields)
        walk("set",[None,4],prefs,fields)
        assert state(fields)==(3,6,1) and prefs["route_mode"]==4
        walk("set",[None,0],prefs,fields)
        assert state(fields)==(0,kind,0) and prefs["route_mode"]==0 and prefs["route_navi"]
        counter+=1
def contains(file,meth,*calls):
    text=method((pkg / (file+'.smali')).read_text(),meth)
    for call in calls:
        assert call in text,(file,meth,call)
    return text

contains("ui/BtMixChoice","onClick","0x4","->access$4300(")
contains("ui/MainActivity","access$4300","->setRoute(")
contains("ui/MainActivity","onCreate","->addBtMixChoice(")
contains("ui/MainActivity","addBtMixChoice","Lcom/easd/app/ui/BtMixChoice;","->setOnClickListener(")
contains("Settings","load","->loadedMixKind(")
contains("audio/AudioRoute","clearLegacyCallbacks","RouteCycle;->clearForBtChange(","SoundSwitch;->clearForBtChange(","AudioWatch;->clearForBtChange(")
for cls,method_name in [("RouteCycle","schedule"),("RouteCycle","soundOn"),("RouteCycle","runOrder"),("RouteCycle$3","run"),("RouteCycle$3$1","run"),("SoundSwitch$1","run"),("AudioWatch","check")]:
    full=(pkg / ("audio/"+cls+".smali")).read_text()
    if method_name=='schedule':
        full=re.sub(r'^\.method [^\n]* schedule\(Ljava/lang/String;J\)V.*?^\.end method','',full,flags=re.M|re.S)
    body=method(full,method_name)
    g=body.index("->isBtMix()Z")
    for side in ["->postDelayed(","->setEnabled(","->setAudioMode(","->setStreamVolume(","->access$700(","->startAudio("]:
        assert side not in body[:g]
    assert any(i in body[g:] for i in ("return-void","monitor-exit"))
event=contains("audio/AudioWatch","event","->event(Ljava/lang/String;)V","->isBtMix()Z","->postDelayed(")
assert event.index("TmEffectBus;->event") < event.index("RouteCycle;->event") < event.index("->isBtMix") < event.index("->postDelayed")
contains("audio/RouteCycle","clearForBtChange","->removeCallbacksAndMessages(")
contains("audio/SoundSwitch","clearForBtChange","->removeCallbacksAndMessages(")
contains("audio/AudioWatch","clearForBtChange","->CHECK:","->removeCallbacks(")
manual=contains("audio/RouteCycle","runNow","->isBtMix(","->setEnabled(","->schedule(")
assert manual.index("->isBtMix") < manual.index("->setEnabled") < manual.index("return-void") < manual.index("->schedule")
print(f"{counter} route preference cases and trial UI/callback boundaries passed (static analysis).")
button = contains("ui/BtMixRetry", "onClick", "AudioRoute;->isBtMix()", "TmEffectBus;->requestRetry()", "Toast;->show()")
assert re.search(r"if-nez [^\n]+, (:\w+).*?goto(?:/\w+)? (:\w+).*?\n\s*\1\n\s*invoke-static \{\}, [^\n]+->requestRetry", button, re.S)
contains("ui/MainActivity", "onCreate", "->addBtMixRetry(")
contains("ui/MainActivity", "addBtMixRetry", "->expBox:", "Lcom/easd/app/ui/BtMixRetry;", "->setOnClickListener(")
write = contains("audio/CabinTrack", "write", "TmPcmMeter;->prepare(", "AudioTrack;->write(", "TmPcmMeter;->written(")
assert write.index("->prepare(") < write.index("AudioTrack;->write(") < write.index("->written(")
scan = (pkg / "vehicle/SignalScan.smali").read_text()
report_method = next(body for body in re.findall(
    r"^\.method [^\n]* writeUsb\([^\n]+\n(.*?)^\.end method", scan, re.M | re.S
) if "rawEngSpeed:Ljava/lang/String;" in body)
assert re.search(r"TmEffectBus;->report\(\)Ljava/lang/String;\s+move-result-object (\w+)\s+"
                 r"invoke-virtual \{\w+, \1\}, Ljava/io/Writer;->write", report_method)
print("BT MIX retry button, PCM ramp and USB diagnostic wiring verified.")
controls = contains("ui/MainActivity", "onCreate", "->addTrialButton(I)")
assert controls.count("->addTrialButton(I)") == 2
contains("ui/TrialAction", "onClick", "Settings;->usbDir()", "ParkedAudio;->start(", "DriveTrace;->toggle(")
tick = contains("service/EngineSoundService", "step", "ParkedAudio;->testing()", "->observeTrialPark()",
                "->recordTrialSnapshot(", "DriveTrace;->recording()", "->startAudio()")
assert tick.index("->observeTrialPark()") < tick.index("->recordTrialSnapshot(") < tick.index("->startAudio()")
contains("service/EngineSoundService", "observeTrialPark", "->gearOk:Z", "->shifter:I", "->speedOk:Z",
         "ParkedAudio;->observe(ZFZ)")
contains("service/EngineSoundService", "recordTrialSnapshot", "->labTmu()", "->outRpm:F",
         "Gearbox;->gear:I", "DriveTrace;->sample(")
contains("service/EngineSoundService", "onDestroy", "ParkedAudio;->abort()", "DriveTrace;->stop()")
print("Parked-only playback and passive drive trace service integration verified.")
