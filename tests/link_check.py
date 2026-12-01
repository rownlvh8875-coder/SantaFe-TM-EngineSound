"""Check newly introduced local DEX member references against local definitions."""
import re
import sys
from pathlib import Path
PAT=re.compile(r'(Lcom/easd/[^;\s]+;)->([^\s,}]+)')
def collect(root):
    members=set(); references=set()
    for p in Path(root).rglob('*.smali'):
        src=p.read_text()
        cls=re.search(r'^\.class (?:[^\n]* )?(L[^;]+;)$',src,re.M)[1]
        members.update((cls,x.split()[-1]) for x in re.findall(r'^\.method (.*)$',src,re.M))
        members.update((cls,x.split(' = ')[0].split()[-1]) for x in re.findall(r'^\.field (.*)$',src,re.M))
        references.update(PAT.findall(src))
    return members,references
_,old=collect(sys.argv[1])
defs,new=collect(sys.argv[2])
introduced=new-old
missing=introduced-defs
assert not missing,sorted(missing)
print('All',len(introduced),'new in-app DEX method and field references resolve.')
