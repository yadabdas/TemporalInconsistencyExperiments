"""Render the latest completed experiments. No reference results are imported."""
import csv
from pathlib import Path
from statistics import median


root = Path(__file__).resolve().parents[1]
doc = root / 'doc'
doc.mkdir(exist_ok=True)
runs = {}
def load(name, file='observations', n=None):
    if name not in runs:
        runs[name] = max((root/'events').glob(name+'-*'), key=lambda p:p.stat().st_mtime)
    with (runs[name]/(file+'.csv')).open() as f:
        rows=list(csv.DictReader(f))
    if n is not None and len(rows)!=n: raise ValueError((name,len(rows),n))
    return rows

def pick(rows, **filters):
    return [r for r in rows if all(r[k]==v for k,v in filters.items())]
def fmt(x):
    if x is None or x=='': return '—'
    if isinstance(x,str) and '.' in x and x.replace('.','',1).lstrip('-').isdigit() and x not in ('5.7',): x=float(x)
    return f'{x:,.2f}' if isinstance(x,float) else str(x)
def med(rows,key):
    values=[float(r[key]) for r in rows if r[key]]
    return median(values) if values else None
def table(title,head,rows):
    out.extend(['', '## '+title,'','| '+head+' |','|---|'+'---:|'*head.count('|')])
    for row in rows:
        assert len(row)==head.count('|')+1
        out.append('| '+' | '.join(map(fmt,row))+' |')
def note(s):out.extend(['',s])
def ka(x):return 'On' if x=='true' else 'Off'
def ratio(x,n):return f'{x}/{n}'
out=['# SO_TIMEOUT experiments · independent rerun','',
'All times are milliseconds. Each column gives a separate median unless marked otherwise. Warm-ups are excluded. Caller completion, pool release and client disconnect are distinct events timed from submission. Disconnect does not establish when TCP state disappeared. A dash means no observation or no applicable event.']
read=load('read-idle','requests',800)
phases={'matched':'500 / 500','long-read':'2,000 / 500','read-only':'2,000 / unset'}
note("**Main finding.** During brief loss, Async 5.5.2 and 5.7 both reported the application deadline near 1.5 seconds. The paired run below separates this caller-visible result from the availability of the only pool slot. The fresh-connection trials test a different race.") 
data=[]
for p,label in phases.items():
    for impl in ('classic','async'):
        for idle in ('200','3000','both'):
            g=[r for r in pick(read,phase=p,impl=impl) if r['round']!='0' and idle in ('both',r['evict'])]
            a=pick(g,group='initial')
            q=pick(g,group='queued')
            fail=pick(q,acqfail='1')
            assert all(not r['serverId'] for r in fail)
            data.append([label,impl.title(),idle,len(a),med(a,'hold'),med(a,'serverComplete'),med(fail,'wait'),ratio(len(fail),len(q))])
table('1. Delayed Jetty response · Table 1 and Appendix 3','Read / response | Client | Idle | Initial n | Lease | Jetty completion | Failed acquisition | Queued failures',data)
note('Jetty delayed headers by 2,600 ms. Each client sent four GETs, then two more 120 ms later. Each setting had one warm-up and four measured batches. “Both” combines the idle settings. Lease starts at acquisition. Failed acquisition starts when the request enters the pool queue. The 800 ms acquisition timeout applied to requests that never reached Jetty. The 500 ms response override kept lease durations near half a second even with a 2,000 ms socket default.')
brief=load('short-read-linux',n=120)
assert all(r['reused']=='True' for r in brief)
table('2. Brief outage · Table 2 and Appendix 4','5.5.2 client | Limit | Caller | Release | Disconnect before restore | Follow-up duration | Succeeded',[
 [r['impl'].title(),r['mode'],r['caller'],r['release'],r['close'],r['recovery'],ratio(r['successful'],r['n'])] for r in load('short-read-linux','aggregate',4)])
