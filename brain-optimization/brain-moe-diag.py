#!/usr/bin/env python3
"""DeepSeek MoE + NUMA diagnostics. Run on brain as the usual user."""
import argparse, csv, fcntl, hashlib, json, shutil, subprocess as sub
import tarfile, statistics, sys, time, urllib.request, urllib.error, uuid
from pathlib import Path
ROOT = Path.home() / "brain-ai"
WEIGHTS = ROOT / "models"
IMAGE = "ghcr.io/ggml-org/llama.cpp:server-cuda13"
PORT = 18080
BASE = f"http://127.0.0.1:{PORT}"
MODELS = {
  "qwen": [
    "unsloth/Qwen3.8-27B-GGUF",
    "4af51b3542f775b0a8e4b310bfb3f17e01c306c9",
    [
      [
        "Qwen3.8-27B-UD-Q4_K_M.gguf",
        16564259744,
        "1bce504dfecd84153666928a41d8a66706f0158d3a317bc5196b72819d7dc529"
      ]
    ]
  ],
  "gemma": [
    "unsloth/gemma-4-31B-it-GGUF",
    "c1ac76e99d5513b141e8adde7288b85c3f9c32ec",
    [
      [
        "gemma-4-31B-it-Q4_K_M.gguf",
        18323733440,
        "38bd64c852c4b460434cc7162fa9bdcf242faf86502581a754cb72956bb17f84"
      ]
    ]
  ],
  "deepseek": [
    "unsloth/DeepSeek-V4-Flash-0731-GGUF",
    "fbbb5b93fb787c21338159b0af3318bb3f4d9768",
    [
      [
        "UD-Q4_K_XL/DeepSeek-V4-Flash-0731-UD-Q4_K_XL-00001-of-00005.gguf",
        5257408,
        "d13ce8f90855547bdaebe7312f531a1f2c4f822178d3103951f27fe884395cfa"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Flash-0731-UD-Q4_K_XL-00002-of-00005.gguf",
        48935523072,
        "d5b61668950f4743aacd677675d7fcf7507dbe1db6d304e8ff97ed1f00827bee"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Flash-0731-UD-Q4_K_XL-00003-of-00005.gguf",
        48980787136,
        "9705db7e589f360685ca7bd48100b270d78d228d4f5aa980508f3b2778af5494"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Flash-0731-UD-Q4_K_XL-00004-of-00005.gguf",
        49999168416,
        "7f13a68e3ca64208454c4ba32cc2757c0cbe78e3e5576c3142bf7007ca97da42"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Flash-0731-UD-Q4_K_XL-00005-of-00005.gguf",
        7174505088,
        "ed0d93164d3784968d6ce40d6d201ba98337f16e7db1b31fe495b2b0f334cc09"
      ]
    ]
  ]
}

def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def verified(path, size, digest):
    if not path.is_file() or path.stat().st_size != size:
        return False
    s = path.stat()
    key = f"{digest} {s.st_ino} {s.st_size} {s.st_mtime_ns} {s.st_ctime_ns}"
    marker = path.with_suffix(".verified")
    if marker.is_file() and marker.read_text() == key:
        return True
    print("SHA-256", path.name, flush=True)
    if sha(path) != digest:
        raise RuntimeError(f"Ошибка SHA-256. Переместите {path} в другое место и повторите загрузку.")
    marker.write_text(key)
    return True

def docker(*args,check=True):
    return sub.run(["sudo","docker",*args],check=check,stdout=sub.PIPE,text=True).stdout.strip()

def api(path, body=None, timeout=10):
    req=urllib.request.Request(BASE+path, data=None if body is None else json.dumps(body).encode(),
                              headers={"Content-Type":"application/json"})
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=timeout) as f:
            return json.load(f)
    except urllib.error.HTTPError as e:
        if e.code==503 and not body: return {}
        raise RuntimeError(f"HTTP {e.code}: "+e.read().decode(errors="replace")[:600]) from e

def ask(name,task,limit):
    body=dict(model=name,messages=[dict(role="user",content=task)],temperature=0,seed=42,
              max_tokens=limit,stream=False,cache_prompt=False)
    t=time.monotonic()
    out=api('/v1/chat/completions',body,1800)
    seconds=round(time.monotonic()-t,3)
    choice=out["choices"][0]
    return (choice["message"].get("content") or "").strip(), choice["finish_reason"], seconds, out.get("usage",{}),out.get("timings",{})

