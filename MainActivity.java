package com.trix.sharaka;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.Toast;
import java.net.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final int PORT = 8080;
    private static boolean serverRunning;
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest micRequest;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!serverRunning) {
            try {
                final Context app = getApplicationContext();
                new Server(name -> app.getAssets().open(name)).start(PORT);
                serverRunning = true;
            } catch (Exception e) {
                Toast.makeText(this, "المنفذ 8080 مشغول. أغلق Termux أو أعد تشغيل الهاتف", Toast.LENGTH_LONG).show();
            }
        }
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "App");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = params.isCaptureEnabled()
                        ? new Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
                        : params.createIntent();
                try {
                    startActivityForResult(intent, 1);
                } catch (Exception e) {
                    try {
                        startActivityForResult(params.createIntent(), 1);
                    } catch (Exception e2) {
                        fileCallback = null;
                        return false;
                    }
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                    } else {
                        micRequest = request;
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
                    }
                });
            }
        });
        web.loadUrl("file:///android_asset/start.html");
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != 2 || micRequest == null) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
            micRequest.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
        else micRequest.deny();
        micRequest = null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || fileCallback == null) return;
        Uri[] uris = result == RESULT_OK && data != null && data.getData() != null ? new Uri[]{data.getData()} : null;
        fileCallback.onReceiveValue(uris);
        fileCallback = null;
    }

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setMessage("الخروج من اللعبة؟ إذا كنت صاحب الغرفة ستنقطع عن الجميع.")
                .setPositiveButton("خروج", (d, w) -> finishAndRemoveTask())
                .setNegativeButton("ابقَ", null)
                .show();
    }

    // شبكة بدون إنترنت: نجبر التطبيق على استعمال الواي فاي بدل بيانات الهاتف
    private void useWifi(boolean on) {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        cm.bindProcessToNetwork(null);
        if (!on) return;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                cm.bindProcessToNetwork(n);
                return;
            }
        }
    }

    private class Bridge {
        /** عنوان صاحب الغرفة المتوقّع: بوابة شبكة الواي فاي */
        @JavascriptInterface
        public String gateway() {
            WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            int g = w.getDhcpInfo().gateway;
            return g == 0 ? "" : (g & 255) + "." + (g >> 8 & 255) + "." + (g >> 16 & 255) + "." + (g >> 24 & 255);
        }

        /** عناوين هذا الهاتف، ليدخل منها من لا يملك التطبيق */
        @JavascriptInterface
        public String address() {
            List<String> out = new ArrayList<>();
            try {
                for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    String n = i.getName();
                    if (!(n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan"))) continue;
                    for (InetAddress a : Collections.list(i.getInetAddresses()))
                        if (a instanceof Inet4Address && !a.isLoopbackAddress())
                            out.add("http://" + a.getHostAddress() + ":" + PORT);
                }
            } catch (Exception ignored) {
            }
            return android.text.TextUtils.join("  أو  ", out);
        }

        @JavascriptInterface
        public void host() {
            runOnUiThread(() -> {
                useWifi(false);
                web.loadUrl("http://localhost:" + PORT + "/");
            });
        }

        @JavascriptInterface
        public void join(String ip) {
            if (!ip.matches("[0-9.]{7,15}")) return;
            runOnUiThread(() -> {
                useWifi(true);
                web.loadUrl("http://localhost:" + PORT + "/?server=" + Uri.encode("http://" + ip + ":" + PORT));
            });
        }
    }
}
