from pathlib import Path
import base64,sys,subprocess
s=Path(sys.argv[1]).read_text()
path=Path(sys.argv[2]);path.mkdir(exist_ok=True)
head,data=s.split('DATASTART\n')
assert 'DATAEND' in data
(path/'journal.log').write_text(head)
subprocess.run(['tar','-xzf','-','-C',path],input=base64.b64decode(data.split('DATAEND')[0]),check=True)
