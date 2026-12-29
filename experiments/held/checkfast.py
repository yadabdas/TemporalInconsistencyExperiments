from pathlib import Path
from collections import Counter
import csv,sys
for folder in map(Path,sys.argv[1:]):
 rows=[]
 for f in sorted(folder.glob('*.log')):
  data=f.read_text().splitlines()
  ts=sorted([e.split() for e in data if e.startswith('TRACE ')],key=lambda a:int(a[1]))
  targets={t[4]:t[5] for t in ts if t[3]=='target'}
  runs=[s.split() for s in data if s.startswith("ROW ")]
  print(f,len(runs),Counter((s[5].split('/') [0].split('.')[-1],s[8]) for s in runs),Counter(targets.values()))
  if not runs: print(data[-4:])
  k=0
  for i,s in enumerate(runs):
   _,trial,start,cancel,sample,kind,obj,accepted,leased=s
   start=int(start);cancel=int(cancel);sample=int(sample)
   assert accepted=='true'
   while k<len(ts) and int(ts[k][1])<start:k+=1
   events=[]
   while k<len(ts) and int(ts[k][1])<sample:events.append(ts[k]);k+=1
   def at(action,role=None):
    return next((round((int(e[1])-start)/1e6,5) for e in events if e[3]==action and (not role or e[5]==role)),None)
   target=targets.get(obj)
   if f.name.startswith('trace') and not target:raise ValueError(s)
   rows.append(dict(file=f.name,i=trial,target=target,kind=kind,connect=at('set','connectEndpoint'),execute=at('set','execute'),cancel=(cancel-start)/1e6,innerFalse=at('nested.result.false'),httpCancel=at('HttpAsyncMainClientExec$1.cancel'),discard=at('InternalHttpAsyncExecRuntime.discardEndpoint'),sample=(sample-start)/1e6,leased=int(leased)))
 if rows:
  with (folder/'fast.csv').open('w') as out:
   w=csv.DictWriter(out,fieldnames=list(rows[0]));w.writeheader();w.writerows(rows)
