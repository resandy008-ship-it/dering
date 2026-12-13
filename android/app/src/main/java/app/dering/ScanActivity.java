package app.dering;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Scans the pairing QR on the laptop's /pair page with the phone's camera, inside the app: no camera app,
 * Lens or browser in between. Decoding is ZXing's (bundled in the APK, runs on the phone). Returns the text.
 */
@SuppressWarnings("deprecation")  // android.hardware.Camera: the simplest way to get preview frames, still works
public class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final QRCodeReader reader = new QRCodeReader();
    private Camera cam;
    private SurfaceHolder holder;
    private int w, hgt;
    private volatile boolean busy, done;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Api.prefs(this);  // loads the language picked in Pengaturan
        FrameLayout root = new FrameLayout(this);
        SurfaceView view = new SurfaceView(this);
        root.addView(view);
        TextView hint = new TextView(this);
        hint.setText(Ui.t("Arahkan ke QR di halaman \"Sambungkan HP\" di laptop", "Point at the QR on the laptop's \"Sambungkan HP\" page"));
        hint.setTextColor(Color.WHITE);
        hint.setBackgroundColor(0x99000000);
        hint.setTextSize(18);
        hint.setPadding(32, 32, 32, 32);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(root);
        view.getHolder().addCallback(this);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) open();
        else { setResult(RESULT_CANCELED); finish(); }
    }

    @Override public void surfaceCreated(SurfaceHolder sh) { holder = sh; open(); }
    @Override public void surfaceChanged(SurfaceHolder sh, int f, int a, int c) {}
    @Override public void surfaceDestroyed(SurfaceHolder sh) { holder = null; release(); }

    private void open() {
        if (cam != null || holder == null || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            cam = Camera.open();
            Camera.Parameters p = cam.getParameters();
            List<String> focus = p.getSupportedFocusModes();
            if (focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if (focus.contains(Camera.Parameters.FOCUS_MODE_AUTO)) p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            cam.setParameters(p);
            Camera.Size s = cam.getParameters().getPreviewSize();
            w = s.width;
            hgt = s.height;
            cam.setDisplayOrientation(90);
            cam.setPreviewDisplay(holder);
            cam.setPreviewCallback(this);
            cam.startPreview();
        } catch (Exception e) {
            release();
            setResult(RESULT_CANCELED, new Intent().putExtra("error", Ui.t("Kamera tidak bisa dibuka: ", "Couldn't open the camera: ") + e.getMessage()));
            finish();
        }
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera c) {
        if (busy || done) return;
        busy = true;
        decoder.execute(() -> {
            try {  // a QR reads the same at any rotation, so the raw (landscape) frame is fine
                String text = reader.decode(new BinaryBitmap(new HybridBinarizer(
                        new PlanarYUVLuminanceSource(data, w, hgt, 0, 0, w, hgt, false)))).getText();
                if (!done) {
                    done = true;
                    runOnUiThread(() -> { setResult(RESULT_OK, new Intent().putExtra("text", text)); finish(); });
                }
            } catch (Exception ignored) {  // no QR in this frame
            } finally {
                reader.reset();
                busy = false;
            }
        });
    }

    private void release() {
        if (cam != null) {
            cam.setPreviewCallback(null);
            cam.stopPreview();
            cam.release();
            cam = null;
        }
    }

    @Override
    protected void onPause() {
        release();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        open();
    }

    @Override
    protected void onDestroy() {
        decoder.shutdownNow();
        super.onDestroy();
    }
}
