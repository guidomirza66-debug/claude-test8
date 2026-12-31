package com.freecam.pad;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.*;
import android.os.*;
import android.view.*;
import java.util.*;

public class Main extends Activity implements SensorEventListener {
  static final int[] DESC = {
    // keyboard, report 1
    0x05,1, 0x09,6, 0xA1,1, 0x85,1, 0x05,7, 0x19,0xE0, 0x29,0xE7, 0x15,0, 0x25,1,
    0x75,1, 0x95,8, 0x81,2, 0x95,1, 0x75,8, 0x81,1, 0x95,6, 0x75,8, 0x15,0,
    0x25,0x65, 0x19,0, 0x29,0x65, 0x81,0, 0xC0,
    // mouse, report 2
    0x05,1, 0x09,2, 0xA1,1, 0x85,2, 0x09,1, 0xA1,0, 0x05,9, 0x19,1, 0x29,3,
    0x15,0, 0x25,1, 0x95,3, 0x75,1, 0x81,2, 0x95,1, 0x75,5, 0x81,1, 0x05,1,
    0x09,0x30, 0x09,0x31, 0x09,0x38, 0x15,0x81, 0x25,0x7F, 0x75,8, 0x95,3,
    0x81,6, 0xC0, 0xC0 };
  static final String[] NAMES = {"CONNECT","FREECAM","SHIFT","SHAKE","MIRING","CRASH",
    "NAIK","TURUN","ZOOM +","ZOOM -","SENS","SMOOTH",
    "KLIK KIRI","KLIK KANAN","KURSOR","JEDA",
    "MOBIL","KIRI","KANAN","REM","GAS","REM TANGAN",
    "MODE","GIGI -","GIGI +","LAMPU","SPASI"};
  // x, y as fraction of screen
  static final float[][] POS = {{.08f,.09f},{.22f,.09f},{.36f,.09f},{.50f,.09f},{.64f,.09f},
    {.78f,.09f},{.34f,.62f},{.34f,.84f},{.93f,.62f},{.93f,.84f},{.08f,.29f},{.22f,.29f},
    {.535f,.88f},{.745f,.88f},{.35f,.29f},{.93f,.09f},
    {.93f,.29f},{.08f,.78f},{.24f,.78f},{.93f,.52f},{.93f,.80f},{.36f,.78f},
    {.22f,.09f},{.36f,.09f},{.50f,.09f},{.64f,.09f},{.35f,.455f}};

  BluetoothAdapter bt; BluetoothHidDevice hid; BluetoothDevice host;
  Pad view; SensorManager sm; final Handler loop = new Handler();
  String status = "Tap CONNECT";
  boolean car, cursor, shift, shake, tilt, crash, haveAngle, alive;
  int sens = 2, smooth = 0, gap = 16, stickId = -1, lookId = -1, wheel, frame;
  float sx, sy, lx, ly, gx, gy, restX, restY, shX, shY, yaw, pitch;
  long freecamUntil, nextTick, rightUntil;
  final Map<Integer,Integer> held = new HashMap<>();
  byte[] lastKeys = new byte[8]; int lastButtons;

