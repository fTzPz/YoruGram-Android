"""Populate the extra pinned lint artifacts for the Linux AriVPN 0.2.2 release build."""
from pathlib import Path
import tempfile,hashlib,subprocess,os,json,argparse
from concurrent.futures import ThreadPoolExecutor
cfg=argparse.ArgumentParser(description=__doc__)
cfg.add_argument("mirror",type=Path)
cfg.add_argument("--check",action="store_true")
args=cfg.parse_args()
mirror=args.mirror.resolve(strict=True)
items=json.loads(Path(__file__).with_suffix('.json').read_text())
def checked(p,row):
    if p.is_symlink() or p.stat().st_size!=row['bytes'] or hashlib.sha256(p.read_bytes()).hexdigest()!=row['sha256']:
        raise SystemExit('Hash mismatch: '+p.name)
def install(row):
    rel=Path(row['path'])
    dest=mirror/rel
    if rel.is_absolute() or '..' in rel.parts or not dest.resolve().is_relative_to(mirror):
        raise SystemExit('Unsafe path')
    if dest.exists() or args.check:
        checked(dest,row)
        return
    if row['url'] not in [s+rel.as_posix() for s in ('https://dl.google.com/dl/android/maven2/','https://repo.maven.apache.org/maven2/')]:
        raise SystemExit('Unknown repository')
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        f=Path(tmp)/'download'
        subprocess.run(['curl','-fsSL','--proto','=https','--proto-redir','=https','--retry','2','--max-time','300','--max-filesize',str(row['bytes']),'-o',str(f),row['url']],check=True)
        checked(f,row)
        os.link(f,dest)
with ThreadPoolExecutor(max_workers=3) as pool:
    list(pool.map(install,items))
print(len(items),'additional Android release dependency files verified.')
