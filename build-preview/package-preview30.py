from pathlib import Path
from zipfile import ZipFile,ZIP_DEFLATED,ZIP_STORED
from xml.etree import ElementTree as E
import subprocess,shutil,os,re,sys
root=Path(os.environ['TELEVA_SOURCE']).resolve(); tool=Path(os.environ['TELEVA_TOOLCHAIN']).resolve()
deps=tool/'runtime'; out=tool/'manual-package'
out.mkdir(exist_ok=True); (out/'java').mkdir(exist_ok=True); (out/'classes').mkdir(exist_ok=True); (out/'dex').mkdir(exist_ok=True)
import hashlib
for directory in ('runtime','compiler','r8'):
 expected={n:h for h,n in (line.split() for line in (root/'build-preview'/f'{directory}-sha256.txt').read_text(encoding='utf8').splitlines() if line.strip())}
 actual={f.name:hashlib.sha256(f.read_bytes()).hexdigest() for f in (tool/directory).iterdir() if f.is_file()}
 assert actual==expected, f'{directory} dependency checksum or file set mismatch'
print('PASS pinned Preview29 runtime/compiler/R8 artifact hashes',flush=True)
B=Path(os.environ['ANDROID_BUILD_TOOLCHAIN']).resolve(); platform=Path(os.environ['TELEVA_ANDROID_JAR']).resolve()
G=tool/'compiler'; JAVA='java'
def run(*a): print('RUN',*map(str,a[:3]),flush=True);subprocess.run(list(map(str,a)),check=True)
A='{http://schemas.android.com/apk/res/android}'
E.register_namespace('android',A[1:-1]);E.register_namespace('tools','http://schemas.android.com/tools')
appId='ru.jeronimo701.evatv.preview'; namespace='ru.jeronimo701.evatv'
manifest=(root/'app/src/preview/AndroidManifest.xml').read_text(encoding="utf8")
manifest=manifest.replace('${applicationId}',appId).replace('${televaLabel}','Телева').replace('${televaMyLabel}','Телева').replace('${televaOwnLabel}','Телева')
m=E.fromstring(manifest);m.set('package',appId)
application=m.find('application');application.set(A+'debuggable','false');application.set(A+'extractNativeLibs','false')
for x in application.iter():
 if x.tag in ('activity','activity-alias','service','provider','receiver'):
  for key in ('name','targetActivity'):
   v=x.get(A+key)
   if v and v.startswith('.'):x.set(A+key,namespace+v)
# The test build must not be able to request APK installs. Existing package check also guards updater.
for x in list(m):
 if x.tag=='uses-permission' and x.get(A+'name')=='android.permission.REQUEST_INSTALL_PACKAGES':m.remove(x)
# Exact resolved dependency artifacts are used, no unrelated Gradle or SDK jars in DEX.
packages=set(); compiled=[]; jars=[]; resources=[]; assets=[]
for i,p in enumerate(sorted(deps.iterdir())):
 if p.suffix=='.jar':jars.append(p);continue
 if p.suffix!='.aar':raise RuntimeError('Unexpected runtime artifact '+p.name)
 d=out/f'aar{i}';d.mkdir(exist_ok=True)
 with ZipFile(p) as z:
  z.extractall(d)
 mm=E.parse(d/'AndroidManifest.xml').getroot();pkg=mm.get('package');packages.add(pkg)
 for x in mm:
  if x.tag=='uses-sdk':continue
  if x.tag=='application':
   for k,v in x.attrib.items():
    if k in application.attrib and application.get(k)!=v:raise RuntimeError('Manifest conflict '+str(k))
    application.set(k,v)
   for c in x:
    if c.tag not in ('provider','service','receiver','activity','meta-data','uses-library'):raise RuntimeError('Unhandled app component '+c.tag)
    for q in c.iter():
     k=A+'name';v=q.get(k)
     if q.tag in ('provider','service','receiver','activity') and v and v.startswith('.'):q.set(k,pkg+v)
     for k2,v2 in list(q.attrib.items()):q.set(k2,v2.replace('${applicationId}',appId))
    if not any(y.tag==c.tag and y.get(A+'name')==c.get(A+'name') for y in application):application.append(c)
    else:raise RuntimeError('Duplicate library manifest component needs official merger '+str(c.attrib))
  elif x.tag in ('permission','uses-permission','uses-feature','uses-permission-sdk-23'):
   for k,v in list(x.attrib.items()):x.set(k,v.replace('${applicationId}',appId))
   if x.get(A+'name')=='android.permission.REQUEST_INSTALL_PACKAGES':continue
   if not any(y.tag==x.tag and y.get(A+'name')==x.get(A+'name') for y in m):m.insert(0,x)
  else:raise RuntimeError('Unhandled manifest node '+x.tag)
 if (d/'classes.jar').exists():jars.append(d/'classes.jar')
 for lib in sorted((d/'libs').glob('*.jar')):jars.append(lib)
 if (d/'res').is_dir():
  f=out/f'res{i}.zip';run(B/('aapt2.exe' if os.name=='nt' else 'aapt2'),'compile','--dir',d/'res','-o',f);compiled.append(f)
 if (d/'assets').is_dir():assets.append(d/'assets')
 if (d/'jni').is_dir():raise RuntimeError('Unexpected dependency JNI; preserve explicit ABI policy')
