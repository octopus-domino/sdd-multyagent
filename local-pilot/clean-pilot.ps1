# Windows PowerShell 5.1+; Windows Python 3.12+, Git and Ubuntu-24.04.
# No admin rights needed. Run from the pilot repository while builds are idle.
[CmdletBinding()]
param([string]$Repo='C:\sandpr\sdd-multyagent', [switch]$Apply, [switch]$Images, [switch]$WindowsOnly, [switch]$DiskReport)
$ErrorActionPreference='Stop'
if (($WindowsOnly -or $DiskReport) -and ($Apply -or $Images)) { throw 'Disk reports are read-only. Omit -Apply and -Images.' }
$program = @'
import hashlib, json, os, re, shutil, stat, subprocess, sys, time, zipfile
sys.stdout.reconfigure(errors="backslashreplace")
from pathlib import Path
import traceback
sys.stderr=sys.stdout


def size(n):
    return f"{n / (1<<20):,.2f} MiB"

def regular(path):
    s = path.lstat()
    return not (getattr(s, "st_file_attributes", 0) & 1024) and stat.S_ISREG(s.st_mode) and s.st_nlink==1

def directory(path):
    s = path.lstat()
    return not (getattr(s, "st_file_attributes", 0) & 1024) and stat.S_ISDIR(s.st_mode)

def inventory(root):
    # Read-only; skip junctions, symbolic links and offline placeholders.
    total = 0
    stack = [root]
    while stack:
        p = stack.pop()
        try:
            if not directory(p): continue
            with os.scandir(p) as items:
                for e in items:
                    info = e.stat(follow_symlinks=False)
                    if getattr(info, "st_file_attributes", 0) & (1024|4096): continue
                    if stat.S_ISDIR(info.st_mode): stack.append(Path(e.path))
                    elif stat.S_ISREG(info.st_mode): total += info.st_size
        except OSError:
            continue
    return total

def windows(root, cutoff):
    # Never remove a target directory, an active JAR or a rollback copy.
    found = {}
    for module in ("model-gateway","orchestrator"):
        target = root/"platform"/module/"target"
        if not target.is_dir() or not all(directory(p) for p in (root/"platform", target.parent, target)): continue
        jar = module+"-0.1.0-SNAPSHOT.jar"
        live = (target if module=="model-gateway" else target.parent/"target-bpmn")/jar
        if not live.is_file() or not regular(live) or not zipfile.is_zipfile(live): continue
        with live.open("rb") as f: expected = hashlib.file_digest(f,"sha256").digest()
        for stage in target.iterdir():
            if not re.fullmatch("refresh-[a-f0-9]{32}",stage.name) or not directory(stage): continue
            file = stage/jar
            if not file.is_file() or not regular(file): continue
            s = file.stat()
            if max(s.st_mtime,s.st_ctime,stage.stat().st_mtime)>cutoff or s.st_size!=live.stat().st_size: continue
            with file.open("rb") as f:
                if hashlib.file_digest(f,"sha256").digest()==expected:
                    found[str(file)] = (s.st_size,s.st_mtime_ns,s.st_ino,expected.hex())
    return found

