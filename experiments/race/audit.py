import csv,statistics,collections
from pathlib import Path
rows=list(csv.DictReader(open('observations.csv')))
for mode in ['stock','trace','delay','guard']:
 rs=[x for x in rows if x['mode']==mode]
 print(mode,len(rs),'prompt',sum(x['within100']=='True' for x in rs),'by target',collections.Counter((x['dep'].split('/')[0].split('.')[-1],x['within100'],x['target'],bool(x['innerFalse']),bool(x['httpCancel'])) for x in rs))
 for k in ['caller','release','cancelCost','lag','followCaller']:
  a=[float(x[k]) for x in rs if x[k]]
  print(k,round(statistics.median(a),3),min(a),max(a))
 print('order',collections.Counter((float(x['executeSet'])<float(x['connectSet'] or x['late']),x['target']) for x in rs if x['executeSet']))
 print('example',[(k,rs[0][k]) for k in ['trial','ka','connectSet','executeSet','late','invoke','targetAt','innerFalse','httpCancel','discard','release','close']])
for x in rows:
 if x['mode'] in ('trace','stock') and x['within100']=='False':print('natural',*[x[k] for k in ('mode','ka','trial','dep','connectSet','executeSet','invoke','targetAt','innerFalse','caller','release','close')])
print('verified reactive path',collections.Counter((x['mode'],x['ka'],bool(x['reactorTimeout']),bool(x['reactorFailure'])) for x in rows))
print('accepted',collections.Counter((x['accepted'],x['followSuccess'],x['reused'],x['leased'],bool(x['firstAbsent'])) for x in rows))
