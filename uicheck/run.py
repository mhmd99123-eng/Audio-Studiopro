import subprocess, time, re, json, struct, math, random, os, sys, traceback
PKG='com.mohammed.audiostudio'; SR=48000
os.makedirs('shots',exist_ok=True)
log=open('shots/log.txt','w')
def say(*a): print(*a,flush=True); print(*a,file=log,flush=True)
def sh(*a,inp=None):
    return subprocess.run(['adb','shell',*a],input=inp,capture_output=True).stdout.decode('utf-8','replace')
def adb(*a): return subprocess.run(['adb',*a],capture_output=True).stdout
def shot(n):
    open(f'shots/{n}.png','wb').write(adb('exec-out','screencap','-p')); say('shot',n)
def dump():
    for _ in range(4):
        sh('uiautomator','dump','/sdcard/u.xml'); x=sh('cat','/sdcard/u.xml')
        if '<node' in x: return x
        time.sleep(1)
    return ''
def nodes():
    out=[]
    for m in re.finditer(r'<node [^>]*>',dump()):
        g=lambda k:(re.search(k+r'="([^"]*)"',m[0]) or [0,''])[1]
        b=list(map(int,re.findall(r'-?\d+',g('bounds'))))
        if len(b)==4: out.append((g('text'),g('content-desc'),b,g('class')))
    return out
def find(t,exact=True):
    for tx,cd,b,c in nodes():
        for v in (tx,cd):
            if (v==t if exact else t in v) and b[2]>b[0]: return b
