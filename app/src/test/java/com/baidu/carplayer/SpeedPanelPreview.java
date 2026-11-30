package com.baidu.carplayer;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

/** LCD_PREVIEW=1 时，用播放页实际布局渲染车速预览。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SpeedPanelPreview {
    @Test public void render() throws Exception {
        if (System.getenv("LCD_PREVIEW") == null) return;
        File output = new File("/tmp/speed");
        output.mkdirs();
        save(output, 48);
        save(output, 158);
    }

    private void save(File output, int kmh) throws Exception {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), PlayerActivity.class);
        intent.putExtra(PlayerActivity.EXTRA_PLAYLIST_ID, "1");
        intent.putExtra(PlayerActivity.EXTRA_RESUME_PLAYBACK, true);
        PlayerActivity activity = Robolectric.buildActivity(PlayerActivity.class, intent).create().get();
        activity.applySpeed(kmh, true);
        View header = activity.findViewById(R.id.header_layout);
        int width = 1280;
        int height = header.getLayoutParams().height;
        header.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        header.layout(0, 0, width, height);

        int cropWidth = 260;
        Bitmap bitmap = Bitmap.createBitmap(cropWidth, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.translate(cropWidth - width, 0);
        header.draw(canvas);
        try (FileOutputStream stream = new FileOutputStream(new File(output, "speed-" + kmh + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
        }
    }
}
