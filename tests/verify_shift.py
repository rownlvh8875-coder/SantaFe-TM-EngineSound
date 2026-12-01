"""Inspect the disassembled methods. No Android or app code is executed."""
import math
from pathlib import Path
import re
import struct
import sys

def method(src, name):
    pattern = r'(?ms)^\.method [^\n]* ' + re.escape(name) + r'\([^\n]*\n(.*?)^\.end method'
    return re.search(pattern, src).group(1)

def field_writes(method_body, value, previous=None):
    # A tiny evaluator for only the instructions in the style selector. Refuse
    # unexpected opcodes so its results cannot silently change between builds.
    lines=[l.partition('#')[0].strip() for l in method_body.splitlines()]
    lines=[l for l in lines if l and not l.startswith('.')]
    labels={l:i for i,l in enumerate(lines) if l.startswith(':')}
    regs={'p0':value}; fields=dict(exp=1.2) if previous is None else dict(previous)
    next_line=0
    for _ in range(180):
        line=lines[next_line]
        next_line+=1
        if line.startswith(':'): continue
        op, _, args=line.partition(' ')
        parts=args.split(', ')
        if op.startswith('const'):
            regs[parts[0]]=int(parts[1].removesuffix('L'),0)
        elif op=='move':
            regs[parts[0]]=regs[parts[1]]
        elif op in ('sput','sput-wide','sget'):
            name,kind=parts[1].split('->')[1].split(':')
            if op=='sget':
                assert kind=='I'
                regs[parts[0]]=fields[name]
            else:
                n=regs[parts[0]]
                if kind=='D': n=struct.unpack('>d',n.to_bytes(8,'big'))[0]
                if kind=='F': n=struct.unpack('>f',n.to_bytes(4,'big'))[0]
                fields[name]=n
        elif op in ('if-gez','if-nez','if-le','if-ne','if-eq'):
            a=regs[parts[0]]
            if len(parts)==2:
                jump=(a>=0) if op=='if-gez' else (a!=0)
            else:
                b=regs[parts[1]]
                jump={'if-le':a<=b,'if-ne':a!=b,'if-eq':a==b}[op]
            if jump: next_line=labels[parts[-1]]
        elif op=='goto':
            next_line=labels[parts[0]]
        elif op=='invoke-static':
            assert args=='{}, Lcom/easd/app/model/ShiftMap;->combine()V'
        elif op=='return-void':
            return fields
        else:
            raise AssertionError(line)
    raise AssertionError('selector did not return')

def verify(original, modified):
    treeroot=Path('com/easd/app')
    def read(root,path): return (root/treeroot/path).read_text()
    old=read(original,'service/EngineSoundService.smali')
    new=read(modified,'service/EngineSoundService.smali')
    check='Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z'
    assert method(old,'onStartCommand').count(check)==1
    assert method(new,'onCreate').count(check)==1
    start=method(new,'onStartCommand')
    assert check not in start and re.search(r'const/4 (\w+), 0x1\s+return \1',start)
    assert '->removeCallbacks(Ljava/lang/Runnable;)V' in method(new,'onDestroy')
    assert '->postDelayed(Ljava/lang/Runnable;J)Z' in read(original,'service/EngineSoundService$1.smali')
    src='model/ShiftMap.smali'
    original_style=method(read(original,src),'applyStyle')
    newstyle=method(read(modified,src),'applyStyle')
    fields=field_writes(newstyle,4)
    assert fields['style']==4
    for load in (0,.1,.25,.5,.9,1.0):
        curve=load*math.sqrt(load)
        assert math.isclose(fields['upBase']+fields['upSpan']*load**fields['exp'], 1500+5700*curve)
        assert math.isclose(fields['downBase']+fields['downSpan']*load**fields['exp'], 1000+3200*curve)
    for i in (-1,0,1,2,3,5,999):
        assert field_writes(newstyle,i,fields)==field_writes(original_style,i)
    for f in ('upAt','downAt'):
        assert method(read(original,src),f)==method(read(modified,src),f)
    ui=read(modified,'ui/MainActivity.smali')
    ui=ui[ui.index('"Shifting"'):ui.index('->shiftStyle:I',ui.index('"Shifting"'))]
    assert re.search(r'const/4 v0, 0x5\s+new-array v3, v0, \[Ljava/lang/String;',ui)
    assert [int(i) for i in re.findall(r'const/4 v0, 0x([0-9]+)\s+const-string v1,',ui)]==list(range(5))
    assert '"Legacy 1.1"' in ui and 'Follow drive mode' in ui
    listener=method(read(original,'ui/MainActivity$36.smali'),'on')
    for needle in ('->shiftStyle:I', '"shift_style"', '->put(Ljava/lang/String;Ljava/lang/Object;)V', '->apply()V'):
        assert needle in listener
    saved=read(original,'Settings.smali')
    assert '"shift_style"' in saved and '->applyStyle(I)V' in method(saved,'apply')
    print('Verified one scheduled model tick, sticky restarts, listener persistence path, original styles after legacy, and legacy up/down curves at six loads.')

if __name__=='__main__':
    verify(*(Path(p) for p in sys.argv[1:]))