  public void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        | WindowManager.LayoutParams.FLAG_FULLSCREEN);
    setContentView(view = new Pad(this));
    sm = (SensorManager) getSystemService(SENSOR_SERVICE);
    if (Build.VERSION.SDK_INT >= 31)
      requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT,
          Manifest.permission.BLUETOOTH_ADVERTISE}, 1);
    else start();
  }

  public void onRequestPermissionsResult(int c, String[] p, int[] r) {
    if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) start();
    else status = "Izinkan 'Perangkat di sekitar'";
  }

  void start() {
    bt = BluetoothAdapter.getDefaultAdapter();
    if (bt == null || !bt.isEnabled()) { status = "Nyalakan Bluetooth, buka ulang app"; return; }
    bt.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
      public void onServiceConnected(int p, BluetoothProfile proxy) {
        hid = (BluetoothHidDevice) proxy; register();
      }
      public void onServiceDisconnected(int p) { hid = null; }
    }, BluetoothProfile.HID_DEVICE);
  }

  void register() {
    byte[] d = new byte[DESC.length];
    for (int i = 0; i < d.length; i++) d[i] = (byte) DESC[i];
    hid.registerApp(new BluetoothHidDeviceAppSdpSettings("Freecam Pad", "Controller", "me",
        BluetoothHidDevice.SUBCLASS1_COMBO, d), null,
        new BluetoothHidDeviceAppQosSettings(BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
            800, 9, 0, 11250, 11250), getMainExecutor(),
        new BluetoothHidDevice.Callback() {
          public void onConnectionStateChanged(BluetoothDevice dev, int s) {
            host = s == BluetoothProfile.STATE_CONNECTED ? dev : null;
            status = host != null ? "Tersambung" : "Belum tersambung";
            Arrays.fill(lastKeys, (byte) -1); lastButtons = -1;
            view.invalidate();
          }
        });
  }

  void connectMenu() {
    if (hid == null) { status = "HP belum siap / tidak mendukung HID"; return; }
    final List<BluetoothDevice> list = new ArrayList<>(bt.getBondedDevices());
    String[] names = new String[list.size() + 1];
    names[0] = "Pairing baru (cari dari tablet)";
    for (int i = 0; i < list.size(); i++) names[i + 1] = list.get(i).getName();
    new AlertDialog.Builder(this).setItems(names, (dlg, i) -> {
      if (i == 0) startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE));
      else hid.connect(list.get(i - 1));
    }).show();
  }

  protected void onResume() {
    super.onResume();
    Sensor s = sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
    if (s != null) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME);
    if (hid != null) register();
    alive = true; nextTick = SystemClock.uptimeMillis(); loop.post(tick);
  }

  protected void onPause() {
    super.onPause();
    alive = false; loop.removeCallbacks(tick); sm.unregisterListener(this);
    held.clear(); stickId = lookId = -1; sx = sy = gx = gy = 0;
    shake = tilt = shift = cursor = false; freecamUntil = 0;
    send(new byte[8], 0, 0, 0, 0);
  }

  public void onSensorChanged(SensorEvent e) {
    float[] r = new float[9];
    SensorManager.getRotationMatrixFromVector(r, e.values);
    // direction of the back camera: hold the phone upright like filming
    float ny = (float) Math.atan2(-r[2], -r[5]);
    float np = (float) Math.asin(Math.max(-1, Math.min(1, -r[8])));
    if (!haveAngle) { yaw = ny; pitch = np; haveAngle = true; return; }
    float dy = (float) Math.IEEEremainder(ny - yaw, 2 * Math.PI) * .35f;
    float dp = (np - pitch) * .35f;
    yaw += dy; pitch += dp;
    if (tilt && !cursor) { gx += dy * 250 * sens; gy -= dp * 250 * sens; }
  }
  public void onAccuracyChanged(Sensor s, int a) {}

  final Runnable tick = new Runnable() {
    public void run() {
      if (!alive) return;
      frame++;
      byte[] k = new byte[8]; int n = 2;
      if (sy < -.35f) k[n++] = 0x1A;                 // W
      if (sy > .35f) k[n++] = 0x16;                  // S
      if (sx < -.35f) k[n++] = 0x04;                 // A
      if (sx > .35f) k[n++] = 0x07;                  // D
      if (held.containsValue(6) && n < 8) k[n++] = 0x08;   // E
      if (held.containsValue(7) && n < 8) k[n++] = 0x14;   // Q
      if (held.containsValue(17)) k[n++] = 0x04;   // steer left (A)
      if (held.containsValue(18)) k[n++] = 0x07;   // steer right (D)
      if (held.containsValue(19)) k[n++] = 0x16;   // brake / reverse (S)
      if (held.containsValue(20)) k[n++] = 0x1A;   // gas (W)
      if (held.containsValue(21)) k[n++] = 0x13;   // P: parking / hand brake
      if (held.containsValue(22) && n < 8) k[n++] = 0x10;   // M: transmission mode
      if (held.containsValue(23) && n < 8) k[n++] = 0x14;   // Q: gear down
      if (held.containsValue(24) && n < 8) k[n++] = 0x08;   // E: gear up
      if (held.containsValue(25) && n < 8) k[n++] = 0x0F;   // L: headlights
      if (held.containsValue(26) && n < 8) k[n++] = 0x2C;   // space
      if (shift) k[0] = 2;
      if (System.currentTimeMillis() < freecamUntil) {
        k = new byte[8]; k[0] = 2; k[2] = 0x0F;      // Shift + L
      }
      float nx = 0, ny = 0;
      if (shake && !cursor) {
        double t = frame * .14;
        float amp = (sx != 0 || sy != 0) ? 6 : 2;
        nx = (float) Math.sin(t / 2) * amp; ny = (float) Math.sin(t) * amp;
      }
      gx += nx - shX; gy += ny - shY; shX = nx; shY = ny;
      float part = 1f / (1 + smooth * 1.5f);
      int dx = step(gx, part);
      int dy = step(gy, part);
      gx -= dx; gy -= dy;
      int w = 0;
      if (frame % 3 == 0) {
        if (held.containsValue(8)) w = 1;
        if (held.containsValue(9)) w = -1;
        if (wheel != 0) { w = Integer.signum(wheel); wheel -= w; }
      }
      long now = SystemClock.uptimeMillis();
      boolean left = held.containsValue(12);
      if (!cursor && !left && (lookId >= 0 || tilt || shake || dx != 0 || dy != 0))
        rightUntil = now + 250;
      if (cursor || left) rightUntil = 0;
      int buttons = (left ? 1 : 0) | (held.containsValue(13) || now < rightUntil ? 2 : 0);
      send(k, buttons, dx, dy, w);
      nextTick = Math.max(nextTick + gap, now + 1);   // steady pace, no pile-up
      loop.postAtTime(this, nextTick);
    }
  };

  // whole pixels to send now; the rest stays for the next tick
  static int step(float left, float part) {
    int v = (int) (left * part);
    if (v == 0 && Math.abs(left) >= 1) v = left > 0 ? 1 : -1;
    return Math.max(-127, Math.min(127, v));
  }

  void send(byte[] k, int buttons, int dx, int dy, int w) {
    if (hid == null || host == null) return;
    if (!Arrays.equals(k, lastKeys) && hid.sendReport(host, 1, k)) lastKeys = k;
    if (buttons != lastButtons || dx != 0 || dy != 0 || w != 0) {
      if (hid.sendReport(host, 2, new byte[]{(byte) buttons, (byte) dx, (byte) dy, (byte) w}))
        lastButtons = buttons;
    }
  }

  void press(int i) {
    if (i == 0) connectMenu();
    if (i == 16) {
      car = !car; stickId = -1; sx = sy = gx = gy = 0;
      shift = shake = tilt = false;
    }
    if (i == 1) freecamUntil = System.currentTimeMillis() + 150;
    if (i == 2) shift = !shift;
    if (i == 3) shake = !shake;
    if (i == 4) tilt = !tilt;
    if (i == 5) { crash = !crash; wheel += crash ? 8 : -8; }
    if (i == 10) sens = sens % 5 + 1;
    if (i == 11) smooth = (smooth + 1) % 5;
    if (i == 15) gap = gap == 8 ? 11 : gap == 11 ? 16 : gap == 16 ? 24 : 8;
    if (i == 14) { cursor = !cursor; gx = gy = 0; }
  }

  // buttons shown in the current mode
  boolean visible(int i) {
    if (i == 0 || i == 16) return true;
    if (car) return i > 16 || i >= 12 && i <= 15 || i == 10 || i == 11;
    return i < 16 || i == 26;   // SPASI: jump
  }
  static boolean tall(int i) { return i > 16 && i < 22; }

  class Pad extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    Pad(Context c) { super(c); p.setTextAlign(Paint.Align.CENTER); }
    float radius() { return getHeight() * .22f; }
    float cx() { return getWidth() * .15f; }
    float cy() { return getHeight() * .72f; }

    protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight();
      c.drawColor(Color.BLACK);
      p.setColor(0xFF1C1C1C);
      c.drawRoundRect(w * .43f, h * .2f, w * .85f, h * .96f, 30, 30, p);
      if (!car) {
        p.setColor(0xFF333333); c.drawCircle(cx(), cy(), radius(), p);
        p.setColor(Color.LTGRAY);
        c.drawCircle(cx() + sx * radius(), cy() + sy * radius(), radius() * .35f, p);
      }
      p.setTextSize(h * .038f);
      for (int i = 0; i < NAMES.length; i++) {
        if (!visible(i)) continue;
        float x = POS[i][0] * w, y = POS[i][1] * h;
        boolean on = held.containsValue(i) || i == 2 && shift || i == 3 && shake
            || i == 4 && tilt || i == 5 && crash || i == 14 && cursor || i == 16 && car;
        p.setColor(on ? 0xFFD9A400 : 0xFF333333);
        float half = w * (i == 12 || i == 13 ? .103f : .063f);   // mouse buttons are wider
        float tallness = h * (tall(i) ? .12f : .075f);
        c.drawRoundRect(x - half, y - tallness, x + half, y + tallness, 40, 40, p);
        p.setColor(Color.WHITE);
        String t = NAMES[i] + (i == 10 ? " " + sens : i == 11 ? " " + smooth : i == 15 ? " " + gap : "");
        c.drawText(t, x, y + h * .013f, p);
      }
      c.drawText("GESER DI SINI", w * .64f, h * .58f, p);
      c.drawText(status, w * .64f, h * .25f, p);
    }

    public boolean onTouchEvent(MotionEvent e) {
      int a = e.getActionMasked(), idx = e.getActionIndex(), id = e.getPointerId(idx);
      float w = getWidth(), h = getHeight(), x = e.getX(idx), y = e.getY(idx);
      if (a == MotionEvent.ACTION_DOWN) {   // first finger: drop anything left stuck
        held.clear(); stickId = lookId = -1; sx = sy = 0;
      }
      if (a != MotionEvent.ACTION_MOVE || stickId >= 0) invalidate();
      if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
        for (int i = 0; i < NAMES.length; i++)
          if (Math.abs(x - POS[i][0] * w) < w * (i == 12 || i == 13 ? .105f : .065f) && Math.abs(y - POS[i][1] * h) < h * (tall(i) ? .125f : .08f)
              && visible(i)) {
            held.put(id, i); press(i); return true;
          }
        if (!car && Math.hypot(x - cx(), y - cy()) < radius()) { stickId = id; stick(x, y); }
        else if (x > w * .43f && x < w * .85f && y > h * .2f) { lookId = id; lx = x; ly = y; }
      } else if (a == MotionEvent.ACTION_MOVE) {
        for (int i = 0; i < e.getPointerCount(); i++) {
          int pid = e.getPointerId(i);
          if (pid == stickId) stick(e.getX(i), e.getY(i));
          if (pid == lookId) {
            gx += (e.getX(i) - lx) * sens * .5f; gy += (e.getY(i) - ly) * sens * .5f;
            lx = e.getX(i); ly = e.getY(i);
          }
        }
      } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP
          || a == MotionEvent.ACTION_CANCEL) {
        if (a == MotionEvent.ACTION_CANCEL) { held.clear(); stickId = lookId = -1; sx = sy = 0; }
        held.remove(id);
        if (id == stickId) { stickId = -1; sx = sy = 0; }
        if (id == lookId) lookId = -1;
      }
      return true;
    }

    void stick(float x, float y) {
      float dx = (x - cx()) / radius(), dy = (y - cy()) / radius();
      float len = Math.max(1, (float) Math.hypot(dx, dy));
      sx = dx / len; sy = dy / len;
    }
  }
}
