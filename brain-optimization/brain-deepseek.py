#!/usr/bin/env python3
"""GGUF download for Ubuntu 24.04. No model execution."""
import argparse, fcntl, hashlib, json, os, shutil, subprocess, sys, time
from pathlib import Path
G=2**30
MODELS = {
  "v32": [
    "unsloth/DeepSeek-V3.2-GGUF",
    "a787696863bafd5c736955ef81cc869a0bf6178a",
    [
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00001-of-00009.gguf",
        48473912832,
        "05d2af9c16eac8f7e96d3c6f20864578042a029c4e7cc80e30744c08adbbc759"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00002-of-00009.gguf",
        49549016448,
        "dfe6286dea561655b5db52d67c3c132d8d1a7c445abe2153429eeae2d2df3e61"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00003-of-00009.gguf",
        49657385856,
        "6acd3653e1ecb69b2d9b7238a633d8dfabb9cd813395e85d6c15563dfe35e9b7"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00004-of-00009.gguf",
        48386509952,
        "1103a0e46925e42e8af0171d47dc83f4ead0baeb1d1144aa0f5c758675a630e9"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00005-of-00009.gguf",
        49543597312,
        "fa92251a6779c9c70b789b3e9572bf4ec2c82fc0d9a454a9d04a07973c6260c8"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00006-of-00009.gguf",
        48386509952,
        "a1cbc38c10cfed992dc584f61fcfd4d72a456262c2a5c71c541d31dee6095a93"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00007-of-00009.gguf",
        49549016448,
        "63b26c8b98a613a9608c78ec6208f9c23fc06d5186b8c6355735718a163f5864"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00008-of-00009.gguf",
        47035800288,
        "1b704c62922fecd33e7b4c8a156d5a8135fff7570f099b890fa604770f41a0ba"
      ],
      [
        "Q4_K_M/DeepSeek-V3.2-Q4_K_M-00009-of-00009.gguf",
        14816275232,
        "c63d32273f776d14995e41cb64e1517159f6c520cd01e8370d6c235bb070106b"
      ]
    ]
  ],
  "r1": [
    "unsloth/DeepSeek-R1-0528-GGUF",
    "72f5d5bd7f0821bc0be039b094cc1501bdbf232a",
    [
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00001-of-00009.gguf",
        48423670176,
        "81034e575733f3be6051805afa475fafa36074ea9c52030232c5d70d2fd7b1d0"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00002-of-00009.gguf",
        49488117120,
        "9900cbe6e956fe83ca4e47b27493d3ee434e536d4287ff7122808ccb6bdcc790"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00003-of-00009.gguf",
        49594422144,
        "46462bef75ad3c7326b74dfbd22328575b28a964af193f1ebd53a6b7d7d9b703"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00004-of-00009.gguf",
        48331230336,
        "e8a6b4964375c39bfb54f5f29d106497013f00f0bddf49925e6091277b6f2937"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00005-of-00009.gguf",
        49480748288,
        "708d5ac916934f6f38aa53eb0d60e02716641f724987b83659546fa54f0c2e96"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00006-of-00009.gguf",
        48331230336,
        "8d7b85f938349dc6108c868ec5616fd60fc2be23916157390cfa44fe376cb4c7"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00007-of-00009.gguf",
        49488117120,
        "368ee7cea044c3e7a771a7e406d032fd69757a44b1bb2a3f8001f0f4e0b2e5bc"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00008-of-00009.gguf",
        46997494496,
        "d32fc34c50e06fadb545c4168c7c8b6ccac28f4b75a768b35734a09a1bca1841"
      ],
      [
        "Q4_K_M/DeepSeek-R1-0528-Q4_K_M-00009-of-00009.gguf",
        14806870816,
        "dc6efd592eb003895582c9ed7e197d49af511d6f11f7ee11320eae3785f22f84"
      ]
    ]
  ],
  "pro": [
    "unsloth/DeepSeek-V4-Pro-0813-GGUF",
    "6d053616d152293da72569f56b861466f10ace7d",
    [
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00001-of-00020.gguf",
        5257647,
        "0c6e411bf23282b5f149b3f0d7e0ae37f26bd23c6a3fbe52841437a4016736be"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00002-of-00020.gguf",
        48499332992,
        "aeb64ef378a3632ef938a32995b744e4935bcb2a73a6f4d4ac5a1dd8ed6fb467"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00003-of-00020.gguf",
        46206696672,
        "440d5d735679f120baac875242c1a353cc37b87ecc41502052609c2bc90e725d"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00004-of-00020.gguf",
        46551168480,
        "140fb3dc53d6bd908799044c8e83a71fa72b092c0232648837ab99bfbd60b6a8"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00005-of-00020.gguf",
        46211371104,
        "82a295f7d1e5198cf004ac2ed2251a3f1eab76a99f1c17cebae3b5a2020d373e"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00006-of-00020.gguf",
        46206696768,
        "f4ae46e760ad3b73ed2f99c8cf1f7e1f45d9013609ac7e8e5d8d040a6dec7f98"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00007-of-00020.gguf",
        46551168576,
        "9bd015cbe215ae720f6e4a1708924da10fbc55bff5c9039b044f815abcf9aa77"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00008-of-00020.gguf",
        46211371104,
        "f4534f1618f970b21e0585155c6fe3b432be3a54c604edb4bafff8198a161475"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00009-of-00020.gguf",
        46206696768,
        "88a0868c24cff08ddb236fd10bba28916604a214d40a9d5c3038bfc61cf3fe21"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00010-of-00020.gguf",
        46551168576,
        "ea34c36b38d90fe53d323e76f720ca8de8bd5c9e67ca4490499653b65ffe37fc"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00011-of-00020.gguf",
        46211371104,
        "31eea9aebe4dd925cabad9a323813f164bc4728f653fadb7529c3ae350efda0b"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00012-of-00020.gguf",
        46206696768,
        "d2cd296b4722733671669b0647d0b034353392fe62cfde819e3fc694cbf683d7"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00013-of-00020.gguf",
        46551168576,
        "dd0f7c98b34f1a873ad61c22e0c78f8b85da56b2e2fe6a92016cfc5587bbf317"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00014-of-00020.gguf",
        46211371104,
        "9a530b4ceb6231b5fe9a52f9cfd89caece00244089f94125c1081e41be134253"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00015-of-00020.gguf",
        46206696768,
        "4983ff25d96c5bc89b111ac6560bef3cdbc6823c19ae3b48a2beef0e0fb90e39"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00016-of-00020.gguf",
        46551168576,
        "b466c173037d16dd6e8bdd66cdcd5f0fefa22fa19d73b09a8271340ff8da0274"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00017-of-00020.gguf",
        46211371104,
        "a3d408224bae3102de30d66c06efcf4f2ad1d9e6cf7c0f96e8f923e46b581d49"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00018-of-00020.gguf",
        46206696768,
        "e8d837147dfc345a56de32f70575d5db708350894dac344a94adc85e4839f291"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00019-of-00020.gguf",
        46551168576,
        "bd14f611c85332e42ab737167aefa0034f757b4e5c163fe4134395a585633661"
      ],
      [
        "UD-Q4_K_XL/DeepSeek-V4-Pro-0813-UD-Q4_K_XL-00020-of-00020.gguf",
        13575289024,
        "5978999836fd1fe7ad7da6232a70981bd7f98274ed71d3b06652ba42c7b46031"
      ]
    ]
  ]
}

