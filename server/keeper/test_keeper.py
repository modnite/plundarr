import sys,os,json,tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keeper as K
d=tempfile.mkdtemp(); K.HOLD=d+'/hold'; K.STATE=d+'/s.json'; K.NOTICES=d+'/n.json'
f=d+'/Show - S01E01 - x.mkv'; open(f,'w').write('x'); calls=[]; result={'ok':False,'how':'no English subtitles'}
import datetime; now=datetime.datetime.now(datetime.timezone.utc).isoformat()
ev=dict(id=1,date=now,eventType='downloadFolderImported',downloadId='D',seriesId=9,episodeId=5,data=dict(importedPath=f,fileId='77'),series=dict(title='Show',originalLanguage=dict(name='Danish')),episode=dict(seasonNumber=1,episodeNumber=1))
def arr(app,path,method='GET',data=None,timeout=0):
    if method!='GET': calls.append((method,path)); return None
    if path.startswith('history/since'): return [ev] if app=='sonarr' else []
    if path.startswith('history?'): return {'records':[{'id':33}]}
K.arr=arr; seen=[]; K.check=lambda p,o,get=True,must=False:(seen.append((o,must)),dict(result))[1]
s=K.load(); K.new_files(s); assert not calls and not s['files']; print('waits until the show is judged')
s['shows']['9']={'english':'no'}
for i in range(3):
    ev['id']=i+2; K.new_files(s); assert calls==[('DELETE','episodefile/77'),('POST','history/failed/33')],calls; calls.clear()
assert os.path.exists(K.HOLD+'/'+os.path.basename(f)) and not s['notices']
ev['id']=9; K.new_files(s); assert not calls and len(s['notices'])==1; K.save(s); print(open(K.NOTICES).read())
K.new_files(s); assert not calls; print('same file is not judged twice')
s['wanting']['sonarr 5']['next']=0; result=dict(ok=True,how='found'); K.wanting(s); assert not s['notices'] and not s['wanting']; print('notice goes when subtitles turn up')
s['shows']['9']['english']='yes'; ev['id']=10; K.new_files(s); print(seen[-1]); assert seen[-1]==('da',True)
show=dict(id=9,title='The Dual',originalLanguage=dict(name='Danish')); L=lambda t,*l:dict(title=t,seriesId=9,mappedSeriesId=9,languages=[dict(name=x) for x in l])
assert K.english_version(show,[L('The.Dual.S01E0%d.1080p'%i,'Danish') for i in range(5)])[0]=='no'
assert K.english_version(show,[L('The.Dual.S01E0%d.DUAL.1080p'%i,'Danish') for i in range(5)])[0]=='yes'
assert K.english_version(show,[])[0]=='unclear'; print('all good')
