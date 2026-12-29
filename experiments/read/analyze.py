from pathlib import Path
from statistics import median
from collections import Counter,defaultdict
import json, csv, sys
root=Path(__file__).resolve().parent
def read(name):
    return sorted([json.loads(line) for p in (root/name).glob('*.jsonl') for line in p.open() if line.endswith('\n')],key=lambda x:x['nanoTime'])
def write(file,rows):
    with (root/file).open('w',newline='') as out:
        w=csv.DictWriter(out,fieldnames=rows[0].keys());w.writeheader();w.writerows(rows)
def gap(b,a):
    if a and b: return (b['nanoTime']-a['nanoTime'])/1e6
def stat(group,key,fn=median):
    vals=[r[key] for r in group if r[key]!=None]
    return round(fn(vals),3) if vals else None
def index(data,k):
    idx=defaultdict(dict)
    for e in data:
        if e[k]:idx[e[k]][e['type']]=e
    return idx
jet=read('jetty')
srv=index(jet,'requestId')
sconn=index(jet,'connectionId')
run=jet[0]['experimentId']
phases={int(r['version']):r['scenario'] for r in csv.DictReader((root/'pool.csv').open())}
partial='--partial' in sys.argv
rows=[]
for impl in ['classic','async']:
    for evict in (200,3000):
        name=f'{impl}-{evict}'
        data=read(name)
        assert all(e['experimentId']==run for e in data)
        req=index(data,'requestId')
        conn=index(data,'connectionId')
        for v,phase in phases.items():
            starts=[e for e in data if e['type']=='requestStart' and e['version']==v]
            length=4 if phase=='idle' else 6
            if not partial:assert len(starts)==5*length
            cfg=next(e['attributes'] for e in data if e['type']=='configuration' and e['version']==v)
            assert cfg['pool']['evictIdleMs']==evict
            for i,a in enumerate(starts):
                rid=a['requestId']
                q=req[rid]
                done=q.get('callerComplete')
                if partial and not done:continue
                assert done
                lease=q.get('acquisitionComplete')
                release=q.get('connectionReleased')
                assigned=q.get('connectionAssigned')
                cid=assigned['connectionId'] if assigned else None
                close=conn[cid].get('connectionClosed')
                remote=srv.get(rid,{})
                arrival=remote.get('requestArrival')
                scid=arrival['connectionId'] if arrival else None
                if not partial and lease:assert close and release and assigned and arrival and sconn.get(scid,{}).get('connectionClosed'),(name,rid,q)
                if arrival:assert arrival['version']==v
                rows.append(dict(phase=phase,version=v,impl=impl,evict=evict,round=i//length,group='initial' if i%length<4 else 'queued',requestId=rid,connectionId=cid,serverId=scid,
                    read=cfg['http']['socketReadMs'],response=cfg['http']['responseMs'],deadline=cfg['app']['deadlineMs'],
                    serverRequestIdle=arrival['attributes']['effectiveIdleMs'] if arrival else None,
                    outcome=done['outcome'],exception=done['attributes'].get('exception',''),acqfail=int('acquisitionFailed' in q),cancel=int('cancellationStart' in q),
                    wait=gap(lease or q.get('acquisitionFailed'),q.get('acquisitionStart')),hold=gap(release,lease),caller=gap(done,a),
                    observed=gap(q.get('timeout'),assigned),released=gap(release,assigned),closed=gap(close,assigned),
                    releaseLag=gap(release,done),closeLag=gap(close,done),idleAfterRelease=gap(close,release),
                    serverComplete=gap(remote.get('requestComplete'),arrival),serverClose=gap(sconn.get(scid,{}).get('connectionClosed'),remote.get('requestComplete'))))
if not partial:
    assert len(rows)==800
    write('requests.csv',rows)
    assert len(srv)==sum(r['serverId']!=None for r in rows)
    print('Jetty',len(srv),Counter(e['type'] for e in jet),Counter(e['outcome'] for e in jet if e['type']=='requestComplete'))
measured=[r for r in rows if r['round']>0]
summary=[]
for phase in phases.values():
    for impl in ('classic','async'):
        for group in ['initial','queued']:
            for evict in (200,3000,'both'):
                g=[r for r in measured if r['impl']==impl and r['phase']==phase and r['group']==group and evict in ('both',r['evict'])]
                if not g:continue
                s=dict(phase=phase,impl=impl,group=group,evict=evict,n=len(g),acqfail=sum(r['acqfail'] for r in g),cancel=sum(r['cancel'] for r in g))
                for key in ('wait','hold','caller','observed','released','closed','releaseLag','closeLag','idleAfterRelease','serverComplete','serverClose'):
                    s[key]=stat(g,key)
                for key in ('releaseLag','closeLag','hold'):s[key+'Max']=stat(g,key,max)
                summary.append(s)
                if evict=='both' and phase!='idle' or phase=='idle' and evict!='both':
                    print(phase,impl,group,evict,*[s[k] for k in ('n','acqfail','wait','hold','caller','releaseLagMax','closeLagMax','idleAfterRelease','serverClose')])
if not partial:write('summary.csv',summary)