# app resources overlay libraries; R.java for all AAR namespaces share same final resource table.
run(B/('aapt2.exe' if os.name=='nt' else 'aapt2'),'compile','--dir',root/'app/src/main/res','-o',out/'app-res.zip');compiled.append(out/'app-res.zip')
mfile=out/'AndroidManifest.xml';E.ElementTree(m).write(mfile,encoding='utf-8',xml_declaration=True)
assetdir=out/'assets';assetdir.mkdir(exist_ok=True)
for a in assets+[root/'app/src/main/assets']:
 for f in a.rglob('*'):
  if f.is_file():
   rel=f.relative_to(a)
   if rel.as_posix() in ('catalog/backup.m3u','catalog/upstream.m3u'):continue
   dst=assetdir/rel;dst.parent.mkdir(parents=True,exist_ok=True)
   if dst.exists() and dst.read_bytes()!=f.read_bytes():raise RuntimeError('Asset conflict '+str(rel))
   shutil.copy(f,dst)
cmd=[B/('aapt2.exe' if os.name=='nt' else 'aapt2'),'link','-I',platform,'--manifest',mfile,'--custom-package',namespace,'--extra-packages',':'.join(sorted(packages)),'--java',out/'java','--auto-add-overlay','--proguard',out/'aapt-proguard.txt','--min-sdk-version','24','--target-sdk-version','34','--version-code','69','--version-name','0.2.1-preview30','-A',assetdir,'-o',out/'base.apk']
for f in compiled:cmd+=['-R',f]
run(*cmd)
cp=os.pathsep.join(map(str,[platform]+jars+[out/'classes']))
java_sources=list((out/'java').rglob('*.java'))+list((root/'app/src/main/java').rglob('*.java'))
run(JAVA,'-m','jdk.compiler/com.sun.tools.javac.Main','-encoding','UTF-8','-source','17','-target','17','-cp',cp,'-d',out/'classes',*java_sources)
run(JAVA,'-Xmx1500m','-cp',f'{G}/*','org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-reflect','-no-stdlib','-jvm-target','17','-classpath',cp,'-d',out/'classes',*list((root/'app/src/main/java').rglob('*.kt')))
appjar=out/'app.jar'
with ZipFile(appjar,'w',ZIP_DEFLATED) as z:
 for f in (out/'classes').rglob('*.class'):z.write(f,f.relative_to(out/'classes'))
# Compile and execute all actual host tests before the expensive final R8 release step.
import re
G=tool/'compiler';testdir=out/'testclasses';testdir.mkdir(exist_ok=True)
cp_test=os.pathsep.join(map(str,[platform,*jars,out/'classes',G/'junit-4.13.2.jar',G/'hamcrest-core-1.3.jar',testdir]))
kt_tests=sorted((root/'app/src/test/java').rglob('*.kt'));java_tests=sorted((root/'app/src/test/java').rglob('*.java'))
run(JAVA,'-Xmx1200m','-cp',f'{G}/*','org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-reflect','-no-stdlib','-jvm-target','17','-classpath',cp_test,'-Xfriend-paths='+str(out/'classes'),'-d',testdir,*kt_tests)
if java_tests:run(JAVA,'-m','jdk.compiler/com.sun.tools.javac.Main','-encoding','UTF-8','-source','17','-target','17','-cp',cp_test,'-d',testdir,*java_tests)
classes=[re.search(r'^package\s+([\w.]+)',f.read_text(encoding='utf8'),re.M).group(1)+'.'+f.stem for f in [*kt_tests,*java_tests]]
os.chdir(root);os.environ['TELEVA_STARTER']=str(root/'app/src/main/assets/catalog/starter-main.m3u')
run(JAVA,'-Xmx512m','-cp',cp_test,'org.junit.runner.JUnitCore',*classes)

