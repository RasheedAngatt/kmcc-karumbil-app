package com.kmcc.karumbil;

import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {

    private static final String SITE_URL = "https://karumbilkmcc.blogspot.com/";
    private static final String UPDATE_JSON_URL = "";

    private WebView webView;
    private SwipeRefreshLayout swipeRefresh;
    private LinearLayout noInternetView;
    private Button btnRetry;
    private ValueCallback<Uri[]> filePathCallback;
    private long activeUpdateDownloadId = -1L;
    private int queuedVersionCode = -1;
    private boolean receiverRegistered = false;
    private final Handler updateHandler = new Handler(Looper.getMainLooper());
    private final Runnable periodicUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            checkForAppUpdate();
            updateHandler.postDelayed(this, 6L * 60L * 60L * 1000L);
        }
    };

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] results = null;
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Uri dataUri = result.getData().getData();
                    if (dataUri != null) results = new Uri[]{dataUri};
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    private final BroadcastReceiver downloadCompleteReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
            if (id == -1L || id != activeUpdateDownloadId) return;
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
            try (Cursor c = dm.query(q)) {
                if (c != null && c.moveToFirst()) {
                    int statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                    int uriIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
                    int status = statusIdx >= 0 ? c.getInt(statusIdx) : -1;
                    String localUri = uriIdx >= 0 ? c.getString(uriIdx) : null;
                    if (status == DownloadManager.STATUS_SUCCESSFUL && localUri != null) {
                        installApkFromUri(Uri.parse(localUri));
                    }
                }
            } catch (Exception ignored) {
            }
        }
    };

    private boolean isNetworkAvailable() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } else {
            @SuppressWarnings("deprecation")
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        }
    }

    private void showNoInternetScreen() {
        if (swipeRefresh != null) {
            swipeRefresh.setRefreshing(false);
            swipeRefresh.setVisibility(View.GONE);
        }
        if (noInternetView != null) {
            noInternetView.setVisibility(View.VISIBLE);
        }
    }

    private void hideNoInternetScreen() {
        if (noInternetView != null) {
            noInternetView.setVisibility(View.GONE);
        }
        if (swipeRefresh != null) {
            swipeRefresh.setVisibility(View.VISIBLE);
        }
    }

    private void loadSiteWithNetworkCheck(boolean forceReload) {
        if (!isNetworkAvailable()) {
            showNoInternetScreen();
            return;
        }
        hideNoInternetScreen();
        String curUrl = webView.getUrl();
        if (forceReload || curUrl == null || curUrl.isEmpty() || "about:blank".equals(curUrl)) {
            webView.loadUrl(SITE_URL);
        } else {
            webView.reload();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        swipeRefresh = findViewById(R.id.swipeRefresh);
        webView = findViewById(R.id.webView);
        noInternetView = findViewById(R.id.noInternetView);
        btnRetry = findViewById(R.id.btnRetry);

        btnRetry.setOnClickListener(v -> {
            if (!isNetworkAvailable()) {
                Toast.makeText(MainActivity.this, "ഇപ്പോഴും ഇന്റർനെറ്റ് കണക്ഷൻ ഇല്ല.", Toast.LENGTH_SHORT).show();
                showNoInternetScreen();
                return;
            }
            hideNoInternetScreen();
            swipeRefresh.setRefreshing(true);
            webView.clearCache(false);
            webView.loadUrl(SITE_URL);
            checkForAppUpdate();
        });

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        swipeRefresh.setColorSchemeColors(0xFF064635, 0xFFB8892B, 0xFF0C6B50);
        swipeRefresh.setOnRefreshListener(() -> {
            if (!isNetworkAvailable()) {
                showNoInternetScreen();
                return;
            }
            hideNoInternetScreen();
            webView.clearCache(false);
            webView.reload();
            checkForAppUpdate();
        });

        webView.addJavascriptInterface(new DownloadBridge(), "AndroidDownload");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (swipeRefresh != null && swipeRefresh.isRefreshing()) {
                    swipeRefresh.setRefreshing(false);
                }
                if (isNetworkAvailable() && !"about:blank".equals(url)) {
                    hideNoInternetScreen();
                }
                String js = "(function(){if(typeof loadPersonal==='function'&&document.body&&document.body.classList.contains('loggedin')){var p=document.getElementById('p-minfo');if(p&&p.style.display!=='none'){loadPersonal();}}})();";
                view.evaluateJavascript(js, null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame()) {
                    if (!isNetworkAvailable()) {
                        showNoInternetScreen();
                    }
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("upi:") || url.startsWith("tel:") || url.startsWith("mailto:")
                        || url.startsWith("whatsapp:") || url.contains("wa.me/")) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "App not found", Toast.LENGTH_SHORT).show();
                    }
                    return true;
                }
                if (!isNetworkAvailable()) {
                    showNoInternetScreen();
                    return true;
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    fileChooserLauncher.launch(params.createIntent());
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
            if (url.startsWith("data:")) {
                saveDataUrl(url, fileName, mimeType);
            } else if (url.startsWith("blob:")) {
                String js = "(function(){" +
                        "fetch('" + url + "').then(function(r){return r.blob();}).then(function(b){" +
                        "var fr=new FileReader();fr.onloadend=function(){" +
                        "AndroidDownload.saveFile(fr.result,'" + fileName.replace("'", "") + "',b.type||'" + mimeType + "');" +
                        "};fr.readAsDataURL(b);});})();";
                webView.evaluateJavascript(js, null);
            } else if (url.toLowerCase().contains(".apk")) {
                startApkDownload(url, "Latest");
            } else {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Download failed", Toast.LENGTH_SHORT).show();
                }
            }
        });

        loadSiteWithNetworkCheck(true);
        checkForAppUpdate();
        updateHandler.postDelayed(periodicUpdateRunnable, 6L * 60L * 60L * 1000L);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(downloadCompleteReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(downloadCompleteReceiver, filter);
            }
            receiverRegistered = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isNetworkAvailable()) {
            showNoInternetScreen();
            return;
        }
        hideNoInternetScreen();
        checkForAppUpdate();
        if (webView != null) {
            String curUrl = webView.getUrl();
            if (curUrl == null || curUrl.isEmpty() || "about:blank".equals(curUrl)) {
                webView.loadUrl(SITE_URL);
            } else {
                webView.evaluateJavascript("(function(){if(typeof loadTexts==='function'){try{localStorage.removeItem('kmcc_tx_ts');}catch(e){}loadTexts();}if(typeof loadPersonal==='function'&&document.body&&document.body.classList.contains('loggedin')){var p=document.getElementById('p-minfo');if(p&&p.style.display!=='none'){loadPersonal();}}})();", null);
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (receiverRegistered) {
            try {
                unregisterReceiver(downloadCompleteReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        updateHandler.removeCallbacks(periodicUpdateRunnable);
    }

    private void checkForAppUpdate() {
        if (!isNetworkAvailable()) return;
        Executors.newSingleThreadExecutor().execute(() -> {
            HttpURLConnection conn = null;
            try {
                String targetUrl = (UPDATE_JSON_URL != null && !UPDATE_JSON_URL.trim().isEmpty())
                        ? UPDATE_JSON_URL.trim()
                        : SITE_URL;
                URL u = new URL(targetUrl);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Cache-Control", "no-cache");
                if (conn.getResponseCode() != 200) return;

                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                String raw = sb.toString().trim();
                JSONObject obj = null;
                if (raw.startsWith("{")) {
                    obj = new JSONObject(raw);
                } else {
                    Matcher m = Pattern.compile("<!--KMCC_APP_UPDATE:(\\{.*?\\})-->").matcher(raw);
                    if (m.find() && m.group(1) != null) {
                        obj = new JSONObject(m.group(1));
                    }
                }

                if (obj != null) {
                    int remoteCode = obj.optInt("versionCode", 0);
                    String apkUrl = obj.optString("apkUrl", "").trim();
                    String verName = obj.optString("versionName", "New");
                    if (remoteCode > BuildConfig.VERSION_CODE && remoteCode != queuedVersionCode && apkUrl.startsWith("http")) {
                        queuedVersionCode = remoteCode;
                        runOnUiThread(() -> startApkDownload(apkUrl, verName));
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void startApkDownload(String apkUrl, String verName) {
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            String safeVer = verName.replaceAll("[^a-zA-Z0-9._-]", "_");
            String fileName = "KMCC-Karumbil-v" + safeVer + ".apk";
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl))
                    .setTitle("KMCC Karumbil Update (" + verName + ")")
                    .setDescription("Downloading new application version...")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            activeUpdateDownloadId = dm.enqueue(req);
            Toast.makeText(this, "Downloading update (" + verName + ") to Downloads...", Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {
        }
    }

    private void installApkFromUri(Uri uri) {
        try {
            Uri apkUri = uri;
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                File f = new File(uri.getPath());
                apkUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Open Downloads folder to install the updated APK.", Toast.LENGTH_LONG).show();
        }
    }

    private void saveDataUrl(String dataUrl, String fileName, String mimeType) {
        try {
            int comma = dataUrl.indexOf(",");
            if (comma < 0) return;
            String header = dataUrl.substring(0, comma);
            String base64 = dataUrl.substring(comma + 1);
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);

            if (header.contains("image/png")) {
                mimeType = "image/png";
                if (!fileName.endsWith(".png")) fileName = "KMCC-Card-" + System.currentTimeMillis() + ".png";
            } else if (header.contains("application/pdf")) {
                mimeType = "application/pdf";
                if (!fileName.endsWith(".pdf")) fileName = "KMCC-Document-" + System.currentTimeMillis() + ".pdf";
            } else if (header.contains("text/csv")) {
                mimeType = "text/csv";
                if (!fileName.endsWith(".csv")) fileName = "KMCC-Members-" + System.currentTimeMillis() + ".csv";
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out != null) out.write(bytes);
                    }
                }
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                File file = new File(dir, fileName);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(bytes);
                }
            }

            String finalName = fileName;
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to Downloads: " + finalName, Toast.LENGTH_LONG).show());
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "Save failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }

    private class DownloadBridge {
        @JavascriptInterface
        public void saveFile(String dataUrl, String fileName, String mimeType) {
            saveDataUrl(dataUrl, fileName, mimeType);
        }
    }

    @Override
    public void onBackPressed() {
        if (noInternetView != null && noInternetView.getVisibility() == View.VISIBLE) {
            super.onBackPressed();
            return;
        }
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