linux = r"""
import datetime as dt, hashlib, json, os, pwd, re, stat, subprocess, time
from pathlib import Path
home=Path('/home/sddpilot')
def pod(*args):
    return subprocess.check_output(['/usr/bin/podman','--remote=false',*args],timeout=25,stdin=subprocess.DEVNULL,text=True).strip()

def busy():
    unknown=[]
    for proc in Path('/proc').iterdir():
        if not proc.name.isdecimal() or int(proc.name)==os.getpid(): continue
        try:
            if proc.stat().st_uid!=os.getuid(): continue
            if os.readlink(proc/'cwd').startswith(str(home/'sdd-src-')): return True
            if b'sdd-src-' in (proc/'cmdline').read_bytes(): return True
            if (proc/'comm').read_text().strip() in ('podman','buildah','conmon'): return True
        except (FileNotFoundError,ProcessLookupError): continue
        except PermissionError:
            unknown.append(proc.name)
    if unknown: return 'Access denied checking PID ' + ', '.join(unknown[:8])
    return False

def source(d, blobs, cutoff):
    # Only reproducible files from that exact Git commit, never a recursive rm.
    if not blobs or not d.is_dir() or d.is_symlink() or d.is_mount(): return None
    files,dirs={},[]
    todo=[d]
    while todo:
        path=todo.pop()
        st=path.lstat()
        if st.st_uid!=os.getuid() or st.st_ctime>cutoff or path.is_symlink() or path.is_mount(): return None
        rel=str(path.relative_to(d))
        if stat.S_ISDIR(st.st_mode):
            if path!=d and not any(k.startswith(rel+'/') for k in blobs): return None
            dirs.append(path)
            todo.extend(path.iterdir())
        elif stat.S_ISREG(st.st_mode) and st.st_nlink==1 and st.st_size<8*1024*1024:
            if rel not in blobs: return None
            data=path.read_bytes()
            if hashlib.sha1(b'blob '+str(len(data)).encode()+b'\0'+data).hexdigest()!=blobs[rel]: return None
            files[path]=(st.st_ino,st.st_ctime_ns,st.st_size)
        else: return None
    if not {'platform/execution/sandbox.py','local-pilot/sandbox/build-java.sh'} <= {str(k.relative_to(d)) for k in files}: return None
    return files,dirs

def images(cutoff):
    # Positive proof of a former pilot base tag. Unknown history means keep.
    names={'localhost/sdd-java-base:pilot','localhost/sdd-validation-base:pilot'}
    if pod('ps','-aq'): return {}
    ids=pod('images','--filter','dangling=true','--no-trunc','-q').splitlines()
    result={}
    for raw in set(ids):
        key=raw.removeprefix('sha256:')
        if not re.fullmatch('[a-f0-9]{64}',key): continue
        x,=json.loads(pod('image','inspect',key))
        history=set(x.get('NamesHistory') or [])
        if not history or not history<=names: continue
        if x.get('RepoTags') or x.get('Names') or x.get('ReadOnly') or x.get('IsManifestList'): continue
        if x.get('Id','').removeprefix('sha256:')!=key: continue
        if '/opt/sdd/runner.py' in json.dumps(x): continue
        created=dt.datetime.fromisoformat(x['Created'].replace('Z','+00:00'))
        if created.timestamp()<cutoff: result[key]=sorted(history)
    return result

def folders():
    return sorted([d for d in home.iterdir() if re.fullmatch('sdd-src-[a-f0-9]{12}-[a-f0-9]{8}',d.name)
                   and not d.is_symlink() and d.is_dir()],key=lambda d:d.stat().st_ctime,reverse=True)

def main(cfg):
    if pwd.getpwuid(os.getuid()).pw_name!='sddpilot' or Path.home()!=home: raise RuntimeError('Unexpected WSL user')
    dirs=folders()
    if cfg['op']=='list': return [d.name for d in dirs]
    status=busy()
    if status:
        reason=status if isinstance(status,str) else 'Active WSL build or job'
        if cfg['op']=='plan': return {'blocked':reason}
        raise RuntimeError(reason + ' - WSL cleanup blocked')
    out={}
    for d in dirs[2:]:
        data=source(d,cfg['trees'].get(d.name.split('-')[2]),cfg['cutoff'])
        if data:
            files,parents=data
            out[d.name]=[sum(v[2] for v in files.values()),d.stat().st_ino,d.stat().st_ctime_ns]
    candidates=images(cfg['cutoff']) if cfg['images'] else {}
    plan=[out,candidates]
    if cfg['op']=='apply':
        if cfg['plan']!=plan or busy(): raise RuntimeError('Plan changed or build active')
        for key in candidates:
            if busy() or key not in images(cfg['cutoff']): raise RuntimeError('Image changed')
            pod('rmi','--no-prune',key)
        for name,value in out.items():
            d=home/name
            if busy() or d in folders()[:2] or [d.stat().st_ino,d.stat().st_ctime_ns]!=value[1:]: raise RuntimeError('Source in use or changed')
            files,parents=source(d,cfg['trees'][name.split('-')[2]],cfg['cutoff'])
            for path,expected in files.items():
                st=path.lstat()
                if (st.st_ino,st.st_ctime_ns,st.st_size)!=expected: raise RuntimeError('Source changed')
                path.unlink()
            for path in reversed(parents): path.rmdir()
    return plan
"""

