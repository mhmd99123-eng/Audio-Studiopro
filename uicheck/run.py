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
    # a "voice": words with pauses
    random.seed(1); x=[]
    for w in range(14):
        n=int(SR*random.uniform(.8,2.2)); f=random.uniform(100,160)
        for i in range(n):
            t=i/SR; e=min(1,t/.03,(n-i)/SR/.05)*(.55+.45*math.sin(2*math.pi*3.7*t))
            x.append(.3*e*(math.sin(2*math.pi*f*t)+.5*math.sin(4*math.pi*f*t)+.3*math.sin(2*math.pi*900*t)))
        x+= [random.gauss(0,.0004) for _ in range(int(SR*random.uniform(.9,1.6)))]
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
    sh('logcat','-c'); sh('am','start','-n',PKG+'/.MainActivity'); time.sleep(5); shot('00_home')
    den=450/160
    tap('حلقة لوح ناني',wait=3); shot('01_editor')
    b=[b for t,c,b,k in nodes() if k=='android.view.View' and b[2]-b[0]>=1080 and b[3]-b[1]>600][-1]; say('timeline',b)
    T=b[1]; lane=T+int((74+32+60)*den); W=1080
    swipe=lambda x1,y1,x2,y2,ms: (sh('input','swipe',*map(str,(x1,y1,x2,y2,ms))),time.sleep(1.2))
    swipe(900,lane,300,lane,500); shot('02_scrubbed')
    swipe(900,lane,200,lane,80); shot('03_flung')
    xy(400,T+int(23*den)); shot('04_map_jump')
    xy(700,lane); shot('05_clip'); tap('تم')
    tap('أدوات',wait=1.5); shot('06_tools'); tap('إزالة الصمت',False,wait=2); shot('07_silence'); tap('تطبيق',wait=1); gone('أشيل'); time.sleep(1); shot('08_joined'); say('joined',clips())
    tap('أدوات',wait=1.5); tap('تحسين'); tap('كمبرسر',False,wait=2.5); shot('09_broadcast'); tap('اسمع النتيجة',wait=3); shot('10_listening'); tap('قبل',wait=1.5); shot('11_before'); tap('إغلاق')
    tap('مؤثرات',wait=1.5); tap('ضربات'); shot('12_sfx'); tap('إضافة ضربة سينمائية',wait=2.5); shot('13_sfx_added'); say('sfx',clips())
    st=lambda: [[round(c['start']/SR,2) for c in t['clips']] for t in proj()['tracks']]
    ys=[(T+int((74+14)*den)),]
    xy(300,ys[0]); shot('14_voice_open')
    fy=T+int(74*den)
    dumpy=int(b[3])
    # the thin effects lane sits right under the tall one
    say('starts',st())
    import subprocess as sp
    rec=sp.Popen(['adb','shell','screenrecord','--time-limit','7','/sdcard/p.mp4']); time.sleep(1)
    tap('تشغيل',wait=2); shot('15_playing'); swipe(700,lane,500,lane,300); rec.wait(); adb('pull','/sdcard/p.mp4','shots/play.mp4')
    if engine_playing(): tap('تشغيل')
    tap('تحديد'); swipe(620,lane,900,lane,600); shot('16_range'); say('range starts',st()); tap('حذف وسحب',wait=1.5); shot('17_ripple'); say('ripple',clips(),st())
    tap('المزيد',wait=1.5); shot('18_more'); tap('الميكسر',wait=1.5); shot('19_mixer'); tap('تم',wait=1)
    # open effects lane by tapping it, pick the clip and move it with a long press
    full=b[3]-b[1]; free=full/den-74-50-(28+7)-7; tall=min(232,max(124,free)); fxy=T+int((74+tall+7+14)*den); xy(300,fxy); shot('20_fx_open')
    body=T+int((74+28+7+32+50)*den)
    c0=st(); tap('البداية'); time.sleep(.6); xy(545,T+int(23*den)); 
    sh('input','keyevent','0'); shot('21_fx_view')
    sh('input','motionevent','DOWN','720',str(body)); time.sleep(.9); 
    for k in range(720,900,20): sh('input','motionevent','MOVE',str(k),str(body))
    shot('22_moving'); sh('input','motionevent','UP','900',str(body)); time.sleep(1); say('moved',c0,st()); shot('22a_moved')
    L=lambda: [[(round(c['start']/SR,2),round(c['length']/SR,2)) for c in t['clips']] for t in proj()['tracks']]
    l0=L(); e=int(540+(l0[1][0][0]+l0[1][0][1]-11.6)*1080/14); say('right edge',e); swipe(min(e+14,1060),body,min(e+14,1060)-110,body,500); say('trimmed',l0,L()); shot('22aa_trim'); tap('تم')
    vy=T+int((74+14)*den); xy(300,vy); xy(300,T+int(23*den)); tap('تقسيم',wait=1); tap('تم'); xy(700,T+int(23*den)); tap('تقسيم',wait=1); tap('تم'); say('split',clips(),st()); xy(600,T+int(23*den))
    vb=T+int((74+32+60)*den); sh('input','motionevent','DOWN','560',str(vb)); time.sleep(.9); sh('input','motionevent','MOVE','500',str(vb)); shot('22b_reorder'); sh('input','motionevent','MOVE','330',str(vb)); sh('input','motionevent','UP','330',str(vb)); time.sleep(1); say('reordered',st()); tap('تراجع')
    if find('تم'): tap('تم')
    tap('تسجيل',wait=4); shot('23_recording'); tap('تسجيل',wait=2); shot('24_after'); say('take',clips())
    tap('تراجع'); tap('تصدير',wait=1.5); shot('25_export'); tap('إغلاق'); 
    tap('رجوع',wait=2); shot('26_home_after'); sh('input','swipe','500','2000','500','700','300'); time.sleep(1); shot('27_home_scrolled')
    tap('سجّل على إيقاع',wait=3) if find('سجّل على إيقاع') else None; shot('28_beats')
def engine_playing(): return False
try: main()
except SystemExit as e: say('STOP',e)
except Exception: say(traceback.format_exc())
l=adb('logcat','-d').decode('utf-8','replace')
open('shots/crash.txt','w').write('\n'.join(k for k in l.splitlines() if 'AndroidRuntime' in k or 'FATAL' in k or PKG in k)[-20000:])
