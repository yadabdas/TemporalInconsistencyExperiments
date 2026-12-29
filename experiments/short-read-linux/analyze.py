from pathlib import Path
import json,csv,collections,statistics,datetime
root=Path(__file__).resolve().parent
def load(n):
    return sorted((json.loads(l) for p in (root/n).glob('*.jsonl') for l in p.open()),key=lambda e:e['nanoTime'])
def read(n):return list(csv.DictReader((root/(n+'.csv')).open()))
def write(n,rows):
    with (root/(n+'.csv')).open('w',newline='') as f:
        w=csv.DictWriter(f,fieldnames=list(rows[0]));w.writeheader();w.writerows(rows)
def utc(t):return datetime.datetime.fromisoformat(t.replace('Z','+00:00'))
def ms(e,origin):return round((utc(e['timestamp'])-utc(origin)).total_seconds()*1000,3) if e else None
def delta(e,o):return round((e['nanoTime']-o['nanoTime'])/1e6,3) if e and o else None
def med(rs,k):
    vs=[r[k] for r in rs if r[k]!=None]
    return round(statistics.median(vs),2) if vs else None
marks={}
for l in (root/'journal.log').read_text().splitlines():
 a=l.split()
 if not a:continue
 if a[0]=='start':m=marks[a[1],int(a[2])]={}
 if a[0] in ('drop','restore'):m[a[0]]=a[2]
 if 'DROP' in a and int(a[0]):m[a[-1]]=int(a[0])
n=max(i for _,i in marks)
assert len(marks) in (3,15) and all(len(m)==4 for m in marks.values())
srv={e['requestId']:e for e in load('jetty') if e['type']=='requestArrival'}
obs=[];pool=read('pool')
for path in sorted(root.glob('*-*-*-*.json')):
 name=path.stem
 impl,ling,ka,mode=name.split('-')
 l='-1' if ling=='off' else ling
 es=load(name)
 starts=[e for e in es if e['type']=='requestStart']
 assert len(starts)==2*n+1,name
 for e in es:
  if e['type']=='connectionOpened':
   eff=e['attributes']['effective']
   assert eff['SO_KEEPALIVE']==(ka=='true') and eff['SO_LINGER']==int(l),eff
   assert [eff[k] for k in ('TCP_KEEPIDLE','TCP_KEEPINTERVAL','TCP_KEEPCOUNT')]==[1,1,3]
 for i in range(1,n+1):
  m=marks[l,i]
  s,h=starts[2*i-1:2*i+1]
  q={e['type']:e for e in es if e['requestId']==s['requestId']}
  rec={e['type']:e for e in es if e['requestId']==h['requestId']}
  d=q['callerComplete']; cid=d['connectionId']
  c={e['type']:e for e in es if e['connectionId']==cid}
  close=c['connectionClosed'];release=q['connectionReleased']
  assert d['outcome']=='timeout' and ('deadlineExpired' in q)==(mode=='deadline'),d
  assert ms(srv[s['requestId']],m['drop'])<0 and ms(d,m['restore'])<0
  ok=rec['callerComplete']['outcome']=='ok'
  assert ms(h,m['restore'])>=0 and ok==(h['requestId'] in srv)
  if ms(close,m['restore'])>0:close=None
  samples=[x for x in pool if x['client']==name and int(x['round'])==i]
  assert float(samples[0]['leased'])==1 and float(samples[-1]['available'])==1,samples
  obs.append(dict(impl=impl,mode=mode,ka=ka,linger=ling,trial=i,id=s['requestId'],cid=cid,caller=delta(d,s),release=delta(release,s),close=delta(close,s),releaseLag=delta(release,d),closeLag=delta(close,d),recovery=delta(rec['callerComplete'],h),reused='connectionReused' in q,ok=ok,recError=rec['callerComplete']['attributes'].get('exception','').split(':')[0],leasedAtRestore=samples[-3]['leased'],lateHeaders=delta(q.get('responseHeaders'),s),exception=d['attributes']['exception']))
assert len(obs)==8*len(marks)
write('observations',obs)
for keys,filename in [(('mode','impl','ka','linger'),'summary'),(('mode','impl'),'aggregate')]:
 groups=collections.defaultdict(list)
 for x in obs:groups[tuple(x[k] for k in keys)].append(x)
 rows=[]
 for k,rs in groups.items():
  rows.append(dict(**dict(zip(keys,k)),n=len(rs),**{j:med(rs,j) for j in ['caller','release','close','releaseLag','closeLag','recovery']},maxReleaseLag=max(x['releaseLag'] for x in rs),successful=sum(x['ok'] for x in rs),closed=sum(x['close']!=None for x in rs)))
 write(filename,rows)
print(collections.Counter((x['reused'],x['ok'],x['exception']) for x in obs))
groups=collections.defaultdict(list)
for line in (root/'sockets.txt').read_text().splitlines():
 l,i,t,idx,local,remote,state,*rest=line.split()
 if i=='0':continue
 g=groups[l,int(i)]
 if not g or int(t)-g[-1][0]>40:g.append((int(t),{},{}))
 if remote.endswith(':46A0'):g[-1][1][local]=state
 if local.endswith(':46A0'):g[-1][2][remote]=state
out=[]
for key,g in groups.items():
 old={p for p,q in g[0][1].items() if q=='01'}
 t,v,s=g[-3]
 out.append(dict(linger=key[0],trial=key[1],original=len(old),atMs=t,clientRemaining=len(old&v.keys()),serverEstablished=sum(s.get(p)=='01' for p in old),timeWait=sum(any(x.get(p)=='06' for _,x,_ in g[:-2]) for p in old),**marks[key]))
write('tcp',out)