def grade(answer,expected,finish):
    if expected is None: return "REVIEW" if finish=="stop" and answer else "INCOMPLETE"
    try:
        ok=json.dumps(json.loads(answer),sort_keys=True)==json.dumps(expected,sort_keys=True)
    except ValueError: ok=False
    return "PASS" if ok and finish=="stop" else "FAIL"

import contextlib, threading, random, gzip, re, signal
SIZES=[8192,16384,32768,65536,131072]
def save(path,data):
    temp=path.with_suffix(path.suffix+'.tmp')
    temp.write_text(json.dumps(data,ensure_ascii=False,indent=2))
    temp.replace(path)

def read(path):
    return json.loads(path.read_text())

def tokens(text):
    return api('/tokenize',dict(content=text,add_special=False,parse_special=True),180)['tokens']

def render(text):
    return api('/apply-template',dict(messages=[dict(role='user',content=text)]),180)['prompt']

def record(i,seed):
    services=['Каталог','Сверка','Реестр','Платежи','Расчёты','Доставка','Подписки','Тарифы']
    states=['утверждена','отложена','архивная','тестовая','на согласовании']
    x=int(hashlib.sha256(f'{seed}-{i}'.encode()).hexdigest()[:10],16)
    return (f'Заявка S{i+1000} | {services[x%8]} | версия {1+x%13}, {states[x%5]}. '
            f'Очередь Q{x%257}, маршрут M{x%103}, лимит {10+x%70} операций за {1+x%9} мин. '
            f'При сбое повторить через {2+x%97} с, затем передать группе G{x%71}. Код {x:010X}.\n')

def case(key,trial):
    if key!='probe':
        raise ValueError(key)
    rng=random.Random(3107+trial)
    a,b,c=[f'{rng.getrandbits(32):08X}' for _ in range(3)]
    profile,policy=[rng.randint(10000,99999) for _ in range(2)]
    amount=rng.randint(80,190); retry=rng.randint(2,7); timeout=rng.randint(11,30)
    limit=amount+(-10 if trial%2 else 10)
    markers=[f'Целевая заявка T-{trial}. Код начала {a}. Сумма {amount}. Профиль R-{profile}.',
             f'Профиль R-{profile}. Код середины {b}. Лимит {limit}. Повторов после первого вызова {retry}. Политика P-{policy}.',
             f'Политика P-{policy}. Код конца {c}. Таймаут одной попытки {timeout} с. '
             'Превышение лимита требует проверки REVIEW, иначе AUTO. Все попытки последовательны без пауз.']
    expected=dict(start=a,middle=b,end=c,decision='REVIEW' if amount>limit else 'AUTO',
                  attempts=retry+1,max_seconds=(retry+1)*timeout)
    task=(f'Для T-{trial} пройди по ссылкам на профиль и политику. Верни строго один JSON без Markdown и лишних полей. '
          'start, middle, end — строки с кодами начала, середины и конца. decision — режим проверки. '
          'attempts — целое число попыток с учётом первой, max_seconds — целое максимальное время для всех попыток по политике независимо от режима проверки.')
    return task,expected,markers

import os
def snapshot():
    ticks={}
    if PID:
        for path in Path(f'/proc/{PID}/task').glob('*/stat'):
            try:
                fields=path.read_text().rsplit(')',1)[1].split()
                ticks[int(path.parent.name)]=int(fields[11])+int(fields[12])
            except (OSError,ValueError,IndexError): pass
    return time.monotonic(),ticks

def phase(prefix,before,after):
    dt=after[0]-before[0]
    if dt<=0 or not after[1] or not before[1]:return {}
    pct={i:round(100*(v-before[1].get(i,v))/os.sysconf('SC_CLK_TCK')/dt,2) for i,v in after[1].items()}
    return {prefix+'_cpu':round(sum(pct.values()),2),prefix+'_main':pct.get(PID),
            prefix+'_threads_gt1':sum(v>1 for v in pct.values())}

def locality(folder,stem):
    try:
        r=sub.run(['sudo','-n','numastat','-p',str(PID)],capture_output=True,text=True,timeout=10)
        (folder/(stem+'.numa.txt')).write_text(r.stdout+r.stderr)
    except (OSError,sub.SubprocessError):pass