def wsl(cfg):
    code=linux+"\nprint(json.dumps(main(json.loads("+repr(json.dumps(cfg))+"))))\n"
    label = "WSL/" + cfg["op"]
    print(label, flush=True)
    proc = subprocess.run(['wsl.exe','-d','Ubuntu-24.04','-u','sddpilot','--cd','/','--exec',
                           '/usr/bin/python3','-I','-B','-'],input=code.encode(),capture_output=True,timeout=180)
    if proc.stderr:
        print(proc.stderr.decode("utf-8", "replace").replace(chr(0),"").strip()[-2000:])
    if proc.returncode:
        if proc.stdout:
            print(proc.stdout.decode("utf-8", "replace").replace(chr(0),"").strip()[-500:])
        raise RuntimeError(f"{label} exited with code {proc.returncode}")
    try:
        return json.loads(proc.stdout)
    except ValueError as exc:
        raise RuntimeError(f"{label} returned invalid JSON ({len(proc.stdout)} bytes)") from exc


def blobs(root,rev):
    cmd=['git','-C',str(root),'ls-tree','-r','-z',rev,'--','local-pilot/sandbox','platform/execution',
         'platform/artifact-validation','schemas','standards/validation','examples/US-DEMO-001/typed']
    result=subprocess.run(cmd,capture_output=True,timeout=20)
    if result.returncode: return {}
    tree={}
    for line in result.stdout.split(b'\0'):
        if not line: continue
        meta,path=line.split(b'\t',1)
        mode,kind,key=meta.split()
        if mode in (b'100644',b'100755') and kind==b'blob':
            tree[path.decode()]=key.decode()
    return tree


def disk_report(drive, home, local, projects):
    # Sum files once, roll up only named groups. Never open file contents.
    groups={drive, drive/'Users', home, home/'AppData', local, local/'npm-cache',
            local/'Packages', home/'AppData/Roaming', projects, projects/'.cache'}
    totals={g:{} for g in groups}
    skipped=0
    stack=[(drive,())]
    print('Read only. Logical sizes. Nested groups overlap. Skipping links and offline placeholders.',flush=True)
    while stack:
        folder,parents=stack.pop()
        if folder.parent==drive: print('Scanning',folder,flush=True)
        try:
            with os.scandir(folder) as items:
                direct=0
                for item in items:
                    try:
                        info=item.stat(follow_symlinks=False)
                    except OSError:
                        skipped+=1
                        continue
                    if getattr(info,'st_file_attributes',0) & (1024|4096) or stat.S_ISLNK(info.st_mode):
                        skipped+=1
                        continue
                    if stat.S_ISDIR(info.st_mode):
                        child=parents+((folder,item.name),) if folder in groups else parents
                        stack.append((Path(item.path),child))
                    elif stat.S_ISREG(info.st_mode):
                        direct+=info.st_size
                if folder in groups: totals[folder]['[direct files]']=direct
                for parent,key in parents:
                    totals[parent][key]=totals[parent].get(key,0)+direct
        except OSError:
            skipped+=1
    for folder in sorted(groups,key=lambda g:(len(g.parts),str(g))):
        if not totals[folder]: continue
        print('Largest in',folder)
        for name,n in sorted(totals[folder].items(),key=lambda row:-row[1])[:10]:
            if n: print('  %8.2f GiB  %s' % (n/(1<<30),name))
    print('Skipped entries:',skipped,'- no cleanup performed.')


def show_sizes(root,home,local):
    print('READ ONLY inventory (logical sizes, not cleanup targets):',flush=True)
    paths=[root/'platform/orchestrator/target',root/'platform/orchestrator/target-bpmn',root/'platform/model-gateway/target',
           root/'platform/workspace/node_modules',home/'.m2/repository',home/'.gradle/caches',local/'npm-cache',
           local/'Temp',local/'ms-playwright',local/'pip/Cache',local/'Docker/wsl']
    for path in paths:
        if path.is_dir(): print(size(inventory(path)),path,flush=True)
    if root.parent.name.lower()=='sandpr' and root.parent.is_dir():
        print('Largest sibling projects (read only):')
        totals=[(inventory(path),path.name) for path in root.parent.iterdir() if path.is_dir() and directory(path)]
        for total,name in sorted(totals,reverse=True)[:8]: print(size(total), name)