note('Jetty waited 600 ms. After receipt, the guest dropped loopback traffic in both directions and restored it at least 2,200 ms after submission. Each one-slot client used a 6,000 ms socket timeout and either a 1,500 ms response timeout or a 1,500 ms application deadline. The follow-up started after restoration. Its duration includes failures. Each group covers five rounds per combination of two keepalive and three linger settings.')
paired=load('paired',n=120)
layers=load('paired','layers',4)
table('3. Shared brief outages · Appendix 5','Async | Limit | Caller | Release | Disconnect before restore | Leased at restore | Follow-ups OK',[
 [r['version'],r['mode'],r['caller'],r['release'],r['close'],ratio(r['leased'],30),ratio(r['followSuccess'],30)] for r in layers])
dl=sorted(pick(layers,mode='deadline'),key=lambda r:r['version'])
table('4. Application deadline by layer','Event | 5.5.2 | 5.7',[[title]+[r[key] for r in dl] for key,title in [
 ('acquired','Acquired'),('arrival','Jetty arrival'),('drop','Packet loss began'),('serverWrite','Jetty local write'),('deadline','Deadline fired'),('invoke','Entered cancel'),('cancelReturned','Returned from cancel'),('accepted','Cancellations accepted out of 30'),('cancelCost','Time inside cancel'),('caller','Caller completed'),('restore','Traffic restored'),('headers','Original response headers'),('release','Pool released'),('lag','Release minus caller'),('followStart','Follow-up submitted'),('followWait','Follow-up pool wait'),('followArrival','Follow-up arrival from its submission'),('followCaller','Follow-up duration')]])
note('Intervals are calculated per request. A negative lag means the release was recorded first. The two versions returned true from cancellation even when the original request continued to occupy the pool. The 5.5.2 follow-ups that failed acquisition never reached Jetty.')
settings=pick(load('paired','settings',24),mode='deadline')
table('5. Socket settings during the paired deadline test','Version | Linger (s) | TCP keepalive | Caller | Release | Follow-ups OK',[
 [r['version'],{'-1':'Off','off':'Off'}.get(r['linger'],r['linger']),ka(r['ka']),r['caller'],r['release'],ratio(r['followSuccess'],5)] for r in sorted(settings,key=lambda r:(r['version'],r['linger'],r['ka']))])
data=[]
for name,n in [('short-read-paired',12),('sustained-pair',24)]:
    rows=load(name,n=n)
    for version in sorted({r.get('version','5.5.2') for r in rows}):
        for policy in ('fresh','reuse'):
            for keep in ('false','true'):
                g=[r for r in pick(rows,policy=policy,ka=keep) if r.get('version',version)==version]
                assert len(g)==3 and all((r['reused']=='True')==(policy=='reuse') for r in g)
                prompt=sum(float(r.get('lag',r.get('releaseLag')))<=100 for r in g)
                ok=sum(r.get('ok',r.get('followSuccess'))=='True' for r in g)
                data.append(['Baseline' if n==12 else 'Paired',version,policy,ka(keep),*[med(g,k) for k in ('caller','release','close')],ratio(prompt,3),ratio(ok,3)])
table('6. Sustained loss · Appendix 6','Run | Async | Connection | TCP keepalive | Caller | Release | Disconnect | Prompt | Follow-ups OK',data)
note('The outage continued until about 6.9 seconds after submission. Idle eviction was 400 ms for fresh connections and 4,000 ms for reuse, with 1,100 ms between rounds. TCP keepalive used one second idle, one second between probes and three probes. Linger was disabled. Prompt means released by 100 ms after caller completion. Each three-trial cell is a small sample. Follow-ups after the long outage test recovery only after the read timeout had elapsed.')
race=load('race',n=160)
modes={'stock':'Stock','trace':'Trace only','delay':'30 ms pause','guard':'Holder + pause'}
table('7. Fresh 5.7 connections under sustained loss','Mode | TCP keepalive | Caller | Release | Disconnect | Prompt | Follow-ups OK',[
 [modes[r['mode']],ka(r['ka']),r['caller'],r['release'],r['close'],ratio(r['prompt'],20),ratio(r['recovery'],20)] for r in sorted(load('race','summary',8),key=lambda x:list(modes).index(x['mode']))])
