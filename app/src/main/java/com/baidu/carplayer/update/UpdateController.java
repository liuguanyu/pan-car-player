package com.baidu.carplayer.update;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.baidu.carplayer.R;
import com.baidu.carplayer.concurrent.AppExecutors;
import com.baidu.carplayer.ui.DialogStripes;

import java.io.File;
import java.util.Locale;

/** 首页设置与系统安装授权的交互。 */
public final class UpdateController {
    private final AppCompatActivity activity;
    private final ActivityResultLauncher<Intent> installPermission;
    private UpdateRepository activeUpdate;
    private boolean resumed;
    private boolean waitingForPermission;
    private AlertDialog progress;
    private File pendingApk;

    public UpdateController(AppCompatActivity activity) {
        this.activity = activity;
        installPermission = activity.registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    waitingForPermission = false;
                    if (!activity.getPackageManager().canRequestPackageInstalls()) {
                        discardPending();
                        toast("未允许安装更新，下次可重新检查");
                    }
                    installWhenReady();
                });
    }

    public void showSettings() {
        DialogStripes.show(new AlertDialog.Builder(activity, R.style.Theme_CarPlayer_Dialog)
                .setTitle("设置")
                .setItems(new String[]{"检查更新"}, (dialog, index) -> check()));
    }

    private void check() {
        if (activeUpdate != null || pendingApk != null) return;
        UpdateRepository repository = new UpdateRepository();
        if (!repository.isConfigured()) {
            toast("此安装包未配置更新地址");
            return;
        }
        activeUpdate = repository;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, R.style.Theme_CarPlayer_Dialog);
        View content = LayoutInflater.from(builder.getContext()).inflate(R.layout.dialog_update_progress, null);
        ProgressBar bar = content.findViewById(R.id.update_download_bar);
        TextView details = content.findViewById(R.id.update_download_details);
        progress = builder.setMessage("正在检查更新…").setView(content)
                .setNegativeButton("取消", (dialog, which) -> cancelUpdate())
                .setOnCancelListener(dialog -> cancelUpdate()).create();
        progress.show();
        progress.setCanceledOnTouchOutside(false);
        AppExecutors.getInstance().networkIO().execute(() -> {
            File apk = null;
            String message = null;
            try {
                UpdateRepository.Release release = repository.check();
                long installed = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0)
                        .getLongVersionCode();
                if (release.versionCode <= installed) {
                    message = "当前已是最新版本";
                } else {
                    activity.runOnUiThread(() -> {
                        if (activeUpdate == repository) progress.setMessage("正在下载 " + release.versionName + "…"
                                + (release.notes.isEmpty() ? "" : "\n\n" + release.notes));
                    });
                    apk = repository.download(activity, release, new UpdateRepository.DownloadListener() {
                        @Override public void onProgress(long downloaded, long expected) {
                            activity.runOnUiThread(() -> {
                                if (activeUpdate == repository) renderDownload(bar, details, downloaded, expected);
                            });
                        }

                        @Override public void onVerifying() {
                            activity.runOnUiThread(() -> {
                                if (activeUpdate != repository) return;
                                progress.setMessage("正在校验安装包…");
                                bar.setIndeterminate(true);
                            });
                        }
                    });
                }
            } catch (Exception e) {
                if (!repository.isCancelled()) Log.w("AppUpdate", "Update check or download failed", e);
                message = e instanceof org.json.JSONException ? "版本说明格式无效" : "检查或下载更新失败，请稍后重试";
            }
            File result = apk;
            String status = message;
            activity.runOnUiThread(() -> complete(repository, result, status));
        });
    }

    private static void renderDownload(ProgressBar bar, TextView details, long downloaded, long expected) {
        double downloadedMiB = downloaded / 1048576.0;
        details.setVisibility(View.VISIBLE);
        bar.setIndeterminate(expected <= 0);
        if (expected > 0) {
            int percent = (int) Math.min(100, 100L * downloaded / expected);
            bar.setProgress(percent);
            details.setText(String.format(Locale.getDefault(), "%d%% · %.1f / %.1f MB",
                    percent, downloadedMiB, expected / 1048576.0));
        } else {
            details.setText(String.format(Locale.getDefault(), "已下载 %.1f MB", downloadedMiB));
        }
    }

    private void complete(UpdateRepository repository, File apk, String message) {
        if (activeUpdate != repository) {
            if (apk != null) apk.delete();
            return;
        }
        activeUpdate = null;
        dismissProgress();
        if (activity.isFinishing() || activity.isDestroyed()) {
            if (apk != null) apk.delete();
            return;
        }
        if (message != null) toast(message);
        pendingApk = apk;
        installWhenReady();
    }

    public void setResumed(boolean resumed) {
        this.resumed = resumed;
        if (resumed) installWhenReady();
    }

    private void installWhenReady() {
        if (!resumed || waitingForPermission || pendingApk == null) return;
        try {
            PackageManager packages = activity.getPackageManager();
            if (!packages.canRequestPackageInstalls()) {
                waitingForPermission = true;
                toast("请允许此应用安装更新，授权后返回");
                installPermission.launch(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", activity.getPackageName(), null)));
                return;
            }
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates", pendingApk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
            pendingApk = null;
        } catch (RuntimeException e) {
            waitingForPermission = false;
            discardPending();
            Log.w("AppUpdate", "Cannot open package installer", e);
            toast("无法打开系统安装界面");
        }
    }

    public void close() {
        cancelUpdate();
        discardPending();
    }

    private void cancelUpdate() {
        UpdateRepository repository = activeUpdate;
        activeUpdate = null;
        if (repository != null) repository.cancel();
        dismissProgress();
    }

    private void dismissProgress() {
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
    }

    private void discardPending() {
        if (pendingApk != null) {
            pendingApk.delete();
            pendingApk = null;
        }
    }

    private void toast(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }
}
