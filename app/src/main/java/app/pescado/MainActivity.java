package app.pescado;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.content.Intent;
import androidx.webkit.WebViewAssetLoader;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.webkit.JavascriptInterface;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.ContentResolver;
import android.database.Cursor;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private static final int PICK = 7;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try { startActivityForResult(params.createIntent(), PICK); } catch (Exception e) { fileCb = null; return false; }
                return true;
            }
        });
        web.addJavascriptInterface(new Ponte(), "PescadoNative");
        setContentView(web);
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
        checarAtualizacao(false);
    }

    // ---------- Ponte com o app (JS) ----------
    class Ponte {
        @JavascriptInterface public String versao() { return BuildConfig.VERSION_NAME; }
        @JavascriptInterface public void atualizar() { runOnUiThread(() -> checarAtualizacao(true)); }
        @JavascriptInterface public void salvarBackup(String json) { new Thread(() -> gravarBackup(json)).start(); }
        @JavascriptInterface public void barras(String cor, boolean escuro) { runOnUiThread(() -> pintarBarras(cor, escuro)); }
    }

    // ---------- Barras do sistema na cor do tema ----------
    private void pintarBarras(String cor, boolean escuro) {
        try {
            int c = android.graphics.Color.parseColor(cor);
            android.view.Window w = getWindow();
            w.setStatusBarColor(c);
            w.setNavigationBarColor(c);
            web.setBackgroundColor(c);
            android.view.View d = w.getDecorView();
            int f = d.getSystemUiVisibility();
            int claro = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) claro |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            d.setSystemUiVisibility(escuro ? (f & ~claro) : (f | claro));
        } catch (Exception e) { }
    }

    // ---------- Atualização ----------
    private boolean checando = false;
    private void checarAtualizacao(boolean manual) {
        if (checando) return;
        checando = true;
        if (manual) Toast.makeText(this, "Procurando atualização…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String tag = null, url = null;
            try {
                JSONObject r = new JSONObject(baixarTexto("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest"));
                tag = r.getString("tag_name");
                JSONArray a = r.getJSONArray("assets");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    if (o.getString("name").endsWith(".apk")) url = o.getString("browser_download_url");
                }
            } catch (Exception e) { }
            final String t = tag, u = url;
            runOnUiThread(() -> {
                checando = false;
                int nova = codigo(t);
                if (t != null && u != null && nova > BuildConfig.VERSION_CODE) {
                    new AlertDialog.Builder(this)
                        .setTitle("Saiu versão nova 🐟")
                        .setMessage("Pescado " + t + " está disponível. Seus dados continuam aqui.")
                        .setPositiveButton("Atualizar", (d, w) -> baixarApk(u))
                        .setNegativeButton("Depois", null).show();
                } else if (manual) {
                    Toast.makeText(this, t == null ? "Sem internet ou sem resposta do GitHub." : "Você já está na versão mais nova.", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private static int codigo(String tag) {
        if (tag == null) return -1;
        try { String[] p = tag.replace("v", "").split("\\."); return p[0].equals("2") ? 100 + Integer.parseInt(p[1]) : -1; }
        catch (Exception e) { return -1; }
    }

    private static String baixarTexto(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(8000); c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    private void baixarApk(String u) {
        final AlertDialog prog = new AlertDialog.Builder(this).setTitle("Baixando…").setMessage("0%").setCancelable(false).show();
        new Thread(() -> {
            File dir = new File(getExternalFilesDir(null) != null ? getExternalFilesDir(null) : getFilesDir(), "upd");
            dir.mkdirs();
            File f = new File(dir, "Pescado.apk");
            Exception erro = null;
            try {
                HttpURLConnection c = null; String atual = u;
                for (int i = 0; i < 6; i++) {
                    c = (HttpURLConnection) new URL(atual).openConnection();
                    c.setInstanceFollowRedirects(false); c.setConnectTimeout(15000); c.setReadTimeout(30000);
                    int code = c.getResponseCode();
                    if (code >= 300 && code < 400) { atual = c.getHeaderField("Location"); c.disconnect(); continue; }
                    break;
                }
                long total = c.getContentLengthLong(), lido = 0; int ult = -1;
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n); lido += n;
                        if (total > 0) { final int pc = (int) (lido * 100 / total); if (pc != ult) { ult = pc; runOnUiThread(() -> prog.setMessage(pc + "%")); } }
                    }
                } finally { c.disconnect(); }
            } catch (Exception e) { erro = e; }
            final Exception er = erro;
            runOnUiThread(() -> {
                prog.dismiss();
                if (er != null) { Toast.makeText(this, "Não deu pra baixar. Tenta de novo depois.", Toast.LENGTH_LONG).show(); return; }
                try {
                    Uri uri = FileProvider.getUriForFile(this, "app.pescado.files", f);
                    Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) { Toast.makeText(this, "Não consegui abrir o instalador.", Toast.LENGTH_LONG).show(); }
            });
        }).start();
    }

    // ---------- Backup automático em Downloads/Pescado ----------
    private static final String BK_NOME = "pescado-backup.json";
    private synchronized void gravarBackup(String json) {
        try {
            byte[] dados = json.getBytes(StandardCharsets.UTF_8);
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContentResolver();
                Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                Uri alvo = null;
                try (Cursor cu = cr.query(col, new String[]{MediaStore.MediaColumns._ID},
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                        new String[]{BK_NOME, Environment.DIRECTORY_DOWNLOADS + "/Pescado/"}, null)) {
                    if (cu != null && cu.moveToFirst()) alvo = Uri.withAppendedPath(col, String.valueOf(cu.getLong(0)));
                }
                if (alvo == null) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, BK_NOME);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pescado/");
                    alvo = cr.insert(col, v);
                }
                if (alvo == null) return;
                try (OutputStream out = cr.openOutputStream(alvo, "wt")) { out.write(dados); }
            } else {
                File dir = new File(getExternalFilesDir(null), "backup"); dir.mkdirs();
                try (OutputStream out = new FileOutputStream(new File(dir, BK_NOME))) { out.write(dados); }
            }
        } catch (Exception e) { }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK && fileCb != null) { fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data)); fileCb = null; }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        // Fecha janelas abertas do app (Esc) antes de sair
        web.evaluateJavascript(
            "(function(){var o=document.querySelector('.shade.on,.burst.on');if(o){document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));return 1}return 0})()",
            v -> { if (!"1".equals(v)) MainActivity.super.onBackPressed(); });
    }
}