def tap(t,exact=True,wait=1.0):
    b=find(t,exact)
    if not b: say('MISSING',t); shot('missing_'+str(len(os.listdir('shots')))); raise SystemExit('missing '+t)
    xy((b[0]+b[2])//2,(b[1]+b[3])//2,wait)
def xy(x,y,wait=1.0): sh('input','tap',str(x),str(y)); time.sleep(wait)
def gone(t,sec=60):
    for _ in range(sec):
        if not find(t,False): return
        time.sleep(1)
def proj():
    return json.loads(sh('run-as',PKG,'cat','files/projects/demo/project.json'))
def clips(): return [(t['name'],len(t['clips']),t.get('sfx',False)) for t in proj()['tracks']]
def main():
    sh('wm','density','450'); time.sleep(2)
    say(adb('install','-r','-g','app/build/outputs/apk/debug/app-debug.apk'))
    # singing, out of tune, bayati on D
    x=[]; ph=0
    for m,e in zip([62,63.5,65,67,65,63.5,62,60,62,67,69,70,69,67,65,63.5,62],[.3,-.2,.35,-.3,.2,.2,-.3,.3,.1,-.35,.3,.25,-.3,.2,-.25,.2,-.2]):
        n=int(SR*.6)
        for i in range(n):
            f=440*2**((m+e+.2*math.sin(2*math.pi*5.5*i/SR)-69)/12); ph+=2*math.pi*f/SR
            x.append(.15*min(1,i/900,(n-i)/900)*sum(math.sin(h*ph)/h for h in range(1,7)))
    open('/tmp/v.f32','wb').write(struct.pack(f'<{len(x)}f',*x))
    p=dict(version=1,id='demo',name='حلقة لوح ناني',created=1,modified=int(time.time()*1000),sampleRate=SR,tracks=[dict(id='t1',name='مسار 1',gainDb=0,clips=[dict(id='c1',src='v',srcStart=0,length=len(x),start=0,gainDb=0,fadeIn=96,fadeOut=96)])],markers=[])
    json.dump(p,open('/tmp/project.json','w'),ensure_ascii=False)
    adb('push','/tmp/v.f32','/data/local/tmp/v.f32'); adb('push','/tmp/project.json','/data/local/tmp/project.json')
    sh('chmod 666 /data/local/tmp/*'); 
    say(sh(f'run-as {PKG} mkdir -p files/projects/demo/sources && run-as {PKG} cp /data/local/tmp/v.f32 files/projects/demo/sources/v.f32 && run-as {PKG} cp /data/local/tmp/project.json files/projects/demo/project.json; run-as {PKG} ls -lR files/projects 2>&1'))
    for k,(nm,ln) in enumerate((('مقدمة إيا ناصر',11.3),('تجربة صوت',5.0))):
        q=json.loads(json.dumps(p)); q['id']=f'd{k}'; q['name']=nm; q['tracks'][0]['clips'][0]['length']=int(ln*SR); q['modified']=int(time.time()*1000)-86400000*(k+1)*(1 if k==0 else 9)
        json.dump(q,open('/tmp/q.json','w'),ensure_ascii=False); adb('push','/tmp/q.json','/data/local/tmp/q.json'); sh('chmod 666 /data/local/tmp/q.json')
        sh(f'run-as {PKG} mkdir -p files/projects/d{k}/sources && run-as {PKG} cp /data/local/tmp/v.f32 files/projects/d{k}/sources/v.f32 && run-as {PKG} cp /data/local/tmp/q.json files/projects/d{k}/project.json')
    pk=[max(abs(v) for v in x[i:i+256]) for i in range(0,len(x),256)]
    open('/tmp/v.pk','wb').write(struct.pack('>i',len(pk))+struct.pack(f'>{len(pk)}f',*pk)); adb('push','/tmp/v.pk','/data/local/tmp/v.pk'); sh('chmod 666 /data/local/tmp/v.pk')
    for d in ('demo','d0','d1'): sh(f'run-as {PKG} cp /data/local/tmp/v.pk files/projects/{d}/sources/v.pk')
    sh('settings','put','global','hide_error_dialogs','1'); sh('logcat','-c'); sh('am','start','-n',PKG+'/.MainActivity'); time.sleep(8)
    if find('Wait'): tap('Wait',wait=3)
    shot('00_home')
    den=450/160
    tap('حلقة لوح ناني',wait=3); shot('01_editor')
    tap('أدوات',wait=1.5); tap('موسيقى'); shot('t1_music'); tap('أوتوتيون',False,wait=1.2); shot('t2_open'); time.sleep(10); shot('t3_found')
    say('found', [t for t,c,b,k in nodes() if 'الأقرب' in t or 'يمكن يكون' in t or 'النغمات' in t])
    tap('اكتشف المقام من صوتي',wait=6); shot('t3b_asked'); tap('اسمع النتيجة',wait=4); shot('t4_preview'); tap('اسمع النتيجة',wait=1) if find('اسمع النتيجة') else None
    sh('input','swipe','500','1900','500','1500','400'); time.sleep(1); shot('t5_scrolled')
    sh('input','swipe','500','1900','500','1500','400'); time.sleep(1); shot('t6_scrolled')
    before=proj(); tap('تطبيق',wait=2); time.sleep(12); shot('t7_applied'); p2=proj()
    say('tune saved',p2.get('tune')); c0,c1=before['tracks'][0]['clips'],p2['tracks'][0]['clips']; say('PASS' if c0[0]['src']!=c1[0]['src'] and c0[0]['length']==c1[0]['length'] else 'FAIL','applied',c0[0]['src'],c1[0]['src'],c1[0]['length'])
    open('shots/out.f32','wb').write(adb('exec-out','run-as',PKG,'cat','files/projects/demo/sources/'+c1[0]['src']+'.f32'))
    tap('أدوات',wait=1.5); tap('موسيقى'); tap('أوتوتيون',False,wait=3); shot('t8_reopen'); tap('روبوت'); tap('إغلاق')
    tap('تشغيل',wait=2); say('app alive after', find('تصدير') is not None)
def engine_playing(): return False
try: main()
except SystemExit as e: say('STOP',e)
except Exception: say(traceback.format_exc())
l=adb('logcat','-d').decode('utf-8','replace')
open('shots/crash.txt','w').write('\n'.join(k for k in l.splitlines() if 'AndroidRuntime' in k or 'FATAL' in k or PKG in k)[-20000:])
