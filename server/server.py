"""Single-store cloud POS API. Deploy behind HTTPS with a persistent SQLite volume."""
import os, json, sqlite3, hmac, re, math
from contextlib import closing
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from pathlib import Path
DB=os.environ.get('KASIR_DB','/data/kasir.sqlite3')
KEY=os.environ.get('KASIR_KEY','')
LIMIT=16*1024*1024

def connect():
    c=sqlite3.connect(DB,timeout=15,isolation_level=None)
    c.execute('PRAGMA busy_timeout=15000')
    c.execute('PRAGMA synchronous=FULL')
    return c

def initialize():
    if len(KEY)<32: raise RuntimeError('KASIR_KEY harus minimal 32 karakter acak')
    Path(DB).parent.mkdir(parents=True,exist_ok=True)
    with closing(connect()) as c:
        c.execute('PRAGMA journal_mode=WAL')
        c.execute('CREATE TABLE IF NOT EXISTS state (id INTEGER PRIMARY KEY CHECK(id=1), version INTEGER NOT NULL, data TEXT NOT NULL)')
        c.execute('CREATE TABLE IF NOT EXISTS requests (id TEXT PRIMARY KEY, outcome TEXT NOT NULL)')
        c.execute('INSERT OR IGNORE INTO state VALUES (1,0,?)',(Path(__file__).with_name('initial.json').read_text(),))

def snapshot(c):
    version,data=c.execute('SELECT version,data FROM state WHERE id=1').fetchone()
    return {'version':version,'state':json.loads(data)}

def validate(s):
    def n(x,whole=False): return type(x) in (int,float) and math.isfinite(x) and x>=0 and (not whole or int(x)==x)
    def sid(x): return isinstance(x,str) and re.fullmatch(r'[\w-]{1,100}',x,re.ASCII)
    def string(x): return isinstance(x,str)
    def arr(k): return isinstance(s.get(k),list) and all(isinstance(x,dict) for x in s[k])
    if not isinstance(s,dict) or not string(s.get('name')) or not string(s.get('bank')) or not all(arr(k) for k in ('materials','products','sales','production','moves','expenses')): raise ValueError('Format data tidak valid')
    for k in ('materials','products','sales','production','moves','expenses'):
        ids=[x.get('id') for x in s[k]]
        if not all(sid(x) for x in ids) or len(set(ids))!=len(ids): raise ValueError('ID tidak valid atau ganda')
    mids={m['id'] for m in s['materials']}
    for m in s['materials']:
        if not all(string(m.get(k)) for k in ('name','unit')) or not n(m.get('stock')) or not n(m.get('min')): raise ValueError('Bahan tidak valid')
    for p in s['products']:
        r=p.get('recipe')
        if not string(p.get('name')) or not n(p.get('stock'),True) or not n(p.get('price'),True) or p['price']<=0 or not isinstance(r,dict) or not all(k in mids and n(v) for k,v in r.items()): raise ValueError('Produk tidak valid')
    for t in s['sales']:
        items=t.get('items')
        if not isinstance(items,list) or not items or not all(isinstance(i,dict) and sid(i.get('product')) and string(i.get('name')) and n(i.get('qty'),True) and i['qty']>0 and n(i.get('price'),True) for i in items): raise ValueError('Item penjualan tidak valid')
        if not n(t.get('total'),True) or t['total']!=sum(i['qty']*i['price'] for i in items) or t.get('method') not in ('Tunai','QRIS','Transfer','Kartu/EDC') or not n(t.get('cash')) or not n(t.get('change')) or t['cash']-t['change']!=t['total']: raise ValueError('Pembayaran tidak valid')
    for k in ('sales','production','moves','expenses'):
        if not all(string(t.get('time')) for t in s[k]): raise ValueError('Waktu transaksi tidak valid')
    for x in s['production']:
        if not n(x.get('qty'),True) or x['qty']<=0 or not isinstance(x.get('materials'),list): raise ValueError('Produksi tidak valid')
    for x in s['expenses']:
        if not n(x.get('amount'),True) or x['amount']<=0: raise ValueError('Pengeluaran tidak valid')
    return json.dumps(s,ensure_ascii=False,separators=(',',':'),allow_nan=False)

def apply(payload,resolve=False):
    rid=payload.get('requestId')
    if not isinstance(rid,str) or not re.fullmatch(r'[A-Za-z0-9_-]{8,100}',rid): raise ValueError('ID permintaan tidak valid')
    c=connect()
    try:
        c.execute('BEGIN IMMEDIATE')
        prev=c.execute('SELECT outcome FROM requests WHERE id=?',(rid,)).fetchone()
        if prev: outcome=prev[0]
        elif resolve:
            outcome='cancelled'; c.execute('INSERT INTO requests VALUES (?,?)',(rid,outcome))
        else:
            current=snapshot(c)
            if type(payload.get('expectedVersion')) is not int: raise ValueError('Versi tidak valid')
            if payload['expectedVersion']!=current['version']: outcome='conflict'
            else:
                data=validate(payload.get('state'))
                c.execute('UPDATE state SET version=version+1,data=? WHERE id=1',(data,));outcome='saved'
            c.execute('INSERT INTO requests VALUES (?,?)',(rid,outcome))
        result={'outcome':outcome,**snapshot(c)}; c.execute('COMMIT');return result
    except Exception:
        if c.in_transaction:c.execute('ROLLBACK')
        raise
    finally:c.close()

class Handler(BaseHTTPRequestHandler):
    def reply(self,status,value):
        b=json.dumps(value,ensure_ascii=False,separators=(',',':')).encode();self.send_response(status);self.send_header('Content-Type','application/json; charset=utf-8');self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(b)));self.end_headers();self.wfile.write(b)
    def auth(self):
        if not hmac.compare_digest(self.headers.get('Authorization','').encode(),('Bearer '+KEY).encode()):self.reply(401,{'error':'Kode koneksi salah'});return False
        return True
    def do_GET(self):
        if self.path=='/health':self.reply(200,{'ok':True});return
        if not self.auth():return
        if self.path!='/api/state':self.reply(404,{'error':'Tidak ditemukan'});return
        with closing(connect()) as c:self.reply(200,snapshot(c))
    def do_POST(self):
        if not self.auth():return
        if self.path not in ('/api/commit','/api/resolve'):self.reply(404,{'error':'Tidak ditemukan'});return
        try:
            length=int(self.headers.get('Content-Length','0'))
            if not 0<length<=LIMIT:self.reply(413,{'error':'Ukuran data tidak didukung'});return
            body=json.loads(self.rfile.read(length));
            if not isinstance(body,dict):raise ValueError('Format permintaan salah')
            self.reply(200,apply(body,self.path=='/api/resolve'))
        except (ValueError,TypeError,OverflowError) as e:self.reply(400,{'error':str(e)})
        except (sqlite3.Error,OSError):self.reply(503,{'error':'Database tidak tersedia; periksa status sebelum mengulang'})
    def log_message(self,fmt,*args): super().log_message(fmt,*args)

if __name__=='__main__':
    initialize();ThreadingHTTPServer(('0.0.0.0',int(os.getenv('PORT','8080'))),Handler).serve_forever()