def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()

def verify(p,n,h,force=False):
    if not p.exists():return False
    s=p.stat()
    if s.st_size!=n:raise RuntimeError(f'Неверный размер {p}. Отложите файл в другой каталог и повторите.')
    marker=p.with_suffix('.verified')
    key=f'{h} {s.st_ino} {s.st_size} {s.st_mtime_ns} {s.st_ctime_ns}'
    if not force and marker.is_file() and marker.read_text()==key:return True
    print('Проверяю SHA-256',p.name,flush=True)
    if digest(p)!=h:raise RuntimeError(f'Ошибка SHA-256: {p}. Переместите этот файл в другой каталог и повторите загрузку.')
    if p.suffix=='.gguf':marker.write_text(key)
    return True

def get(url,p,n,rate):
    for i in range(10):
        have=p.stat().st_size if p.exists() else 0
        if have==n:return
        if have>n:raise RuntimeError(f'Лишние байты в {p}. Переместите файл и повторите.')
        if shutil.disk_usage(p.parent).free<n-have+10*G:raise RuntimeError('Мало свободного места.')
        args=['curl','-q','-fL','--proto','=https','--proto-redir','=https','--progress-bar',
              '--connect-timeout','30','--speed-time','180','--speed-limit','1024','-C','-','-o',str(p)]
        if rate:args+=['--limit-rate',rate]
        rc=subprocess.run(args+[url]).returncode
        if p.exists() and p.stat().st_size==n:return
        if rc==33:raise RuntimeError(f'Сервер отклонил докачку {p}. Проверьте поддержку Range.')
        if i<9:time.sleep(min(60,5*(i+1)))
    raise RuntimeError('Загрузка прервана. Повторите ту же команду для продолжения.')

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=['list','plan','download','verify'],nargs='?',default='list')
    parser.add_argument('model',choices=list(MODELS),nargs='?')
    parser.add_argument('--root',type=Path,default=Path.home()/'brain-ai/models')
    parser.add_argument('--limit-rate',help='Например 20M для curl')
    a=parser.parse_args()
    if a.action=='list':
        for k,(repo,rev,files) in MODELS.items():
            n=sum(f[1] for f in files)
            print(k,repo,files[0][0].split('/')[0],len(files),'GGUF',f'{n/1e9:.2f} GB / {n/G:.2f} GiB')
        return
    if not a.model:parser.error('Выберите v32, r1 или pro')
    repo,rev,files=MODELS[a.model]
    folder=a.root.expanduser()/('deepseek-'+a.model)
    folder.mkdir(parents=True,exist_ok=True)
    lock=(folder/'.download.lock').open('a')
    try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:sys.exit('Этот каталог уже занят загрузчиком.')
    total=sum(x[1] for x in files); need=0
    for remote,n,h in files:
        dest=folder/Path(remote).name
        p=dest if dest.exists() else dest.with_suffix('.part')
        need+=max(0,n-(p.stat().st_size if p.exists() else 0))
    free=shutil.disk_usage(folder).free
    print(repo,rev,folder,sep='\n')
    print(f'Всего {total/G:.2f} ГиБ, осталось скачать {need/G:.2f} ГиБ, свободно {free/G:.2f} ГиБ')
    if a.model=='pro':print('Внимание: эти веса больше объёма RAM на brain.')
    if a.action=='plan':return
    if a.action=='download':
        if not shutil.which('curl'):sys.exit('Требуется curl')
        if need and free<need+10*G:sys.exit('Недостаточно места с резервом 10 ГиБ')
    for i,(remote,n,h) in enumerate(files,1):
        dest=folder/Path(remote).name
        print(f'[{i}/{len(files)}] {dest.name}',flush=True)
        if verify(dest,n,h,a.action=='verify'):continue
        if a.action=='verify':sys.exit(f'Отсутствует {dest}')
        part=dest.with_suffix('.part')
        get(f'https://huggingface.co/{repo}/resolve/{rev}/{remote}',part,n,a.limit_rate)
        verify(part,n,h,True)
        s=part.stat()
        if dest.exists():raise RuntimeError(f'Файл уже появился: {dest}')
        part.rename(dest)
        s=dest.stat()
        dest.with_suffix('.verified').write_text(f'{h} {s.st_ino} {s.st_size} {s.st_mtime_ns} {s.st_ctime_ns}')
    (folder/'SHA256SUMS').write_text(''.join(f'{h}  {Path(p).name}\n' for p,n,h in files))
    print('Все части проверены. Первая часть:',folder/Path(files[0][0]).name)

if __name__=='__main__':
    try:main()
    except KeyboardInterrupt:sys.exit('Остановлено. Для докачки повторите команду.')
    except (RuntimeError,OSError) as exc:sys.exit(str(exc))
