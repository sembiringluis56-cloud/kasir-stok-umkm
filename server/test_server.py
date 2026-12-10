import os, tempfile, unittest, copy, concurrent.futures, json, urllib.request, urllib.error, threading
from pathlib import Path
import server

class CloudTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();server.DB=str(Path(self.tmp.name)/'test.sqlite');server.KEY='test-key-'+'x'*40;server.initialize()
        self.http=server.ThreadingHTTPServer(('127.0.0.1',0),server.Handler);self.thread=threading.Thread(target=self.http.serve_forever,daemon=True);self.thread.start()
        self.url='http://127.0.0.1:'+str(self.http.server_port)
    def tearDown(self):
        self.http.shutdown();self.http.server_close();self.thread.join();self.tmp.cleanup()
    def call(self,path,body=None,key=True):
        headers={'Content-Type':'application/json'}
        if key:headers['Authorization']='Bearer '+server.KEY
        r=urllib.request.Request(self.url+path, data=None if body is None else json.dumps(body).encode(),headers=headers)
        try:
            with urllib.request.urlopen(r,timeout=5) as f:return f.status,json.load(f)
        except urllib.error.HTTPError as e:return e.code,json.load(e)
    def test_auth_and_persistence(self):
        self.assertEqual(self.call('/api/state',key=False)[0],401)
        _,s=self.call('/api/state');s['state']['name']='Warung tes';r={'requestId':'request-01','expectedVersion':0,'state':s['state']}
        self.assertEqual(self.call('/api/commit',r)[1]['outcome'],'saved');server.initialize();self.assertEqual(self.call('/api/state')[1]['state']['name'],'Warung tes')
    def test_concurrent_sales_and_replay(self):
        _,s=self.call('/api/state');s['state']['products'][0]['stock']=1
        self.assertEqual(self.call('/api/commit',{'requestId':'seed-0001','expectedVersion':0,'state':s['state']})[1]['outcome'],'saved')
        _,s=self.call('/api/state')
        def sale(i):
            x=copy.deepcopy(s['state']);x['products'][0]['stock']=0;x['sales'].append({'id':f'sale-{i}','time':'2026-12-10T12:00:00Z','items':[{'product':'p1','name':'Kuah Original','qty':1,'price':15000}],'total':15000,'method':'Tunai','cash':15000,'change':0});return {'requestId':f'sale-req-{i}','expectedVersion':1,'state':x}
        payloads=[sale(1),sale(2)]
        with concurrent.futures.ThreadPoolExecutor() as ex: results=list(ex.map(lambda p:self.call('/api/commit',p)[1],payloads))
        self.assertEqual(sorted(r['outcome'] for r in results),['conflict','saved'])
        winner=results.index(next(r for r in results if r['outcome']=='saved'));self.assertEqual(self.call('/api/commit',payloads[winner])[1]['outcome'],'saved')
        _,final=self.call('/api/state');self.assertEqual(final['version'],2);self.assertEqual(len(final['state']['sales']),1);self.assertEqual(final['state']['products'][0]['stock'],0)
    def test_resolve_and_negative(self):
        _,s=self.call('/api/state');r={'requestId':'cancel-01','expectedVersion':0,'state':s['state']}
        self.assertEqual(self.call('/api/resolve',{'requestId':'cancel-01'})[1]['outcome'],'cancelled');self.assertEqual(self.call('/api/commit',r)[1]['outcome'],'cancelled')
        s['state']['products'][0]['stock']=-1;r={'requestId':'negative-01','expectedVersion':0,'state':s['state']}
        self.assertEqual(self.call('/api/commit',r)[0],400);self.assertEqual(self.call('/api/state')[1]['version'],0)
        s['state']['products'][0]['stock']=0;r={'requestId':'saved-001','expectedVersion':0,'state':s['state']};self.assertEqual(self.call('/api/commit',r)[1]['outcome'],'saved');self.assertEqual(self.call('/api/resolve',{'requestId':'saved-001'})[1]['outcome'],'saved')
if __name__=='__main__':unittest.main()
