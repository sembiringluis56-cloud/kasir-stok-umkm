package id.umkm.kasirstok;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.util.AtomicFile;
import android.util.Base64;
import android.view.WindowInsets;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class MainActivity extends Activity {
    private static final String HOME = "file:///android_asset/index.html";
    private static final int SAVE = 101, PICK = 102;
    private static final int MAX_FILE = 32 * 1024 * 1024;
    private WebView web, printWeb;
    private AtomicFile stateFile;
    private ValueCallback<Uri[]> picker;
    private byte[] pending;
    private String pendingName, pendingType;
    private boolean exporting;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        stateFile = new AtomicFile(new File(getFilesDir(), "kasir-state.json"));
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(20,92,80));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1,-1));
        if (Build.VERSION.SDK_INT >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return insets;
            });
        }
        setContentView(root);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setBlockNetworkLoads(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.addJavascriptInterface(new Bridge(), "AndroidKasir");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) { return true; }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                if (HOME.equals(req.getUrl().toString())) {
                    try { return new WebResourceResponse("text/html", "UTF-8", getAssets().open("index.html")); }
                    catch (IOException ex) { return blocked(); }
                }
                return blocked();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try { startActivityForResult(i, PICK); }
                catch (Exception e) { picker.onReceiveValue(null); picker=null; message("Pemilih file tidak tersedia."); }
                return true;
            }
        });
        web.loadUrl(HOME);
    }
    private WebResourceResponse blocked() { return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", java.util.Collections.emptyMap(), new ByteArrayInputStream(new byte[0])); }
    private void message(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }
    private final class Bridge {
        @JavascriptInterface public String cloudUrl() { return getPreferences(MODE_PRIVATE).getString("cloud_url", ""); }
        @JavascriptInterface public String pendingId() { return getPreferences(MODE_PRIVATE).getString("pending_id", ""); }
        @JavascriptInterface public boolean setPending(String id) { return getPreferences(MODE_PRIVATE).edit().putString("pending_id",id).commit(); }
        @JavascriptInterface public boolean configureCloud(String url, String key) {
            try {
                java.net.URI u = new java.net.URI(url.trim());
                if (!"https".equals(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null || u.getQuery()!=null || u.getFragment()!=null || !(u.getPath().isEmpty() || "/".equals(u.getPath())) || key.length()<32 || !pendingId().isEmpty()) return false;
                return getPreferences(MODE_PRIVATE).edit().putString("cloud_url",url.trim().replaceAll("/+$", "")).putString("cloud_key",key).commit();
            } catch (Exception e) { return false; }
        }
        @JavascriptInterface public String cloudRequest(String path,String body) {
            javax.net.ssl.HttpsURLConnection conn=null;
            try {
                if (!(path.equals("/api/state") || path.equals("/api/commit") || path.equals("/api/resolve"))) throw new IOException("Endpoint tidak valid");
                String url=cloudUrl(), key=getPreferences(MODE_PRIVATE).getString("cloud_key", "");
                if(url.isEmpty() || key.isEmpty()) throw new IOException("Atur koneksi database dahulu");
                conn=(javax.net.ssl.HttpsURLConnection)new java.net.URL(url+path).openConnection();
                conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(7000);conn.setReadTimeout(10000);
                conn.setRequestProperty("Authorization","Bearer "+key);conn.setRequestProperty("Accept","application/json");
                if(!path.equals("/api/state")){byte[] bytes=body.getBytes(StandardCharsets.UTF_8);if(bytes.length>16*1024*1024)throw new IOException("Data terlalu besar");conn.setRequestMethod("POST");conn.setDoOutput(true);conn.setRequestProperty("Content-Type","application/json");conn.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=conn.getOutputStream()){out.write(bytes);}}
                int status=conn.getResponseCode();InputStream source=status>=200&&status<300?conn.getInputStream():conn.getErrorStream();
                if(source==null)throw new IOException("Respons server tidak tersedia");
                ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=source){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>32*1024*1024)throw new IOException("Respons terlalu besar");}}
                JSONObject result=new JSONObject(out.toString("UTF-8"));result.put("httpStatus",status);return result.toString();
            } catch(Exception ex){try{return new JSONObject().put("httpStatus",0).put("error","Koneksi database gagal. Periksa internet dan alamat server.").toString();}catch(Exception ignored){return "{}";}}
            finally{if(conn!=null)conn.disconnect();}
        }
        @JavascriptInterface public synchronized String readState() {
            try { return new String(stateFile.readFully(), StandardCharsets.UTF_8); }
            catch (FileNotFoundException ex) { return "null"; }
            catch (IOException ex) { throw new IllegalStateException("Gagal membaca data",ex); }
        }
        @JavascriptInterface public synchronized boolean writeState(String data) {
            FileOutputStream out = null;
            try {
                new JSONObject(data);
                out = stateFile.startWrite();
                out.write(data.getBytes(StandardCharsets.UTF_8));
                stateFile.finishWrite(out);
                return true;
            } catch (Exception ex) {
                if (out != null) stateFile.failWrite(out);
                return false;
            }
        }
        @JavascriptInterface public void exportFile(String name, String type, String encoded) {
            if (name == null || !name.matches("[a-zA-Z0-9._-]{1,100}") || name.contains("..") || encoded == null || encoded.length() > (MAX_FILE * 4L / 3L + 8)) { runOnUiThread(() -> message("File ekspor tidak valid atau terlalu besar.")); return; }
            if (!("application/json".equals(type) && name.endsWith(".json")) && !("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet".equals(type) && name.endsWith(".xlsx"))) return;
            try {
                byte[] data = Base64.decode(encoded, Base64.DEFAULT);
                if (data.length > MAX_FILE) throw new IOException("Terlalu besar");
                runOnUiThread(() -> chooseExport(name,type,data));
            } catch (Exception e) { runOnUiThread(() -> message("Gagal menyiapkan ekspor.")); }
        }
        @JavascriptInterface public void printHtml(String html) { if(html != null) runOnUiThread(() -> printDocument(html)); }
    }
    private void chooseExport(String name,String type,byte[] data) {
        if (exporting) { message("Selesaikan ekspor sebelumnya."); return; }
        exporting = true;
        new AlertDialog.Builder(this).setTitle("Ekspor " + name)
            .setItems(new String[]{"Simpan file", "Bagikan ke aplikasi lain"},(d, which) -> {
                if (which == 0) {
                    pending=data; pendingName=name; pendingType=type;
                    Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE,name);
                    try {startActivityForResult(i,SAVE);} catch(Exception ex){clearExport();message("Lokasi simpan tidak tersedia.");}
                } else { share(name,type,data); clearExport(); }
            }).setOnCancelListener(d->clearExport()).show();
    }
    private void clearExport(){pending=null; pendingName=null; pendingType=null; exporting=false;}
    private void share(String name,String type,byte[] data) {
        try {
            File dir=new File(getCacheDir(),"reports/"+UUID.randomUUID());
            if (!dir.mkdirs()) throw new IOException("Cache tidak tersedia");
            File f=new File(dir,name);
            try(FileOutputStream out=new FileOutputStream(f)){out.write(data);}
            Uri u=FileProvider.getUriForFile(this,getPackageName()+".files",f);
            Intent i=new Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM,u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri(name,u));
            startActivity(Intent.createChooser(i,"Bagikan laporan atau cadangan"));
        } catch(Exception e){message("Tidak dapat membagikan file.");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data) {
        super.onActivityResult(req,result,data);
        if(req==PICK){
            if(picker!=null){picker.onReceiveValue(result==RESULT_OK && data!=null && data.getData()!=null?new Uri[]{data.getData()}:null);picker=null;}
        } else if(req==SAVE){
            if(result==RESULT_OK && data!=null && data.getData()!=null){
                if(pending==null){message("Ekspor terputus. Ulangi ekspor.");}
                else try(OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){
                    if(out==null)throw new IOException("Tidak dapat membuka file");out.write(pending);out.flush();message("File berhasil disimpan.");
                } catch(Exception e){message("Gagal menyimpan file. Silakan ulangi.");}
            }
            clearExport();
        }
    }
    private void printDocument(String html){
        if(printWeb!=null){message("Selesaikan cetak sebelumnya.");return;}
        printWeb=new WebView(this);
        WebSettings settings=printWeb.getSettings(); settings.setJavaScriptEnabled(false); settings.setBlockNetworkLoads(true); settings.setAllowFileAccess(false);settings.setAllowContentAccess(true);
        printWeb.setWebViewClient(new WebViewClient(){
            private boolean started;
            @Override public void onPageFinished(WebView v,String url){
                if(started)return;started=true;
                try {
                    PrintManager pm=(PrintManager)getSystemService(PRINT_SERVICE);
                    if(pm==null)throw new IllegalStateException();
                    android.print.PrintDocumentAdapter adapter=v.createPrintDocumentAdapter("Kasir dan Stok");
                    pm.print("Kasir dan Stok",new android.print.PrintDocumentAdapter(){
                        @Override public void onStart(){adapter.onStart();}
                        @Override public void onLayout(PrintAttributes oldA,PrintAttributes newA,android.os.CancellationSignal c,LayoutResultCallback cb,Bundle ex){adapter.onLayout(oldA,newA,c,cb,ex);}
                        @Override public void onWrite(android.print.PageRange[] pages,android.os.ParcelFileDescriptor dest,android.os.CancellationSignal c,WriteResultCallback cb){adapter.onWrite(pages,dest,c,cb);}
                        @Override public void onFinish(){try{adapter.onFinish();}finally{runOnUiThread(()->disposePrint());}}
                    },new PrintAttributes.Builder().build());
                }catch(Exception e){disposePrint();message("Layanan cetak tidak tersedia.");}
            }
        });
        String doc="<!doctype html><html><head><meta charset='UTF-8'><style>body{font:11px sans-serif;color:#111}h1{font-size:19px}h2{font-size:15px}table{border-collapse:collapse;width:100%;table-layout:auto}td,th{border:1px solid #bbb;padding:4px;overflow-wrap:anywhere}th{background:#eee}.receipt{font-family:monospace;white-space:pre-wrap;max-width:280px;margin:auto}tr{break-inside:avoid}</style></head><body>"+html+"</body></html>";
        printWeb.loadDataWithBaseURL(null,doc,"text/html","UTF-8",null);
    }
    private void disposePrint(){if(printWeb!=null){printWeb.destroy();printWeb=null;}}
    @Override public void onBackPressed(){web.evaluateJavascript("window.kasirBack ? window.kasirBack() : false",result->{if(!"true".equals(result))new AlertDialog.Builder(this).setMessage("Keluar dari aplikasi? Data yang sudah disimpan tetap tersedia.").setNegativeButton("Batal",null).setPositiveButton("Keluar",(d,w)->finish()).show();});}
    @Override protected void onDestroy(){if(picker!=null){picker.onReceiveValue(null);picker=null;}disposePrint();if(web!=null){web.removeJavascriptInterface("AndroidKasir");web.destroy();}super.onDestroy();}
}
