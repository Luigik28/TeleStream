package org.telegram.tv.webapp;

import android.os.Build;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.telegram.messenger.BuildVars;

import java.util.Collections;
import java.util.Locale;

/**
 * Makes a mini app WebView running on the TV look like Telegram for Android on a phone.
 *
 * Telegram's own container already sends platform=android and a Telegram-Android user agent,
 * but on the TV everything else gives it away: the Chrome token has no "Mobile", the device
 * model is the TV's, UA client hints say mobile=false, there is no touch support and the
 * screen is landscape 960x540. Each of these is patched here to a typical phone.
 */
final class PhoneSpoof {

    /** CSS-pixel size of the virtual phone screen the mini app is rendered into. */
    static final int PHONE_WIDTH_DP = 360;
    static final int PHONE_HEIGHT_DP = 640;

    private static final String PHONE_MANUFACTURER = "Samsung";
    private static final String PHONE_MODEL = "SM-S911B"; // Galaxy S23
    private static final String PHONE_ANDROID = "14";
    private static final int PHONE_SDK = 34;

    private PhoneSpoof() {}

    /**
     * The container's user agent has the APK's version, which is TeleStream's: the page gets the
     * one of the Telegram it's made from. Also on a phone.
     */
    static void useTelegramVersion(WebView webView) {
        WebSettings settings = webView.getSettings();
        String ua = settings.getUserAgentString();
        if (ua == null) return;
        settings.setUserAgentString(ua.replaceAll("Telegram-Android/[^ ]+",
            "Telegram-Android/" + BuildVars.BUILD_VERSION_STRING));
    }

    static void apply(WebView webView) {
        WebSettings settings = webView.getSettings();
        String ua = phoneUserAgent(settings.getUserAgentString());
        settings.setUserAgentString(ua);
        android.util.Log.d(TvWebAppActivity.TAG, "user agent: " + ua);

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            try {
                UserAgentMetadata current = WebSettingsCompat.getUserAgentMetadata(settings);
                UserAgentMetadata spoofed = new UserAgentMetadata.Builder(current)
                    .setMobile(true)
                    .setModel(PHONE_MODEL)
                    .setPlatform("Android")
                    .setPlatformVersion(PHONE_ANDROID + ".0.0")
                    .build();
                WebSettingsCompat.setUserAgentMetadata(settings, spoofed);
            } catch (Throwable e) {
                android.util.Log.w(TvWebAppActivity.TAG, "user agent metadata", e);
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, documentStartScript(),
                Collections.singleton("*"));
        } else {
            android.util.Log.w(TvWebAppActivity.TAG, "DOCUMENT_START_SCRIPT unsupported: no touch/screen spoofing");
        }
    }

    /**
     * Telegram's container builds "Mozilla/5.0 (Linux; Android 12; K) AppleWebKit/537.36
     * (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36 Telegram-Android/x (Sony BRAVIA_BF1;
     * Android 12; SDK 31; HIGH)": on a phone the Chrome token reads "Mobile Safari" and the
     * Telegram suffix names the phone.
     */
    static String phoneUserAgent(String ua) {
        if (ua == null) ua = "";
        ua = ua.replaceAll("\\(Linux; Android [^;)]*;", "(Linux; Android " + PHONE_ANDROID + ";");
        if (!ua.contains("Mobile Safari")) {
            ua = ua.replace(" Safari/", " Mobile Safari/");
        }
        String device = "(" + PHONE_MANUFACTURER + " " + PHONE_MODEL + "; Android " + PHONE_ANDROID
            + "; SDK " + PHONE_SDK + "; HIGH)";
        ua = ua.replaceAll("(Telegram-Android/[^ ]+) \\([^)]*\\)", "$1 " + device);
        return ua;
    }

    /**
     * Runs before any page script: touch support, coarse pointer without hover, and a portrait
     * screen matching the virtual phone (the TV reports 960x540 landscape).
     */
    private static String documentStartScript() {
        return String.format(Locale.US, "(function(){try{"
            + "var W=%d,H=%d;"
            + "function def(o,p,v){try{Object.defineProperty(o,p,{get:function(){return v;},configurable:true});}catch(e){}}"
            + "def(Navigator.prototype,'maxTouchPoints',5);"
            + "if(!('ontouchstart' in window)){window.ontouchstart=null;document.ontouchstart=null;}"
            + "def(Screen.prototype,'width',W);def(Screen.prototype,'height',H);"
            + "def(Screen.prototype,'availWidth',W);def(Screen.prototype,'availHeight',H);"
            + "try{if(screen.orientation){def(ScreenOrientation.prototype,'type','portrait-primary');def(ScreenOrientation.prototype,'angle',0);}}catch(e){}"
            + "var mm=window.matchMedia;"
            + "if(mm){window.matchMedia=function(q){var s=String(q),r=null;"
            + "if(/\\(\\s*(any-)?pointer\\s*:\\s*coarse\\s*\\)/.test(s))r=true;"
            + "else if(/\\(\\s*(any-)?pointer\\s*:\\s*fine\\s*\\)/.test(s))r=false;"
            + "else if(/\\(\\s*(any-)?hover\\s*:\\s*none\\s*\\)/.test(s))r=true;"
            + "else if(/\\(\\s*(any-)?hover\\s*:\\s*hover\\s*\\)/.test(s))r=false;"
            + "var m=mm.call(window,q);"
            + "if(r!==null){try{Object.defineProperty(m,'matches',{value:r});}catch(e){}}"
            + "return m;};}"
            + "}catch(e){}})();",
            PHONE_WIDTH_DP, PHONE_HEIGHT_DP);
    }

    /** True if this device's WebView can host bot mini apps (Telegram requires this feature). */
    static boolean isWebViewSupported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER);
        } catch (Throwable e) {
            return false;
        }
    }

    static String describeDevice() {
        return Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE;
    }
}