def main():
    root=Path(sys.argv[1]).resolve(strict=False)
    approval=sys.argv[2]
    images=sys.argv[3]=='True'
    if os.name!='nt': sys.exit('Run on Windows')
    cutoff=time.time()-86400
    local=Path(os.environ['LOCALAPPDATA'])
    home=Path.home()
    print('Free on C before:',size(shutil.disk_usage('C:/').free))
    if approval=='disk':
        disk_report(Path('C:/'),home,local,root.parent)
        return
    if approval in ('preview','report'): show_sizes(root,home,local)
    if approval=='report':
        print('Windows report only. No WSL, Podman or cleanup.')
        return
    if not (root/'local-pilot/sandbox/build-java.ps1').is_file(): sys.exit('Pilot checkout missing. Check -Repo.')
    win=windows(root,cutoff)
    names=wsl({'op':'list'})
    trees={rev:blobs(root,rev) for rev in {name.split('-')[2] for name in names if re.fullmatch('sdd-src-[a-f0-9]{12}-[a-f0-9]{8}',name)}}
    cfg=dict(op='plan',cutoff=cutoff,trees=trees,images=images)
    plan=wsl(cfg)
    if isinstance(plan,dict) and 'blocked' in plan:
        print('WSL SKIPPED:',plan['blocked'])
        print('No WSL copies or images checked for deletion. Cleanup disabled.')
        if approval!='preview': sys.exit('Activity check failed. Stopped.')
        return
    print('CANDIDATES only (24h minimum, two latest WSL copies retained):')
    for path,v in win.items(): print('Windows duplicate JAR',size(v[0]),path)
    for name,v in plan[0].items(): print('WSL verified Git copy',size(v[0]),name)
    for key,h in plan[1].items(): print('WSL old untagged base',key,h)
    print('Windows files:',size(sum(v[0] for v in win.values())), 'WSL files:',size(sum(v[0] for v in plan[0].values())), 'WSL images:',len(plan[1]))
    if not images: print('Image cleanup disabled. Use -Images to include former pilot build bases.')
    if not win and not any(plan): print('Nothing eligible.');return
    fingerprint=hashlib.sha256(json.dumps([win,plan],sort_keys=True).encode()).hexdigest()
    if approval=='preview':
        print('Preview only. Nothing deleted.')
        print('PLAN '+fingerprint)
        return
    if fingerprint!=approval: sys.exit('Plan changed. Run a fresh preview.')
    if windows(root,cutoff)!=win: sys.exit('Windows plan changed. Cancelled.')
    wsl(dict(cfg,op='apply',plan=plan))
    for file,v in win.items():
        if windows(root,cutoff).get(file)!=v: sys.exit('File changed; stopped.')
        Path(file).unlink()
    print('Done. Free on C after:',size(shutil.disk_usage('C:/').free))
if __name__=='__main__':
    try:
        main()
    except Exception:
        traceback.print_exc(file=sys.stdout)
        sys.exit(1)
'@
$imageFlag=$Images.IsPresent.ToString()
$mode=if ($DiskReport) {'disk'} elseif ($WindowsOnly) {'report'} else {'preview'}
Write-Host 'Checking sizes (read only)...'
$plans=@()
$program | & python.exe -I -B -u - $Repo $mode $imageFlag | ForEach-Object {
    if ($_ -cmatch '^PLAN [a-f0-9]{64}$') { $plans += $_ }
    else { Write-Host $_ }
}
if ($LASTEXITCODE -ne 0) {throw 'Preview failed. No cleanup attempted. See details above.'}
if ($Apply -and $plans.Count -eq 1) {
    $decision=Read-Host 'Only if builds are idle, type CLEAN to delete listed candidates'
    if ($decision -cne 'CLEAN') {Write-Host 'Cancelled';return}
    $fingerprint=$plans[0].Substring(5)
    $program | & python.exe -I -B - $Repo $fingerprint $imageFlag
    if ($LASTEXITCODE -ne 0) {throw 'Cleanup stopped. Review the output before retrying.'}
}
