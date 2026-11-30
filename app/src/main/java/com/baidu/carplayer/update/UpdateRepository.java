package com.baidu.carplayer.update;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import com.baidu.carplayer.BuildConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

/** 从固定发布目录读取版本清单，验证完整性及 APK 身份后才交给安装器。 */
final class UpdateRepository {
    private final HttpUrl base = parseBase(BuildConfig.UPDATE_BASE_URL);

    static HttpUrl parseBase(String value) {
        HttpUrl url = HttpUrl.parse(value);
        if (url == null || !url.isHttps() || !url.username().isEmpty() || !url.password().isEmpty()
                || url.query() != null || url.fragment() != null) return null;
        return url.encodedPath().endsWith("/") ? url : url.newBuilder().addPathSegment("").build();
    }

    boolean isConfigured() {
        return base != null;
    }
    private static final int MAX_MANIFEST = 64 * 1024;
    private static final long MAX_APK = 128L * 1024 * 1024;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(5, TimeUnit.MINUTES)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private volatile boolean cancelled;
    private volatile Call activeCall;

    static final class Release {
        final long versionCode;
        final String versionName;
        final String apk;
        final String sha256;
        final String notes;

        Release(JSONObject json) throws JSONException {
            Object code = json.get("versionCode");
            apk = json.getString("apk");
            sha256 = json.getString("sha256");
            versionName = json.getString("versionName").trim();
            notes = json.optString("notes", "");
            if (!(code instanceof Integer || code instanceof Long)
                    || ((Number) code).longValue() <= 0 || versionName.isEmpty()
                    || !apk.matches("[A-Za-z0-9][A-Za-z0-9._-]*\\.apk")
                    || !sha256.matches("[0-9a-fA-F]{64}")) {
                throw new JSONException("版本清单字段无效");
            }
            versionCode = ((Number) code).longValue();
        }
    }

    Release check() throws IOException, JSONException {
        Request request = new Request.Builder().url(base.newBuilder().addPathSegment("version.json").build())
                .header("Cache-Control", "no-cache").build();
        try (Response response = execute(request)) {
            BufferedSource source = body(response).source();
            if (source.request(MAX_MANIFEST + 1L)) throw new IOException("版本清单过大");
            return new Release(new JSONObject(source.readString(StandardCharsets.UTF_8)));
        }
    }

    interface DownloadListener {
        void onProgress(long downloaded, long expected);
        void onVerifying();
    }

    File download(Context context, Release release, DownloadListener listener)
            throws IOException, PackageManager.NameNotFoundException {
        File dir = new File(context.getCacheDir(), "app-updates");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建更新缓存");
        File apk = File.createTempFile("update-", ".apk", dir);
        boolean verified = false;
        try {
            Request request = new Request.Builder().url(base.newBuilder().addPathSegment(release.apk).build()).build();
            try (Response response = execute(request)) {
                ResponseBody body = body(response);
                long expected = body.contentLength();
                if (expected > MAX_APK) throw new IOException("安装包过大");
                MessageDigest digest = sha256();
                long total = 0;
                long lastReport = System.nanoTime();
                listener.onProgress(0, expected);
                try (InputStream in = body.byteStream(); FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] bytes = new byte[32 * 1024];
                    int count;
                    while ((count = in.read(bytes)) != -1) {
                        total += count;
                        if (total > MAX_APK) throw new IOException("安装包过大");
                        digest.update(bytes, 0, count);
                        out.write(bytes, 0, count);
                        long now = System.nanoTime();
                        if (now - lastReport >= TimeUnit.MILLISECONDS.toNanos(250)) {
                            listener.onProgress(total, expected);
                            lastReport = now;
                        }
                    }
                }
                listener.onProgress(total, expected);
                listener.onVerifying();
                if ((expected >= 0 && total != expected)
                        || !release.sha256.equalsIgnoreCase(okio.ByteString.of(digest.digest()).hex())) {
                    throw new IOException("安装包完整性校验失败");
                }
            }
            ensureActive();
            verifyPackage(context, apk, release);
            ensureActive();
            verified = true;
            return apk;
        } finally {
            if (!verified) apk.delete();
        }
    }

    private static void verifyPackage(Context context, File apk, Release release)
            throws IOException, PackageManager.NameNotFoundException {
        PackageManager packages = context.getPackageManager();
        int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo current = packages.getPackageInfo(context.getPackageName(), flags);
        // Android 9 的归档解析器只用旧标志决定是否收集证书。
        int archiveFlags = Build.VERSION.SDK_INT == 28 ? flags | PackageManager.GET_SIGNATURES : flags;
        PackageInfo candidate = packages.getPackageArchiveInfo(apk.getAbsolutePath(), archiveFlags);
        if (candidate == null || !current.packageName.equals(candidate.packageName)
                || candidate.getLongVersionCode() != release.versionCode
                || !release.versionName.equals(candidate.versionName)
                || candidate.getLongVersionCode() <= current.getLongVersionCode()
                || current.signingInfo == null || candidate.signingInfo == null
                || !sameSigners(current.signingInfo.getApkContentsSigners(), candidate.signingInfo.getApkContentsSigners())) {
            throw new IOException("安装包与当前应用或发布版本不匹配");
        }
    }

    private static boolean sameSigners(Signature[] current, Signature[] candidate) {
        return current != null && current.length > 0 && candidate != null
                && new HashSet<>(Arrays.asList(current)).equals(new HashSet<>(Arrays.asList(candidate)));
    }

    private static ResponseBody body(Response response) throws IOException {
        ResponseBody body = response.body();
        if (response.code() != 200 || body == null) throw new IOException("服务器返回 HTTP " + response.code());
        return body;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private Response execute(Request request) throws IOException {
        Call call = http.newCall(request);
        activeCall = call;
        ensureActive();
        return call.execute();
    }

    private void ensureActive() throws InterruptedIOException {
        if (cancelled) throw new InterruptedIOException("更新已取消");
    }

    boolean isCancelled() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
        Call call = activeCall;
        if (call != null) call.cancel();
    }
}