def stream(name,text,limit):
    payload=dict(model=name,messages=[dict(role='user',content=text)],temperature=0,seed=42,
                 max_tokens=limit,stream=True,stream_options={'include_usage':True},cache_prompt=False)
    req=urllib.request.Request(BASE+'/v1/chat/completions',data=json.dumps(payload,ensure_ascii=False).encode(),
                              headers={'Content-Type':'application/json'})
    op=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    before=snapshot();boundary=None
    start=time.monotonic(); first=visible=None
    answer=[]; reasoning=[]; timing={}; usage={}; finish=None
    try:
        with op.open(req,timeout=14400) as f:
            for line in f:
                if not line.startswith(b'data:'): continue
                raw=line[5:].strip()
                if raw==b'[DONE]': break
                if not raw: continue
                data=json.loads(raw)
                if data.get('error'): raise RuntimeError(str(data['error'])[:500])
                timing.update(data.get('timings') or {})
                usage.update(data.get('usage') or {})
                for item in data.get('choices',[]):
                    delta=item.get('delta') or {}
                    a=delta.get('content') or ''; r=delta.get('reasoning_content') or ''
                    now=time.monotonic()-start
                    if (a or r) and first is None: first=now;boundary=snapshot()
                    if a and visible is None: visible=now
                    answer.append(a); reasoning.append(r)
                    finish=item.get('finish_reason') or finish
    except urllib.error.HTTPError as e:
        raise RuntimeError(f'HTTP {e.code} '+e.read().decode(errors='replace')[:600]) from e
    elapsed=time.monotonic()-start
    if not finish: raise RuntimeError('Поток оборвался до finish_reason')
    phases={}
    if boundary:phases={**phase('pre',before,boundary),**phase('gen',boundary,snapshot())}
    return dict(**phases,answer=''.join(answer).strip(),reasoning=''.join(reasoning),finish=finish,
                seconds=round(elapsed,4),ttft_s=first,visible_s=visible,timings=timing,usage=usage)

def distinct(pairs):
    d=dict(pairs)
    if len(d)!=len(pairs): raise ValueError('duplicate')
    return d

def score(result,expected):
    a=result['answer']; finish=result['finish']
    if expected is None:
        return dict(status=grade(a,None,finish))
    try:
        obj=json.loads(a,object_pairs_hook=distinct,parse_constant=lambda _:float('bad'))
        valid=True
    except ValueError: obj=None;valid=False
    shape=isinstance(obj,dict) and obj.keys()==expected.keys() and all(type(obj[k])==type(v) for k,v in expected.items())
    hits={k:int(isinstance(obj,dict) and k in obj and type(obj[k])==type(v) and obj[k]==v) for k,v in expected.items()}
    missing=[k for k in hits if not isinstance(obj,dict) or k not in obj]
    return dict(status='PASS' if shape and all(hits.values()) and finish=='stop' else 'FAIL',
                valid_json=int(valid),schema_ok=int(shape),hits=hits,missing=missing,
                missed_fields=len(missing),wrong_fields=len(hits)-sum(hits.values())-len(missing),
                unmet=len(hits)-sum(hits.values()))

PID=None
def sample(cg):
    vals={}
    try:
        mem={line.split(':')[0]:int(line.split()[1]) for line in Path('/proc/meminfo').read_text().splitlines()}
        vals['host_MiB']=round((mem['MemTotal']-mem['MemAvailable'])/1024,1)
    except (OSError,KeyError,ValueError): pass
    if cg:
        try:
            vals['container_MiB']=round(int((cg/'memory.current').read_text())/2**20,1)
            stat=dict(s.split() for s in (cg/'memory.stat').read_text().splitlines())
            for k in ('anon','file'): vals[k+'_MiB']=round(int(stat[k])/2**20,1)
        except (OSError,KeyError,ValueError): pass
    try:
        data=sub.check_output(['nvidia-smi','-i','0','--query-gpu=memory.used,utilization.gpu,power.draw,temperature.gpu',
            '--format=csv,noheader,nounits'],text=True,timeout=5,stderr=sub.DEVNULL)
        for k,v in zip(['gpu_MiB','gpu_pct','watts','temp_C'],data.strip().split(',')):
            with contextlib.suppress(ValueError): vals[k]=float(v)
    except (OSError,sub.SubprocessError): pass
    if PID:
        try:
            for line in Path(f'/proc/{PID}/status').read_text().splitlines():
                key=line.split(':')[0]
                if key in ['VmRSS','RssFile','RssAnon','VmHWM']:
                    vals[key]=round(int(line.split()[1])/1024,1)
        except (OSError,ValueError,IndexError):pass
    return vals

