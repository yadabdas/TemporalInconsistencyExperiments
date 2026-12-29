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
assert len(marks)==20 and all(len(m)==4 for m in marks.values())
pool=read('pool')
srv=collections.defaultdict(dict)
for e in load('jetty'):srv[e['requestId']][e['type']]=e
tcp=collections.defaultdict(list)
for line in (root/'sockets.txt').read_text().splitlines():
 a=line.split()
 if a[0]=='sample':
  v={};tcp[a[1],int(a[2])].append((a[4],v))
 elif a[5].endswith(':46A0'):v[int(a[4].split(':')[-1],16)]=a[6]
obs=[]
for path in sorted(root.glob('async-*.json')):
 name=path.stem
 _,ver,policy,ka,mode=name.split('-')
 version='5.5.2' if ver=='old' else '5.7'
 cfg=json.loads(path.read_text())
 assert cfg['http']['socketReadMs']==6000 and cfg['pool']['maxTotal']==1 and cfg['app']['deadlineMs']==(1500 if mode=='deadline' else 0)
 log=(root/(name+'.log')).read_text()
 assert 'httpclient5-'+version+'.jar' in log
 if 'ERROR' in log:print('log warning',name)
 trace=sorted([line.split() for line in log.splitlines() if line.startswith('TRACE ')],key=lambda row:int(row[1]))
 es=load(name)
 starts=[e for e in es if e['type']=='requestStart']
 assert len(starts) in (42,43)
 for i in range(1,21):
  key=('-1',i)
  mark=marks[key]
  s,h=starts[-40:][2*i-2:2*i]
  q,r=[{e['type']:e for e in es if e['requestId']==u['requestId']} for u in (s,h)]
  sid=s['requestId'];hid=h['requestId']
  d=q['callerComplete']; cid=d['connectionId']
  con={e['type']:e for e in es if e['connectionId']==cid}
  a=con['connectionOpened']['attributes'];port=a['port'];opt=a['effective']
  assert opt['SO_KEEPALIVE']==(ka=='true') and opt['SO_LINGER']==int(key[0])
  assert [opt[k] for k in ['TCP_KEEPIDLE','TCP_KEEPINTERVAL','TCP_KEEPCOUNT']]==[1,1,3]
  assert q['acquisitionComplete']['attributes']['connected']==(policy=='reuse'),(name,i)
  assert ('connectionReused' if policy=='reuse' else 'connectionAssigned') in q
  assert 'deadlineExpired' in q and 'cancelReturn' in q
  ss=srv[sid];rr=srv[hid]
  def rel(time):return round((utc(time)-utc(s['timestamp'])).total_seconds()*1000,3)
  assert ms(ss['requestArrival'],mark['drop'])<0 and ms(ss['responseStart'],mark['drop'])>0
  assert ms(d,mark['restore'])<0 and ms(h,mark['restore'])>=0 and d['outcome']=='timeout'
  dr=rel(mark['drop']);rest=rel(mark['restore'])
  samples=[x for x in pool if x['client']==name and int(x['round'])==i]
  states=[(rel(t),v.get(port)) for t,v in tcp[key] if rel(t)<rest]
  assert states[0][1]=='01',(name,i,states)
  last=max(t for t,state in states if state=='01')
  gone=next((t for t,state in states if t>last and not state),None)
  close=con.get('connectionClosed')
  if close and ms(close,mark['restore'])>=0:close=None
  cancel=q.get('cancelReturn',{}).get('attributes',{})
  def ns(k):return round((cancel[k]-s['nanoTime'])/1e6,3) if cancel else None
  def at(k):return delta(q.get(k),s)
  def server(k):return ms(ss.get(k),s['timestamp'])
  def follow(k):return delta(r.get(k),h)
  outcome=r['callerComplete']
  def inTrial(e):return s['nanoTime'] <= int(e[1]) < h['nanoTime']
  calls=[e for e in trace if inTrial(e)]
  def stage(op,label=None):
   return next((round((int(e[1])-s['nanoTime'])/1e6,4) for e in calls if e[3]==op and (label is None or e[5]==label)),None)
  dest=next((e[5] for e in calls if e[3]=='target'),None)
  traceid=next((e[4] for e in calls if e[3]=='target'),None)
  base=s['nanoTime']
  if traceid: assert cancel['dep'].endswith('#'+traceid),(name,i,traceid,cancel)
  obs.append(dict(version=version,mode=ver,policy=policy,ka=ka,trial=i,request=sid,followId=hid,port=port,reused='connectionReused' in q,
    acquisitionStart=at('acquisitionStart'),acquired=at('acquisitionComplete'),reuse=at('connectionReused'),arrival=server('requestArrival'),drop=dr,serverResponse=server('responseStart'),serverWrite=server('writeComplete'),
    deadline=at('deadlineExpired'),cancelStart=at('cancellationStart'),invoke=ns('before'),cancelReturned=ns('after'),cancelToRelease=round(at('connectionReleased')-ns('before'),3) if cancel else None,accepted=cancel.get('accepted'),cancelCost=round(ns('after')-ns('before'),3) if cancel else None,
    timeout=at('timeout'),caller=at('callerComplete'),release=at('connectionReleased'),held=delta(q['connectionReleased'],q['acquisitionComplete']),lag=delta(q['connectionReleased'],d),close=delta(close,s),lastEstablished=last,firstAbsent=gone,
    within100=abs(delta(q['connectionReleased'],d))<=100,reactorTimeout=delta(con.get('sessionTimeout'),s),reactorFailure=delta(con.get('sessionFailure'),s),
    restore=rest,leased=float(samples[-3]['leased']),headers=at('responseHeaders'),status=q.get('responseHeaders',{}).get('attributes',{}).get('status'),
    followStart=delta(h,s),followFromRestore=ms(h,mark['restore']),followAcquireStart=follow('acquisitionStart'),followAcquire=follow('acquisitionComplete'),followFailure=follow('acquisitionFailed'),followOpen=follow('connectionAssigned'),
    followWait=delta(r.get('acquisitionFailed',r.get('acquisitionComplete')),r.get('acquisitionStart')),followArrival=ms(rr.get('requestArrival'),h['timestamp']),followHeaders=follow('responseHeaders'),followRelease=follow('connectionReleased'),followCaller=follow('callerComplete'),
    followSuccess=outcome['outcome']=='ok',error=outcome['attributes'].get('exception','').split(':')[0],endAvailable=float(samples[-1]['available'])))
  obs[-1].update(dep=cancel['dep'],target=dest,connectSet=stage('set','connectEndpoint'),executeSet=stage('set','execute'),late=stage('lateRegistration'),targetAt=stage('target'),innerFalse=stage('nested.result.false'),innerTrue=stage('nested.result.true'),httpCancel=stage('HttpAsyncMainClientExec$1.cancel'),discard=stage('InternalHttpAsyncExecRuntime.discardEndpoint'))
assert len(obs)==160
write('observations',obs)

groups=collections.defaultdict(list)
for x in obs:groups[x['mode'],x['ka']].append(x)
out=[]
for (mode,ka),rs in sorted(groups.items()):
 assert len(rs)==20
 counts=collections.Counter((x['target'],x['dep'].split('#')[0].split('/') [0].split('.')[-1],x['within100']) for x in rs)
 print(mode,ka,counts)
 out.append(dict(mode=mode,ka=ka,n=len(rs),**{k:med(rs,k) for k in ['caller','release','lag','close','cancelCost']},prompt=sum(x['within100'] for x in rs),recovery=sum(x['followSuccess'] for x in rs),maxLag=max(x['lag'] for x in rs)))
write('summary',out)