# All three builds use exactly the SAME original code, resources, and .so bytes.
import io,hashlib,json
consumer=out/'consumer-rules';consumer.mkdir(exist_ok=True)
rulefiles=[]
def retain_rules(label,archive):
    for name in archive.namelist():
        if name.endswith('/'):continue
        if name=='proguard.txt' or name.startswith('META-INF/proguard/'):
            data=archive.read(name)
            target=consumer/(label+'__'+name.replace('/','_'))
            assert not target.exists(),target
            target.write_bytes(data);rulefiles.append(target)
for p in sorted(deps.iterdir()):
    with ZipFile(p) as z:
        retain_rules(p.name,z)
        if p.suffix=='.aar':
            for n in z.namelist():
                if n=='classes.jar' or (n.startswith('libs/') and n.endswith('.jar')):
                    with ZipFile(io.BytesIO(z.read(n))) as sub:retain_rules(p.name+'__'+n.replace('/','_'),sub)
# Exact generated Android default from locally built AGP8.7.3, plus AAPT2
# manifest/XML keeps, original AAR/JAR consumer rules and explicit local policy.
default=root/'build-preview/proguard-android-optimize-8.7.3.txt'
r8jar=tool/'r8/builder-8.7.3.jar'
assert hashlib.sha256(default.read_bytes()).hexdigest()=='0c2037f6eca949ee82dad4ade741ad1e3fcb7a5d98e4b31d08be89b26cf0d7d0'
assert hashlib.sha256(r8jar.read_bytes()).hexdigest()=='2d0ac036986c0f256b9f327810c25c1dde6d5839956580d3283e0e0f146cb926'
rules=[default,out/'aapt-proguard.txt',*rulefiles,root/'app/proguard-televa.pro']
report=out/'r8-report.pro'
report.write_text("-printusage "+(out/'usage.txt').as_posix()+"\n-printseeds "+(out/'seeds.txt').as_posix()+"\n-printconfiguration "+(out/'effective-proguard.txt').as_posix()+"\n",encoding='utf8')
rules.append(report)
(out/'rule-provenance.json').write_text(json.dumps({str(p.relative_to(out)) if out in p.parents else p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in rules},indent=2))
(out/'dex-r8').mkdir(exist_ok=True)
r8cmd=[JAVA,'-Xmx2500m','-cp',r8jar,'com.android.tools.r8.R8','--release','--min-api','24','--lib',platform,'--output',out/'dex-r8','--pg-map-output',out/'mapping.txt']
for p in rules:r8cmd+=['--pg-conf',p]
r8cmd += [appjar,*jars]
run(*r8cmd)
def make(name,dexdir,dexCompression):
    unsigned=out/(name+'-unsigned.apk');shutil.copy(out/'base.apk',unsigned)
    with ZipFile(unsigned,'a',ZIP_STORED) as z:
        for d in sorted(dexdir.glob('classes*.dex')):z.write(d,d.name,compress_type=dexCompression)
        for f in (root/'app/src/main/jniLibs').rglob('*.so'):z.write(f,'lib/'+f.relative_to(root/'app/src/main/jniLibs').as_posix(),compress_type=ZIP_STORED)
    final=out/(name+'.apk')
    run(B/('zipalign.exe' if os.name=='nt' else 'zipalign'),'-P','16','-f','4',unsigned,final)
    run(B/('zipalign.exe' if os.name=='nt' else 'zipalign'),'-c','-P','16','4',final)
    with ZipFile(final) as z:assert z.testzip() is None
    print(name,final.stat().st_size,hashlib.sha256(final.read_bytes()).hexdigest(),flush=True)
    return final
d8=make('aligned-d8-stored',out/'dex',ZIP_STORED)
compressed=make('aligned-d8-compressed',out/'dex',ZIP_DEFLATED)
r8=make('aligned',out/'dex-r8',ZIP_DEFLATED)
run(B/('aapt2.exe' if os.name=='nt' else 'aapt2'),'dump','badging',r8)
print('PASS R8 optimized compressed DEX; original native stored/aligned',r8,flush=True)