@contextlib.contextmanager
def monitor(cg,file):
    stop=threading.Event(); peaks={}
    with file.open('w') as f:
        def tick():
            v=sample(cg)
            for k,x in v.items(): peaks[k]=max(x,peaks.get(k,0))
            print(json.dumps(dict(time=time.time(),**v)),file=f,flush=True)
        def loop():
            while not stop.wait(1): tick()
        tick()
        t=threading.Thread(target=loop,daemon=True);t.start()
        try: yield peaks
        finally: stop.set();t.join();tick()

@contextlib.contextmanager
def server(name,ctx,image,folder,cache,numa,mode,batch):
    first=Path(MODELS[name][2][0][0]).name
    deep=name=='deepseek'
    cmd=['run','-d','--name','brain-'+name+'-'+uuid.uuid4().hex[:8],
         '--gpus','all','--cpuset-cpus','0-39' if deep else '20-39','--security-opt','no-new-privileges',
         '-p',f'127.0.0.1:{PORT}:8080','-v',f'{WEIGHTS/name}:/models:ro',image,
         '--host','0.0.0.0','--port','8080','-m','/models/'+first,'--alias',name,
         '-c',str(ctx),'-np','1','-t','40' if deep else '20','--jinja','--reasoning','off',
         '-fa','auto','--no-context-shift','--fit','on','--fit-ctx',str(ctx)]
    cmd+=['-lv','4','--cpu-moe','--moe-cache-mib',str(cache)]
    if mode!='auto':cmd+=['--load-mode',mode]
    if batch:cmd+=['-tb',str(batch)]
    if numa: cmd+=['--numa','distribute']
    save(folder/'args.json',cmd)
    before=sample(None)
    t0=time.monotonic()
    cid=docker(*cmd)
    try:
        while True:
            if time.monotonic()-t0>1800: raise RuntimeError('Таймаут запуска 30 мин')
            pid=int(docker('inspect','-f','{{.State.Pid}}',cid))
            if pid<=0: raise RuntimeError('Контейнер остановлен, см. server.log')
            try:
                if api('/health').get('status')=='ok': break
            except (OSError,ValueError): pass
            time.sleep(3)
        cg=None
        with contextlib.suppress(OSError,StopIteration):
            path=next(s[3:] for s in Path(f'/proc/{pid}/cgroup').read_text().splitlines() if s.startswith('0::'))
            if path and path!='/': cg=Path('/sys/fs/cgroup')/path.lstrip('/')
        props=api('/props')
        actual=props.get('default_generation_settings',{}).get('n_ctx') or props.get('n_ctx')
        info=dict(before=before,loaded=sample(cg),load_seconds=round(time.monotonic()-t0,2),requested=ctx,actual=actual,
                  build=props.get('build_info'),container=cid)
        save(folder/'load.json',info)
        if actual is not None and int(actual)!=ctx: raise RuntimeError(f'Запрошено {ctx}, получено {actual}')
        yield cg,pid
    finally:
        with (folder/'server.log').open('w') as f:
            sub.run(['sudo','docker','logs',cid],stdout=f,stderr=sub.STDOUT)
        docker('rm','-f',cid,check=False)

def rate(t,prefix):
    v=t.get(prefix+'_per_second')
    if v is not None: return v
    n=t.get(prefix+'_n');ms=t.get(prefix+'_ms')
    if ms and n is not None: return 1000*n/ms