note('Twenty shared outages crossed four modes with two keepalive settings. The diagnostic pause delayed registration of the returned connect handle. The holder isolated it from the active exchange. Both changes were confined to experimental builds. The forced cases cannot estimate natural frequency.')
miss=[r for r in race if r['mode'] in ('stock','trace') and r['within100']=='False']
table('8. Individual late releases without an injected pause','Mode | Trial | TCP keepalive | Caller | Release | Disconnect | Extra wait',[[r['mode'],r['trial'],ka(r['ka']),r['caller'],r['release'],r['close'],r['lag']] for r in miss])
for r in pick(miss,mode='trace'):
    note(f"Trial {r['trial']} registered HTTP execution at {r['executeSet']} ms. The connect handle replaced it at {r['connectSet']} ms. Cancellation selected {r['target']} at {r['targetAt']} ms and nested cancellation returned false at {r['innerFalse']} ms. The outer future returned {r['accepted']} at {r['cancelReturned']} ms. The reactor reported {('sessionTimeout' if r['reactorTimeout'] else 'sessionFailure')} at {r['reactorTimeout'] or r['reactorFailure']} ms. Endpoint discard followed at {r['discard']} ms.")
note('See [Apache HttpClient issue #3363](https://github.com/apache/httpcomponents-client/issues/3363). The traced failures identify the selected handler. Stock timing alone cannot prove that each outlier followed this exact sequence.')
data=[]
for name,label,n in [('held','Linux, eight JVMs',4000),('mac','macOS, single JVM',2000)]:
    rows=load(name,'fast',n)
    for mode in ('stock','trace'):
        g=[r for r in rows if r['file'].startswith(mode)]
        assert len(g)==n//2
        late=pick(g,leased='1')
        data.append([label,mode,ratio(len(late),len(g)),f'{100*len(late)/len(g):.2f}%',len(pick(late,target='connectEndpoint',httpCancel='')) if mode=='trace' else None])
table('9. Held responses without packet loss','Environment | Mode | Still leased at 100 ms | Share | Late with connect target and no HTTP cancel',data)
note('Jetty held each response until the pool check. Cancellation followed arrival by 5 ms. Linux used virtual-thread submission and macOS used direct submission. The comparison cannot isolate an operating system effect.')
runs['probe']=max(p for p in (root/'events').glob('probe-*') if (p/'5.7/stock.log').exists())
probes=[]
for version in ['project','5.6.6','5.7']:
    for mode in (['stock','trace','guard'] if version=='project' else ['stock']):
        lines=(runs['probe']/version/(mode+'.log')).read_text().splitlines()
        rows=[s.split(',') for s in lines if s.startswith('RESULT,')]
        assert len(rows)==40
        for policy in ('fresh','reuse'):
            g=[r for r in rows if r[2]==policy]
            assert len(g)==20
            probes.append(['5.5.2' if version=='project' else version,mode,policy,sum(r[5]=='true' for r in g),sum(r[7]=='true' for r in g),sum(int(r[6]) for r in g)])
table('10. Separate acquisition cancellation probe · Appendix 5','Version | Mode | Connection | Accepted / 20 | Disconnected / 20 | Still leased / 20',probes)
note('The direct probe cancelled 50 ms after Jetty received each request and checked the pool 120 ms later, before allowing a response. Here the diagnostic guard protects acquisition. The holder in section 7 protects the later connect step.')
note('Run identifiers for this report are '+', '.join(p.name for p in runs.values())+'.')
(doc/'results.md').write_text('\n'.join(out)+'\n')
