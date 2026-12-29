from pathlib import Path
import csv,collections,statistics
rs=list(csv.DictReader(open('observations.csv')))
def med(xs):return round(statistics.median(xs),3) if xs else None
for v in ['5.5.2','5.7']:
 a=[r for r in rs if r['mode']=='deadline' and r['version']==v]
 print(v,'n',len(a))
 for k in ('reused','accepted','leased','status','followSuccess','error','endAvailable'):
  print(k,collections.Counter(x[k] for x in a))
 for k in ('deadline','caller','release','lag','close','lastEstablished','firstAbsent','headers','followCaller'):
  vals=[float(x[k]) for x in a if x[k]]
  if vals:print(k,len(vals),round(min(vals),2),med(vals),round(max(vals),2))
 for first,last in [('acquisitionStart','acquired'),('arrival','serverResponse'),('drop','restore'),('deadline','invoke'),('invoke','cancelReturned'),('caller','release'),('release','close'),('restore','release'),('restore','followStart'),('followAcquire','followOpen'),('followArrival','followHeaders')]:
  vals=[float(x[last])-float(x[first]) for x in a if x[last] and x[first]]
  print(first,last,med(vals))
a={(x['linger'],x['ka'],x['trial']):float(x['release']) for x in rs if x['mode']=='deadline' and x['version']=='5.5.2'}
ds=[a[x['linger'],x['ka'],x['trial']]-float(x['release']) for x in rs if x['mode']=='deadline' and x['version']=='5.7']
print('paired difference',med(ds),min(ds),max(ds))