def measure(folder,cg,name,ctx,key,trial,stem,docs=None,prepared=None):
    text,expected,limit,meta=prepared
    print(f'  {stem}  вход ~{meta["planned_tokens"]}  лимит ответа {limit}',flush=True)
    with gzip.open(folder/(stem+'.txt.gz'),'wt',encoding='utf8') as f: f.write(text)
    with monitor(cg,folder/(stem+'.samples.jsonl')) as peaks:
        result=stream(name,text,limit)
    t=result['timings'];u=result['usage']
    cache=t.get('cache_n') or (u.get('prompt_tokens_details') or {}).get('cached_tokens') or 0
    n=u.get('prompt_tokens')
    if n is None and t.get('prompt_n') is not None: n=t['prompt_n']+cache
    if not n or abs(n-meta['planned_tokens'])>128 or n+limit>ctx:
        save(folder/(stem+'.invalid.json'),result)
        raise RuntimeError(f'Сервер сообщил {n} входных токенов, план {meta["planned_tokens"]}')
    errors=[]
    if cache>0: errors.append('CACHE')
    if t.get('prompt_n') is not None and abs(t['prompt_n']+cache-n)>2: errors.append('COUNT')
    if not {'container_MiB','gpu_MiB','host_MiB'}<=peaks.keys(): errors.append('MEM')
    if result['ttft_s'] is None or rate(t,'prompt') is None or rate(t,'predicted') is None: errors.append('TIMING')
    row=dict(model=name,ctx=ctx,task=key,trial=trial,limit=limit,prompt_tokens=n,fill_pct=round(100*n/ctx,3),
             cached=cache,output_tokens=u.get('completion_tokens',t.get('predicted_n')),
             input_tps=rate(t,'prompt'),output_tps=rate(t,'predicted'),flags=','.join(errors),
             **meta,**result,**score(result,expected),**peaks,expected=expected)
    save(folder/(stem+'.result.json'),row)
    print(' ',row['status'],n,'ток.',row['seconds'],'с',row['flags'],flush=True)

def writecsv(file,rows):
    tmp=file.with_suffix('.tmp')
    with tmp.open('w',newline='',encoding='utf-8-sig') as f:
        w=csv.DictWriter(f,fieldnames=list(dict.fromkeys(k for row in rows for k in row)))
        w.writeheader();w.writerows(rows)
    tmp.replace(file)

PROFILES={'base':(0,False,'auto',0),'ram':(0,False,'none',0),'batch':(0,False,'auto',40),
          'ram-numa':(0,True,'none',0),'ram-cache':(8192,False,'none',0),'cache':(8192,False,'auto',0)}
