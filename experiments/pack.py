import os,glob,pathlib,sys
P=pathlib.Path
out=open('ready.img','wb')
seen=set()
def add(n,b=b'',m=0o100755):
 if n in seen:return
 if '/' in n:add(n.rsplit('/',1)[0],b'',0o40755)
 seen.add(n)
 h=b'070701'+b''.join(('%08x'%v).encode() for v in [len(seen),m,0,0,1,0,len(b),0,0,0,0,len(n)+1,0])+n.encode()+b'\0'
 out.write(h+b'\0'*(-len(h)%4)+b+b'\0'*(-len(b)%4))
vm=P(os.environ.get('VM_BASE','../../.vm'))
P('kernel').write_bytes((vm/'kernel').read_bytes())
add('temporal-guest',b'1',0o100400)
add('temporal-firewall',P(__file__).with_name('guest-firewall').read_bytes())
base=vm/'root'
for x in base.rglob('*'):
 n=str(x.relative_to(base))
 if n.split('/')[0] in ['libs','init','work','wrong.p12']:continue
 if x.is_symlink():add(n,os.readlink(x).encode(),0o120777)
 elif x.is_file():add(n,x.read_bytes())
 elif x.is_dir():add(n,b'',0o40755)
if '--smoke' not in sys.argv:
 for ver in ['old','next']:
  for j in P(ver+'.txt').read_text().strip().split(':'):
   add(ver+'/'+P(j).name,P(j).read_bytes())
 for folder in ['overlay','../classes/java/main','../resources/main']:
  for x in P(folder).rglob('*'):
   if x.is_file():add('classes/'+str(x.relative_to(folder)),x.read_bytes())
 for folder in ['trace','forced']:
  for x in P(folder).rglob('*.class'):add(str(x),x.read_bytes())
add('work',b'',0o40777)
add('init',P('init').read_bytes())
for p in glob.glob('Run*.class'):add('classes/'+p,P(p).read_bytes())
add('TRAILER!!!')
