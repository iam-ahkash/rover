package com.rover.webcamtest;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Webcam Test: does this phone see a USB webcam, and can apps use it?
 *
 * Three questions, answered straight from Android (no browser in between):
 *   1. Does the phone's camera system support USB (external) cameras at all?  (system feature)
 *   2. Which cameras can apps open? A USB webcam is LENS_FACING_EXTERNAL.     (Camera2)
 *   3. What is plugged into the USB port, and how much power does it ask for? (USB host)
 * Plus a live picture from any camera, and a log of plug / unplug events.
 */
public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.rover.webcamtest.USB_PERMISSION";
    private static final int REQ_CAMERA = 1;
    private static final int BG = Color.rgb(20, 23, 28), CARD = Color.rgb(29, 34, 41), INK = Color.rgb(232, 236, 241),
            DIM = Color.rgb(154, 165, 180), OK = Color.rgb(60, 207, 122), WARN = Color.rgb(240, 180, 60), BAD = Color.rgb(240, 90, 90),
            ACC = Color.rgb(76, 141, 255);

    private CameraManager cams;
    private UsbManager usb;
    private TextView verdictView, featureView, camerasView, usbView, logView, liveView;
    private LinearLayout cameraButtons;
    private TextureView preview;
    private final StringBuilder log = new StringBuilder();
    private final Set<String> seenCameraIds = new LinkedHashSet<>();
    private HandlerThread camThread;
    private Handler camHandler;
    private CameraDevice openCam;
    private CameraCaptureSession session;
    private String pendingOpenId;
    private int frames;
    private long fpsT0;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ---------------------------------------------------------------- UI
    private TextView text(int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(size); t.setTextColor(color); t.setTextIsSelectable(true);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card(LinearLayout root, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL); c.setBackgroundColor(CARD); c.setPadding(dp(12), dp(10), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(10);
        TextView h = text(13, DIM, true); h.setText(title.toUpperCase(Locale.US)); h.setPadding(0, 0, 0, dp(6));
        c.addView(h); root.addView(c, lp);
        return c;
    }

    private Button button(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setBackgroundColor(color); b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        cams = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        camThread = new HandlerThread("camera"); camThread.start(); camHandler = new Handler(camThread.getLooper());

        ScrollView scroll = new ScrollView(this); scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(14), dp(14), dp(14), dp(30));
        scroll.addView(root);

        TextView title = text(22, INK, true); title.setText("Webcam Test"); root.addView(title);
        TextView sub = text(14, DIM, false);
        sub.setText("Plug the webcam into the phone through the OTG adapter. This page updates by itself when you plug or unplug it.");
        root.addView(sub);

        LinearLayout r = card(root, "Result");
        verdictView = text(16, INK, true); r.addView(verdictView);

        LinearLayout f = card(root, "1 · Phone support");
        featureView = text(14, INK, false); f.addView(featureView);

        LinearLayout c = card(root, "2 · Cameras apps can open");
        camerasView = text(14, INK, false); c.addView(camerasView);
        cameraButtons = new LinearLayout(this); cameraButtons.setOrientation(LinearLayout.VERTICAL); c.addView(cameraButtons);
        preview = new TextureView(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(240)); plp.topMargin = dp(8);
        preview.setVisibility(View.GONE); c.addView(preview, plp);
        liveView = text(13, DIM, false); c.addView(liveView);

        LinearLayout u = card(root, "3 · USB port");
        usbView = text(14, INK, false); u.addView(usbView);
        u.addView(button("Read USB names (asks permission)", Color.rgb(42, 48, 58), v -> askUsbPermission()));

        LinearLayout l = card(root, "Log");
        logView = text(12, DIM, false); logView.setTypeface(Typeface.MONOSPACE); l.addView(logView);
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER);
        row.addView(button("Refresh", Color.rgb(42, 48, 58), v -> refresh("refresh")), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button("Copy report", ACC, v -> copyReport()), new LinearLayout.LayoutParams(0, -2, 1));
        l.addView(row);

        setContentView(scroll);

        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbEvents, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbEvents, filter);
        cams.registerAvailabilityCallback(camEvents, ui);

        log("app started on " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(getIntent().getAction())) log("opened because a USB video device was plugged in");
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        refresh(null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) refresh("USB video device plugged in");
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_CAMERA) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            log("camera permission " + (ok ? "given" : "refused (the live picture will not work)"));
            if (ok && pendingOpenId != null) openCamera(pendingOpenId);
        }
    }

    @Override
    protected void onDestroy() {
        closeCamera();
        try { unregisterReceiver(usbEvents); } catch (Exception ignored) { }
        cams.unregisterAvailabilityCallback(camEvents);
        camThread.quitSafely();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- events
    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent i) {
            UsbDevice d = deviceFrom(i);
            String name = d == null ? "device" : shortName(d);
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) refresh("USB plugged in: " + name);
            else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction()))
                refresh("USB unplugged: " + name + "  (if this happens by itself: power or cable)");
            else if (ACTION_USB_PERMISSION.equals(i.getAction())) {
                boolean ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                refresh("USB permission for " + name + ": " + (ok ? "given" : "refused"));
            }
        }
    };

    private final CameraManager.AvailabilityCallback camEvents = new CameraManager.AvailabilityCallback() {
        @Override
        public void onCameraAvailable(String id) {
            if (seenCameraIds.add(id)) refresh("camera " + id + " appeared (" + facingName(id) + ")");
        }

        @Override
        public void onCameraUnavailable(String id) { }
    };

    @SuppressWarnings("deprecation")
    private static UsbDevice deviceFrom(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        return i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    // ---------------------------------------------------------------- checks
    private static final class Report {
        boolean externalFeature, usbHost;
        List<String> externalCams = new ArrayList<>();
        int cameraCount;
        int usbCount, usbVideo;
        int maxPowerMa = -1;
    }

    private Report last = new Report();

    private void refresh(String why) {
        if (why != null) log(why);
        Report rep = new Report();
        PackageManager pm = getPackageManager();
        rep.externalFeature = pm.hasSystemFeature("android.hardware.camera.external");
        rep.usbHost = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        featureView.setText(
                (rep.usbHost ? "✅" : "❌") + "  USB host (OTG) port\n" +
                (rep.externalFeature ? "✅" : "❌") + "  USB webcams supported by the camera system\n" +
                "    (android.hardware.camera.external)");

        // cameras
        StringBuilder sb = new StringBuilder();
        cameraButtons.removeAllViews();
        try {
            List<String> ids = new ArrayList<>(Arrays.asList(cams.getCameraIdList()));
            for (String id : seenCameraIds) if (!ids.contains(id)) ids.add(id);
            seenCameraIds.addAll(ids);
            rep.cameraCount = ids.size();
            for (String id : ids) {
                CameraCharacteristics ch;
                try { ch = cams.getCameraCharacteristics(id); } catch (Exception e) { sb.append("camera ").append(id).append(": gone\n"); continue; }
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                boolean ext = facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL;
                if (ext) rep.externalCams.add(id);
                StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                String sizes = "";
                if (map != null) {
                    Size[] s = map.getOutputSizes(SurfaceTexture.class);
                    if (s != null && s.length > 0) {
                        List<Size> l = new ArrayList<>(Arrays.asList(s));
                        Collections.sort(l, (a, b) -> b.getWidth() * b.getHeight() - a.getWidth() * a.getHeight());
                        sizes = "  largest " + l.get(0).getWidth() + "×" + l.get(0).getHeight();
                    }
                }
                sb.append(ext ? "🟢 " : "• ").append("camera ").append(id).append(": ").append(facingName(facing))
                  .append(ext ? "  ← USB WEBCAM" : "").append(sizes).append('\n');
                final String cid = id;
                Button b = button((ext ? "Open USB webcam (camera " : "Open camera ") + id + ")", ext ? OK : Color.rgb(42, 48, 58), v -> openCamera(cid));
                if (ext) b.setTextColor(Color.rgb(0, 40, 10));
                cameraButtons.addView(b);
            }
        } catch (CameraAccessException e) {
            sb.append("could not list cameras: ").append(e.getMessage());
        }
        camerasView.setText(sb.length() == 0 ? "no cameras" : sb.toString().trim());

        // USB devices
        StringBuilder ub = new StringBuilder();
        for (UsbDevice d : usb.getDeviceList().values()) {
            rep.usbCount++;
            Set<Integer> classes = new LinkedHashSet<>();
            for (int k = 0; k < d.getInterfaceCount(); k++) { UsbInterface in = d.getInterface(k); classes.add(in.getInterfaceClass()); }
            boolean video = classes.contains(14);
            if (video) rep.usbVideo++;
            int power = -1;
            for (int k = 0; k < d.getConfigurationCount(); k++) { UsbConfiguration cfg = d.getConfiguration(k); power = Math.max(power, cfg.getMaxPower()); }
            if (video) rep.maxPowerMa = power;
            List<String> kinds = new ArrayList<>();
            for (int cl : classes) kinds.add(className(cl));
            ub.append(video ? "🟢 " : "• ").append(shortName(d)).append('\n')
              .append("    id ").append(String.format(Locale.US, "%04x:%04x", d.getVendorId(), d.getProductId()))
              .append(" · ").append(String.join(", ", kinds))
              .append(power >= 0 ? " · asks for " + power + " mA" : "").append('\n');
        }
        usbView.setText(ub.length() == 0 ? "Nothing on the USB port." : ub.toString().trim());

        last = rep;
        verdict(rep);
    }

    private void verdict(Report r) {
        int color; String msg;
        if (!r.externalCams.isEmpty()) {
            color = OK;
            msg = "WORKS: the USB webcam is camera " + r.externalCams.get(0) + ". Apps (Chrome, the Rover app) can use it. Tap “Open USB webcam” to see the picture.";
        } else if (r.usbVideo > 0 && !r.externalFeature) {
            color = BAD;
            msg = "The phone sees the webcam on USB (power and cable are fine), but this phone's camera system does not support USB webcams, "
                + "so Chrome and the Rover app cannot use it. The Rover app needs its own USB webcam driver on this phone.";
        } else if (r.usbVideo > 0) {
            color = WARN;
            msg = "The webcam is on USB and the phone supports USB webcams, but no USB camera appeared yet. Unplug it, wait 5 s, plug it back in; "
                + "if it still doesn't appear, the webcam's format may not be supported.";
        } else if (r.usbCount > 0) {
            color = WARN;
            msg = "Something is on the USB port, but it is not a video device. Check that it is the webcam, and try another OTG adapter.";
        } else if (!r.usbHost) {
            color = BAD;
            msg = "This phone reports no USB host (OTG) support.";
        } else {
            color = BAD;
            msg = "Nothing on the USB port. Check the OTG adapter and the cable, turn on the OTG switch in Settings if your phone has one, "
                + "and see whether the webcam's light turns on. This points to a power or connection problem.";
        }
        if (r.maxPowerMa > 500) msg += "\n\nThe webcam asks for " + r.maxPowerMa + " mA, more than many phones give: try a powered OTG hub.";
        verdictView.setText(msg); verdictView.setTextColor(color);
    }

    private void askUsbPermission() {
        if (usb.getDeviceList().isEmpty()) { log("nothing on the USB port"); return; }
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, i, flags);
        for (UsbDevice d : usb.getDeviceList().values()) if (!usb.hasPermission(d)) usb.requestPermission(d, pi);
        refresh(null);
    }

    // ---------------------------------------------------------------- live picture
    private void openCamera(String id) {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingOpenId = id; requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA); return;
        }
        closeCamera();
        preview.setVisibility(View.VISIBLE);
        if (preview.isAvailable()) startCamera(id);
        else preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { startCamera(id); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture s) { frames++; }
        });
    }

    private void startCamera(String id) {
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { }
            public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture s) { frames++; }
        });
        try {
            Size size = new Size(640, 480);
            StreamConfigurationMap map = cams.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size best = null;
                for (Size s : map.getOutputSizes(SurfaceTexture.class))
                    if (s.getWidth() <= 1280 && (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight())) best = s;
                if (best != null) size = best;
            }
            final Size use = size;
            preview.getSurfaceTexture().setDefaultBufferSize(use.getWidth(), use.getHeight());
            cams.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice cam) {
                    openCam = cam;
                    try {
                        Surface surface = new Surface(preview.getSurfaceTexture());
                        CaptureRequest.Builder req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        req.addTarget(surface);
                        cam.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                            @Override
                            public void onConfigured(CameraCaptureSession s) {
                                session = s;
                                try { s.setRepeatingRequest(req.build(), null, camHandler); } catch (Exception e) { ui.post(() -> log("preview failed: " + e)); return; }
                                ui.post(() -> { log("camera " + id + " open, " + use.getWidth() + "×" + use.getHeight()); startFpsMeter(id, use); });
                            }

                            @Override
                            public void onConfigureFailed(CameraCaptureSession s) { ui.post(() -> log("camera " + id + ": could not start the picture")); }
                        }, camHandler);
                    } catch (Exception e) { ui.post(() -> log("camera " + id + " error: " + e.getMessage())); }
                }

                @Override
                public void onDisconnected(CameraDevice cam) { cam.close(); ui.post(() -> log("camera " + id + " disconnected (unplugged or lost power?)")); }

                @Override
                public void onError(CameraDevice cam, int error) { cam.close(); ui.post(() -> log("camera " + id + " error code " + error)); }
            }, camHandler);
        } catch (Exception e) {
            log("could not open camera " + id + ": " + e.getMessage());
        }
    }

    private void startFpsMeter(String id, Size size) {
        frames = 0; fpsT0 = System.currentTimeMillis();
        ui.removeCallbacksAndMessages("fps");
        Runnable tick = new Runnable() {
            public void run() {
                if (openCam == null) return;
                long now = System.currentTimeMillis();
                double fps = frames * 1000.0 / Math.max(1, now - fpsT0); frames = 0; fpsT0 = now;
                liveView.setText(String.format(Locale.US, "camera %s · %d×%d · %.1f fps%s", id, size.getWidth(), size.getHeight(), fps,
                        fps < 0.5 ? " · NO FRAMES (black or frozen)" : ""));
                ui.postAtTime(this, "fps", android.os.SystemClock.uptimeMillis() + 1000);
            }
        };
        ui.postAtTime(tick, "fps", android.os.SystemClock.uptimeMillis() + 1000);
    }

    private void closeCamera() {
        ui.removeCallbacksAndMessages("fps");
        if (session != null) { try { session.close(); } catch (Exception ignored) { } session = null; }
        if (openCam != null) { openCam.close(); openCam = null; }
        liveView.setText("");
    }

    // ---------------------------------------------------------------- helpers
    private String facingName(String id) {
        try { return facingName(cams.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)); }
        catch (Exception e) { return "?"; }
    }

    private static String facingName(Integer f) {
        if (f == null) return "unknown";
        switch (f) {
            case CameraCharacteristics.LENS_FACING_FRONT: return "front";
            case CameraCharacteristics.LENS_FACING_BACK: return "back (phone lens)";
            case CameraCharacteristics.LENS_FACING_EXTERNAL: return "EXTERNAL";
            default: return "facing " + f;
        }
    }

    private String shortName(UsbDevice d) {
        String n = null;
        try { if (usb.hasPermission(d)) n = ((d.getManufacturerName() == null ? "" : d.getManufacturerName() + " ") + (d.getProductName() == null ? "" : d.getProductName())).trim(); }
        catch (SecurityException ignored) { }
        if (n == null || n.isEmpty()) n = "USB device " + String.format(Locale.US, "%04x:%04x", d.getVendorId(), d.getProductId());
        return n;
    }

    private static String className(int c) {
        switch (c) {
            case 14: return "VIDEO (webcam)";
            case 1: return "audio (microphone)";
            case 3: return "input";
            case 8: return "storage";
            case 9: return "hub";
            case 255: return "vendor-specific";
            default: return "class " + c;
        }
    }

    private void log(String s) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        log.insert(0, t + "  " + s + "\n");
        if (logView != null) logView.setText(log);
    }

    private void copyReport() {
        String rep = "Webcam Test · " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + "\n\n"
                + "RESULT: " + verdictView.getText() + "\n\nSUPPORT:\n" + featureView.getText() + "\n\nCAMERAS:\n" + camerasView.getText()
                + "\n\nUSB:\n" + usbView.getText() + "\n\nLOG:\n" + log;
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("webcam test", rep));
        log("report copied: paste it to Claude");
    }
}