def prompt(trial,records):
    task,truth,markers=case('probe',trial)
    lines=[record(j,trial) for j in range(records)]
    for pos,m in reversed(list(zip((0,records//2,records),markers))):
        lines.insert(pos,m+'\n')
    text='Найди данные целевой заявки в реестре.\n'+''.join(lines)+task
    return text,truth

def report(out):
    rows=[];details=[]
    for label,(cache,numa,mode,batch) in PROFILES.items():
        d=out/label
        if not d.exists():continue
        for log in d.glob('run-*/server.log'):
            picked=[x[:500] for x in log.read_text(errors='replace').splitlines() if re.search(r'cache.*moe|moe.*cache|offload|CUDA0.*buffer|NUMA|affinity|CPU_Mapped|allocat.*fail|out of memory|error',x,re.I)]
            (log.parent/'placement.txt').write_text('\n'.join(picked[:200]))
        group=[read(p) for p in sorted(d.glob('*.result.json'))]
        for x in group:
            details.append({k:v for k,v in x.items() if k not in ('answer','reasoning','hits','timings','usage','expected')})
        clean=[x for x in group if not set(x['flags'].split(',')) & {'CACHE','COUNT','TIMING'}]
        def stat(k,seq=clean,f=statistics.median):
            a=[x[k] for x in seq if x.get(k)!=None]
            return round(f(a),3) if a else None
        row=dict(profile=label,mode=mode,batch=batch,pre_cpu=stat('pre_cpu'),pre_main=stat('pre_main'),gen_cpu=stat('gen_cpu'),gen_main=stat('gen_main'),cache_requested_MiB=cache,numa=numa,n=len(group),clean=len(clean),
                 pass_count=sum(x['status']=='PASS' for x in group),json_ok=sum(x['valid_json'] for x in group),
                 decision_ok=sum(x['hits']['decision'] for x in group),
                 prefill=stat('input_tps'),decode=stat('output_tps'),ttft=stat('ttft_s'),seconds=stat('seconds'),
                 **{k:stat(k,group,max) for k in ('gpu_MiB','watts','temp_C','VmRSS','RssFile','RssAnon','container_MiB')})
        rows.append(row)
        print(label,'запросов',row['n'],'пригодны для скорости',row['clean'],'вход',row['prefill'],'выход',row['decode'],'время',row['seconds'],'VRAM',row['gpu_MiB'])
    writecsv(out/'summary.csv',rows);writecsv(out/'details.csv',details)
    dest=ROOT/('moe-diag-'+out.name+'.tar.gz')
    tmp=dest.with_suffix('.tmp')
    with tarfile.open(tmp,'w:gz') as tar:tar.add(out,arcname=out.name)
    tmp.replace(dest);print(dest)

def main():
    global PID
    p=argparse.ArgumentParser()
    p.add_argument('profiles',nargs='*')
    p.add_argument('--run',default='main')
    p.add_argument('--trials',type=int,default=2)
    p.add_argument('--records',type=int,default=8)
    p.add_argument('--refresh-sudo',action='store_true')
    a=p.parse_args()
    profiles=a.profiles or ['base','ram']
    if not set(profiles)<=set(PROFILES) or not re.fullmatch('[a-zA-Z0-9_-]{1,48}',a.run):p.error('Профили: '+' '.join(PROFILES))
    if not 1<=a.trials<=30 or not 1<=a.records<=50:p.error('trials 1–30, records 1–50')
    lock=(ROOT/'run.lock').open('a')
    try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:sys.exit('Идёт другой тест. Дождитесь завершения.')
    for file,size,h in MODELS['deepseek'][2]:
        if not verified(WEIGHTS/'deepseek'/Path(file).name,size,h):sys.exit('Проверьте файл '+file)
    out=ROOT/'moe-diag'/a.run;out.mkdir(parents=True,exist_ok=True)
    if a.refresh_sudo:
        sub.run(['sudo','-v'],check=True)
        def refresh():
            while True:
                time.sleep(50)
                if sub.run(['sudo','-n','-v']).returncode:break
        threading.Thread(target=refresh,daemon=True).start()
    cfg=out/'config.json'
    image=docker('image','inspect','--format','{{.Id}}',read(cfg)['image'] if cfg.exists() else IMAGE)
    spec={'image':image,'script':sha(Path(__file__)),'records':a.records,'trials':a.trials}
    if cfg.exists() and read(cfg)!=spec:sys.exit('Используйте другое имя --run')
    save(cfg,spec)
    failed=[]
    try:
        for label in profiles:
            cache,numa,mode,batch=PROFILES[label]
            d=out/label;d.mkdir(exist_ok=True)
            todo=[i for i in range(1,a.trials+1) if not (d/f'test-{i}.result.json').exists()]
            if not todo:continue
            log=d/('run-'+uuid.uuid4().hex[:8]);log.mkdir()
            print(label,'кеш МиБ',cache,'NUMA distribute',numa,flush=True)
            try:
                with server('deepseek',8192,image,log,cache,numa,mode,batch) as (cg,pid):
                    PID=pid
                    ask('deepseek','Ответь OK',16)
                    locality(log,'initial')
                    for i in todo:
                        text,truth=prompt(i,a.records)
                        n=len(tokens(render(text)))
                        if n+320>8192:raise RuntimeError('Слишком длинный запрос')
                        meta=dict(planned_tokens=n,profile=label,run_id=log.name,text_hash=hashlib.sha256(text.encode()).hexdigest())
                        measure(d,cg,'deepseek',8192,'probe',i,f'test-{i}',prepared=(text,truth,256,meta))
                        locality(log,f'after-{i}')
                        r=read(d/f'test-{i}.result.json')
                        print('CPU % до/после первого токена',r.get('pre_cpu'),r.get('gen_cpu'),'скорости',r['input_tps'],r['output_tps'],flush=True)
            except Exception as e:
                failed.append(label);(log/'error.txt').write_text(str(e));print('ERROR',label,e,flush=True)
            finally: PID=None
    finally:report(out)
    if failed:sys.exit('Не завершены: '+', '.join(failed))

if __name__=='__main__':
    signal.signal(signal.SIGTERM,signal.default_int_handler)
    try:main()
    except KeyboardInterrupt:sys.exit(130)
