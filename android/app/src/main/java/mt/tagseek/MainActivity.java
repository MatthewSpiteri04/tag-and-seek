package mt.tagseek;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity {
  private static final int BG = 0xff160F2C,
      PANEL = 0xff281B45,
      LINE = 0xff553B77,
      WHITE = 0xfff2f6f7,
      MUTED = 0xffCEC0EE,
      TEAL = 0xff36F4E6,
      AMBER = 0xffFF68B2,
      RED = 0xffff9a99;
  private static final int CAPTURE = 302;
  private Session session;
  private LinearLayout root, body;
  private ScrollView scroll;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ExecutorService net = Executors.newSingleThreadExecutor();
  private String screen = "", gameKey = "", loadedMapKey = "", tab = "game", auxKey = "";
  private LinearLayout aux;
  private TextView endText;
  private Button reviewButton;
  private boolean busy = false, mapReady = false, resumed = false, polling = false;
  private long nextPoll = 0, captureTime = 0;
  private int captureTarget = -1, captureSeekerEpoch = -1, captureTargetEpoch = -1;
  private String captureRoom = "";
  private double lastPickLat = Double.NaN, lastPickLon = Double.NaN;
  private TextView msg,
      connection,
      role,
      subrole,
      timer,
      teamsText,
      gpsText,
      eventText,
      positionText,
      goalText,
      catchText,
      zoneText,
      scoreboardText;
  private WebView map;
  private Button startButton, trackButton, photoButton, reviewConfirm;
  private ImageView reviewPhoto;
  private String serverInput = "", joinCode = "";
  private final Runnable ticker =
      new Runnable() {
        public void run() {
          if (!resumed) return;
          if (!session.joined() && "home".equals(screen)) checkServer();
          if (session.joined()) {
            if (!"game".equals(screen)) showGame();
            else updateGame();
            if (!GameService.running
                && !busy
                && !polling
                && System.currentTimeMillis() >= nextPoll) {
              nextPoll = System.currentTimeMillis() + 3000;
              pollState();
            }
          }
          ui.postDelayed(this, 800);
        }
      };

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().setStatusBarColor(BG);
    getWindow().setNavigationBarColor(BG);
    session = new Session(this);
    serverInput = Api.DEFAULT_BASE;
    if (b == null) new File(getCacheDir(), "catch.jpg").delete();
    if (b != null) {
      proofTask = b.getInt("proofTask", -1);
      proofNote = b.getString("proofNote", "");
      proofRoom = b.getString("proofRoom", "");
      captureTarget = b.getInt("captureTarget", -1);
      captureSeekerEpoch = b.getInt("captureSeekerEpoch", -1);
      captureTargetEpoch = b.getInt("captureTargetEpoch", -1);
      captureRoom = b.getString("captureRoom", "");
      captureTime = b.getLong("captureTime", 0);
    }
    if (session.joined()) showGame();
    else home();
  }

  @Override
  protected void onSaveInstanceState(Bundle b) {
    super.onSaveInstanceState(b);
    b.putInt("proofTask", proofTask);
    b.putString("proofNote", proofNote);
    b.putString("proofRoom", proofRoom);
    b.putInt("captureTarget", captureTarget);
    b.putInt("captureSeekerEpoch", captureSeekerEpoch);
    b.putInt("captureTargetEpoch", captureTargetEpoch);
    b.putString("captureRoom", captureRoom);
    b.putLong("captureTime", captureTime);
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    ui.removeCallbacks(ticker);
    ui.post(ticker);
  }

  @Override
  protected void onPause() {
    super.onPause();
    resumed = false;
    ui.removeCallbacks(ticker);
  }

  @Override
  protected void onDestroy() {
    ui.removeCallbacks(ticker);
    net.shutdownNow();
    destroyMap();
    super.onDestroy();
  }

  private int dp(float v) {
    return (int) (v * getResources().getDisplayMetrics().density + .5f);
  }

  private GradientDrawable bg(int color, int radius, int border) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    if (border != 0) d.setStroke(dp(1), border);
    return d;
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.START);
    if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    return t;
  }

  private void add(LinearLayout l, View v, int top) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = dp(top);
    l.addView(v, p);
  }

  private LinearLayout panel() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(16), dp(15), dp(16), dp(15));
    l.setBackground(bg(PANEL, 19, LINE));
    return l;
  }

  private void base(String s) {
    destroyMap();
    screen = s;
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackground(
        new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xff431947, BG, 0xff100E26}));
    root.setPadding(dp(18), dp(12), dp(18), 0);
    setContentView(root);
    LinearLayout h = new LinearLayout(this);
    h.setGravity(Gravity.CENTER_VERTICAL);
    h.addView(text("TAG", 23, AMBER, true));
    h.addView(text(" & SEEK", 23, TEAL, true));
    TextView accent = text("●", 20, AMBER, true);
    LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, -2, 1);
    accent.setGravity(Gravity.END);
    h.addView(accent, ap);
    add(root, h, 0);
    scroll = new ScrollView(this);
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(0, 0, 0, dp(22));
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    msg = text("", 14, RED, false);
    msg.setVisibility(View.GONE);
    add(body, msg, 12);
  }

  private void title(String s, String sub) {
    add(body, text(s, 29, WHITE, true), 19);
    if (!sub.isEmpty()) add(body, text(sub, 15, MUTED, false), 9);
  }

  private void label(LinearLayout l, String s) {
    add(l, text(s, 14, MUTED, true), 13);
  }

  private EditText input(LinearLayout l, String hint, String value, int type) {
    EditText e = new EditText(this);
    e.setSingleLine(true);
    e.setTextColor(WHITE);
    e.setHintTextColor(0xff8295a6);
    e.setTextSize(16);
    e.setPadding(dp(13), dp(12), dp(13), dp(12));
    e.setBackground(bg(BG, 10, LINE));
    e.setHint(hint);
    e.setInputType(type);
    e.setText(value);
    add(l, e, 7);
    return e;
  }

  private Button btn(LinearLayout l, String s, boolean primary, Runnable action) {
    Button b = new Button(this);
    b.setText(s);
    b.setAllCaps(false);
    b.setTextSize(16);
    b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    b.setTextColor(primary ? BG : WHITE);
    b.setBackground(bg(primary ? TEAL : PANEL, 12, primary ? 0 : LINE));
    b.setMinHeight(dp(52));
    b.setPadding(dp(14), dp(12), dp(14), dp(12));
    b.setOnClickListener(v -> action.run());
    add(l, b, 10);
    return b;
  }

  private void error(String s) {
    if (s == null) s = "Unexpected error";
    msg.setText(s);
    msg.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    if (!s.isEmpty()) Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  private void message(String s) {
    Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
  }

  interface Job {
    JSONObject run() throws Exception;
  }

  interface Done {
    void receive(JSONObject j) throws Exception;
  }

  private void action(Job work, Done done) {
    if (busy) {
      message("Please wait…");
      return;
    }
    busy = true;
    error("");
    net.submit(
        () -> {
          try {
            JSONObject result = work.run();
            ui.post(
                () -> {
                  busy = false;
                  try {
                    done.receive(result);
                  } catch (Exception e) {
                    error(e.getMessage());
                  }
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  busy = false;
                  error(e.getMessage() == null ? "Connection failed" : e.getMessage());
                });
          }
        });
  }

  private void destroyMap() {
    if (map != null) {
      map.destroy();
      map = null;
    }
    mapReady = false;
    loadedMapKey = "";
  }

  private TextView serverStatus;
  private boolean checkingServer = false, serverReady = false;
  private long nextHealth = 0, healthStarted = 0;

  private void home() {
    base("home");
    serverInput = Api.DEFAULT_BASE;
    session.saveBase(serverInput);
    title("Play anywhere.", "Your teams. Your rules.");
    serverStatus = text("Connecting to game server…", 14, AMBER, true);
    add(body, serverStatus, 14);
    LinearLayout p = panel();
    add(body, p, 14);
    btn(p, "Create a lobby", true, () -> openWhenReady(true));
    btn(p, "Join a lobby", false, () -> openWhenReady(false));
    LinearLayout info = panel();
    add(body, info, 15);
    add(info, text("Tag", 19, WHITE, true), 0);
    add(
        info,
        text(
            "Reach your team's finish as a runner. Seekers tag you with a photo; roles swap on"
                + " approval.",
            15,
            MUTED,
            false),
        8);
    add(info, text("Hide & Seek", 19, WHITE, true), 20);
    add(
        info,
        text("Stay inside a scheduled shrinking zone and avoid seekers.", 15, MUTED, false),
        8);
    healthStarted = System.currentTimeMillis();
    nextHealth = 0;
    checkServer();
  }

  private void checkServer() {
    if (checkingServer || !screen.equals("home") || System.currentTimeMillis() < nextHealth) return;
    checkingServer = true;
    nextHealth = System.currentTimeMillis() + 8000;
    net.submit(
        () -> {
          try {
            Api.requireV5(serverInput);
            ui.post(
                () -> {
                  checkingServer = false;
                  serverReady = true;
                  if (screen.equals("home")) {
                    serverStatus.setText("● Game server connected");
                    serverStatus.setTextColor(TEAL);
                  }
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  checkingServer = false;
                  serverReady = false;
                  if (screen.equals("home")) {
                    String reason =
                        e instanceof Api.Failure && ((Api.Failure) e).status == 409
                            ? e.getMessage()
                            : System.currentTimeMillis() - healthStarted < 90000
                                ? "The game server may still be starting… retrying automatically."
                                : "Still unable to connect. The server may be starting; check your"
                                      + " internet connection.";
                    serverStatus.setText(reason);
                    serverStatus.setTextColor(AMBER);
                  }
                });
          }
        });
  }

  private void openWhenReady(boolean create) {
    if (serverReady) {
      action(
          () -> {
            Api.requireV5(serverInput);
            return new JSONObject();
          },
          r -> {
            if (create) modeScreen();
            else joinScreen();
          });
      return;
    }
    checkServer();
    message("Waiting for the game server to start. Try again when connected.");
  }

  private void modeScreen() {
    base("modes");
    title("Choose a game mode", "");
    btn(body, "Import lobby from JSON", false, () -> openDocument(IMPORT, "*/*"));
    LinearLayout tag = panel();
    add(body, tag, 16);
    add(tag, text("Tag", 24, AMBER, true), 0);
    add(
        tag,
        text("A destination race with rotating roles and live runner tracking.", 15, MUTED, false),
        7);
    btn(tag, "Configure Tag", true, () -> groupScreen(false));
    LinearLayout hide = panel();
    add(body, hide, 14);
    add(hide, text("Hide & Seek", 24, TEAL, true), 0);
    add(
        hide,
        text(
            "A timed search in a shrinking play zone. Hider locations are hidden unless an"
                + " outside-zone penalty reveals them.",
            15,
            MUTED,
            false),
        7);
    btn(hide, "Configure Hide & Seek", true, () -> groupScreen(true));
    btn(body, "Back", false, this::home);
  }

  private int decimal() {
    return InputType.TYPE_CLASS_NUMBER
        | InputType.TYPE_NUMBER_FLAG_DECIMAL
        | InputType.TYPE_NUMBER_FLAG_SIGNED;
  }

  private EditText[] coords(LinearLayout p) {
    label(p, "Latitude");
    EditText lat = input(p, "Tap map or enter latitude", "", decimal());
    label(p, "Longitude");
    EditText lon = input(p, "Tap map or enter longitude", "", decimal());
    btn(p, "Pick point on world map", false, () -> pickPoint(lat, lon));
    return new EditText[] {lat, lon};
  }

  private void groupScreen(boolean hide) {
    base("group");
    title(
        hide ? "Configure Hide & Seek" : "Configure Tag",
        "Choose team counts. Multiple players can join each team.");
    LinearLayout group = panel();
    add(body, group, 14);
    label(group, hide ? "Starting hiders" : "Starting runners");
    EditText active = input(group, "1", "1", InputType.TYPE_CLASS_NUMBER);
    label(group, "Starting seekers");
    EditText seekers = input(group, "2", "2", InputType.TYPE_CLASS_NUMBER);
    add(
        group,
        text(
            "2–32 total slots, with at least one player or team on each side. Each slot uses one"
                + " phone.",
            14,
            MUTED,
            false),
        9);
    CheckBox manual = new CheckBox(this);
    manual.setText("Choose starting roles manually");
    manual.setTextColor(WHITE);
    add(group, manual, 14);
    add(group, text("Leave unchecked to randomly assign starting roles.", 13, MUTED, false), 2);
    RadioGroup rules = new RadioGroup(this);
    rules.setOrientation(RadioGroup.VERTICAL);
    RadioButton eliminate = new RadioButton(this);
    eliminate.setText("Eliminate caught hiders");
    eliminate.setTextColor(WHITE);
    eliminate.setId(View.generateViewId());
    rules.addView(eliminate);
    RadioButton convert = new RadioButton(this);
    convert.setText("Convert caught hiders into seekers");
    convert.setTextColor(WHITE);
    convert.setId(View.generateViewId());
    rules.addView(convert);
    rules.check(eliminate.getId());
    if (hide) {
      label(group, "When a hider is caught");
      add(group, rules, 4);
      add(
          group,
          text(
              "The same catch rule applies when an outside-zone timer expires. Scoring is"
                  + " configurable.",
              14,
              MUTED,
              false),
          8);
    }
    btn(
        body,
        "Continue to team setup",
        true,
        () -> {
          try {
            int a = Integer.parseInt(active.getText().toString()),
                b = Integer.parseInt(seekers.getText().toString());
            if (a < 1 || b < 1 || a > 31 || b > 31 || a + b > 32) {
              error("Choose at least one of each role, with no more than 32 total slots.");
              return;
            }
            createScreen(
                hide,
                a,
                b,
                rules.getCheckedRadioButtonId() == convert.getId() ? "convert" : "eliminate",
                manual.isChecked());
          } catch (Exception e) {
            error("Enter valid player counts.");
          }
        });
    btn(body, "Back", false, this::modeScreen);
  }

  private CheckBox check(LinearLayout p, String text, boolean checked) {
    CheckBox c = new CheckBox(this);
    c.setText(text);
    c.setTextColor(WHITE);
    c.setChecked(checked);
    add(p, c, 8);
    return c;
  }

  private String clock(long millis) {
    return new java.text.SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
        .format(new java.util.Date(millis));
  }

  private String durationText(int s) {
    return String.format(Locale.ROOT, "%02dh %02dm %02ds", s / 3600, (s / 60) % 60, s % 60);
  }

  private final class DurationValue {
    int value;
    Button button;

    DurationValue(LinearLayout p, String label, int seconds) {
      value = seconds;
      MainActivity.this.label(p, label);
      button = btn(p, durationText(value), false, this::choose);
    }

    void choose() {
      LinearLayout content = new LinearLayout(MainActivity.this);
      content.setOrientation(LinearLayout.HORIZONTAL);
      content.setGravity(Gravity.CENTER);
      NumberPicker h = numberPicker(content, 24, value / 3600, "Hours"),
          m = numberPicker(content, 59, (value / 60) % 60, "Minutes"),
          s = numberPicker(content, 59, value % 60, "Seconds");
      new AlertDialog.Builder(MainActivity.this)
          .setTitle("Choose duration (max 24h)")
          .setView(content)
          .setNegativeButton("Cancel", null)
          .setPositiveButton(
              "Set",
              (d, w) -> {
                h.clearFocus();
                m.clearFocus();
                s.clearFocus();
                value = Math.min(86400, h.getValue() * 3600 + m.getValue() * 60 + s.getValue());
                button.setText(durationText(value));
              })
          .show();
    }
  }

  private NumberPicker numberPicker(LinearLayout row, int max, int value, String title) {
    LinearLayout c = new LinearLayout(this);
    c.setOrientation(LinearLayout.VERTICAL);
    c.setGravity(Gravity.CENTER);
    row.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
    TextView t = text(title, 13, WHITE, true);
    t.setGravity(Gravity.CENTER);
    add(c, t, 6);
    NumberPicker n = new NumberPicker(this);
    n.setMinValue(0);
    n.setMaxValue(max);
    n.setValue(value);
    n.setWrapSelectorWheel(false);
    n.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
    c.addView(n, new LinearLayout.LayoutParams(-1, -2));
    return n;
  }

  private final class DateValue {
    long value;
    Button button;

    DateValue(LinearLayout p, String label, long initial) {
      value = initial;
      MainActivity.this.label(p, label);
      button = btn(p, clock(value), false, this::choose);
    }

    void choose() {
      java.util.Calendar cal = java.util.Calendar.getInstance();
      cal.setTimeInMillis(value);
      DatePickerDialog date =
          new DatePickerDialog(
              MainActivity.this,
              (v, y, m, d) -> {
                cal.set(y, m, d);
                new TimePickerDialog(
                        MainActivity.this,
                        (t, h, min) -> {
                          cal.set(java.util.Calendar.HOUR_OF_DAY, h);
                          cal.set(java.util.Calendar.MINUTE, min);
                          cal.set(java.util.Calendar.SECOND, 0);
                          cal.set(java.util.Calendar.MILLISECOND, 0);
                          value = cal.getTimeInMillis();
                          button.setText(clock(value));
                        },
                        cal.get(java.util.Calendar.HOUR_OF_DAY),
                        cal.get(java.util.Calendar.MINUTE),
                        true)
                    .show();
              },
              cal.get(java.util.Calendar.YEAR),
              cal.get(java.util.Calendar.MONTH),
              cal.get(java.util.Calendar.DAY_OF_MONTH));
      date.getDatePicker().setMinDate(System.currentTimeMillis() - 1000);
      date.getDatePicker().setMaxDate(System.currentTimeMillis() + 7 * 86400000L);
      date.show();
    }
  }

  private int integer(EditText e) {
    return Integer.parseInt(e.getText().toString().trim());
  }

  private final class StageRow {
    LinearLayout p;
    DateValue at;
    DurationValue grace;
    EditText radius;

    StageRow(LinearLayout parent, java.util.ArrayList<StageRow> rows, long initial, int r) {
      p = panel();
      add(parent, p, 10);
      add(p, text("Shrink stage", 18, TEAL, true), 0);
      at = new DateValue(p, "Starts at", initial);
      label(p, "New radius (metres)");
      radius = input(p, "700", String.valueOf(r), InputType.TYPE_CLASS_NUMBER);
      grace = new DurationValue(p, "Grace / shrink duration", 300);
      btn(
          p,
          "Remove stage",
          false,
          () -> {
            rows.remove(this);
            parent.removeView(p);
          });
    }

    JSONObject json() throws Exception {
      return new JSONObject()
          .put("at", at.value)
          .put("radius_m", integer(radius))
          .put("grace_seconds", grace.value);
    }
  }

  private final class CatalogRow {
    LinearLayout p;
    EditText name, type, description, amount;
    Spinner kind;
    boolean item;

    CatalogRow(LinearLayout parent, java.util.ArrayList<CatalogRow> rows, boolean isItem) {
      item = isItem;
      p = panel();
      add(parent, p, 10);
      add(p, text(item ? "Custom shop item" : "Custom challenge", 18, TEAL, true), 0);
      label(p, "Name");
      name = input(p, "Name", "", InputType.TYPE_CLASS_TEXT);
      if (item) {
        label(p, "Kind");
        kind = new Spinner(MainActivity.this);
        kind.setAdapter(
            new ArrayAdapter<String>(
                MainActivity.this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Bonus", "Curse"}));
        add(p, kind, 6);
      }
      label(p, "Unique type key");
      type = input(p, "e.g. photo_task", "", InputType.TYPE_CLASS_TEXT);
      label(p, "Rules / instructions");
      description = input(p, "What participants must do", "", InputType.TYPE_CLASS_TEXT);
      description.setSingleLine(false);
      description.setMinLines(2);
      label(p, item ? "Token cost" : "Token reward");
      amount = input(p, "5", "5", InputType.TYPE_CLASS_NUMBER);
      btn(
          p,
          "Remove",
          false,
          () -> {
            rows.remove(this);
            parent.removeView(p);
          });
    }

    JSONObject json() throws Exception {
      JSONObject j =
          new JSONObject()
              .put("name", name.getText().toString().trim())
              .put("type_key", type.getText().toString().trim())
              .put("description", description.getText().toString().trim())
              .put(item ? "cost" : "reward", integer(amount));
      if (item) j.put("kind", kind.getSelectedItemPosition() == 0 ? "bonus" : "curse");
      return j;
    }
  }

  private void createScreen(
      boolean hide, int active, int seekers, String hideAction, boolean manual) {
    base("create");
    int total = active + seekers;
    String labelRole = hide ? "Hider" : "Runner";
    title(
        hide ? "Create Hide & Seek" : "Create Tag",
        active
            + " "
            + labelRole.toLowerCase(Locale.ROOT)
            + "(s) · "
            + seekers
            + " seeker(s) · "
            + total
            + " slots");
    label(body, "Your player name");
    EditText hostName = input(body, "Name", "Host", InputType.TYPE_CLASS_TEXT);
    LinearLayout timings = panel();
    add(body, timings, 14);
    add(timings, text("Game schedule", 20, TEAL, true), 0);
    DateValue end =
        new DateValue(timings, "Game ends at", System.currentTimeMillis() + 2 * 3600000L);
    DurationValue delay = new DurationValue(timings, "Initial grace / head start", 300);
    add(
        timings,
        text(
            "All dates and times use your device time zone. Catches are disabled during grace.",
            14,
            MUTED,
            false),
        9);
    CheckBox approval = check(timings, "Host approves challenges", true),
        logs = check(timings, "Public activity log", false);
    add(
        timings,
        text(
            "All players see evidence in Updates. Private activity goes to involved teams only.",
            14,
            MUTED,
            false),
        5);
    CheckBox seekerVisible = hide ? null : check(timings, "Seekers can see other seekers", false);
    LinearLayout scoring = panel();
    add(body, scoring, 14);
    add(scoring, text("Scoring rules", 20, TEAL, true), 0);
    add(
        scoring,
        text(
            "Enable any combination. The scoreboard adds all enabled point sources.",
            14,
            MUTED,
            false),
        7);
    CheckBox catchOn = check(scoring, "Points for every confirmed catch", true);
    LinearLayout catchOnBox = options(scoring, catchOn);
    label(catchOnBox, "Points per catch");
    EditText catchPoints = input(catchOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
    CheckBox timeOn = check(scoring, "Points for time as runner / hider", false);
    LinearLayout timeOnBox = options(scoring, timeOn);
    label(timeOnBox, "Points per interval");
    EditText timePoints = input(timeOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
    DurationValue interval = new DurationValue(timeOnBox, "Time interval", 60);
    CheckBox distOn =
        hide ? null : check(scoring, "Points for distance remaining at game end", false);
    EditText distMax = null, distStep = null, distDeduct = null;
    if (!hide) {
      LinearLayout distOnBox = options(scoring, distOn);
      label(distOnBox, "Maximum distance points");
      distMax = input(distOnBox, "100", "100", InputType.TYPE_CLASS_NUMBER);
      label(distOnBox, "Distance interval (metres)");
      distStep = input(distOnBox, "100", "100", InputType.TYPE_CLASS_NUMBER);
      label(distOnBox, "Points deducted per started interval remaining");
      distDeduct = input(distOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
      add(
          distOnBox,
          text(
              "Example: 100 maximum, 100m interval, 1 deducted = 94 points at 550m remaining."
                  + " Minimum 0.",
              13,
              MUTED,
              false),
          8);
    }
    final EditText dMax = distMax, dStep = distStep, dDeduct = distDeduct;
    final EditText[] center;
    final EditText radiusStart;
    final DurationValue reveal, remove;
    java.util.ArrayList<StageRow> stages = new java.util.ArrayList<>();
    if (hide) {
      LinearLayout z = panel();
      add(body, z, 16);
      add(z, text("Scheduled shrinking zone", 20, TEAL, true), 0);
      center = coords(z);
      label(z, "Initial radius (metres)");
      radiusStart = input(z, "1500", "1500", InputType.TYPE_CLASS_NUMBER);
      reveal = new DurationValue(z, "Reveal hider after outside for", 30);
      remove = new DurationValue(z, "Remove / convert after outside for", 120);
      add(
          z,
          text(
              "During a stage's grace the circle shrinks linearly to its new radius and nobody can"
                  + " catch a hider. Outside timers only run outside grace.",
              14,
              MUTED,
              false),
          8);
      LinearLayout stageList = new LinearLayout(this);
      stageList.setOrientation(LinearLayout.VERTICAL);
      add(z, stageList, 5);
      btn(
          z,
          "+ Add shrink stage",
          false,
          () -> {
            if (stages.size() >= 32) {
              message("Maximum 32 stages.");
              return;
            }
            long at =
                stages.isEmpty()
                    ? System.currentTimeMillis() + 3600000L
                    : stages.get(stages.size() - 1).at.value + 3600000L;
            int r = 700;
            try {
              r =
                  stages.isEmpty()
                      ? Math.max(50, integer(radiusStart) / 2)
                      : Math.max(50, integer(stages.get(stages.size() - 1).radius) / 2);
            } catch (Exception ignored) {
            }
            stages.add(new StageRow(stageList, stages, at, r));
          });
    } else {
      center = null;
      radiusStart = null;
      reveal = null;
      remove = null;
    }
    int[] colours = new int[total];
    Button[] swatches = new Button[total];
    EditText[] names = new EditText[total], destinations = new EditText[total];
    EditText[][] goals = new EditText[total][];
    CheckBox[] initial = new CheckBox[total];
    String[] defaults = {"Red", "Blue", "Green", "Yellow", "Purple", "Orange"};
    add(body, text("Teams", 23, WHITE, true), 20);
    for (int i = 0; i < total; i++) {
      LinearLayout p = panel();
      add(body, p, 12);
      add(p, text("Team / player " + (i + 1), 19, WHITE, true), 0);
      colours[i] = i;
      swatches[i] = colourPicker(p, colours, i, swatches);
      label(p, "Name");
      names[i] =
          input(
              p,
              "Team or player name",
              i < defaults.length ? defaults[i] : "Team " + (i + 1),
              InputType.TYPE_CLASS_TEXT);
      if (manual)
        initial[i] = check(p, "Start as " + labelRole.toLowerCase(Locale.ROOT), i < active);
      if (!hide) {
        label(p, "Destination name");
        destinations[i] = input(p, "e.g. train station or landmark", "", InputType.TYPE_CLASS_TEXT);
        goals[i] = coords(p);
      }
    }
    LinearLayout currency = panel();
    add(body, currency, 16);
    add(currency, text("Tokens & custom content", 20, TEAL, true), 0);
    label(currency, "Starting tokens per team");
    EditText tokens = input(currency, "0", "0", InputType.TYPE_CLASS_NUMBER);
    add(
        currency,
        text(
            "No items or challenges are included by default. Add custom instructions if desired;"
                + " the app delivers purchased items to chosen teams. Custom effects are manual for"
                + " now.",
            14,
            MUTED,
            false),
        9);
    java.util.ArrayList<CatalogRow> items = new java.util.ArrayList<>(),
        challenges = new java.util.ArrayList<>();
    LinearLayout itemList = new LinearLayout(this), challengeList = new LinearLayout(this);
    itemList.setOrientation(LinearLayout.VERTICAL);
    challengeList.setOrientation(LinearLayout.VERTICAL);
    add(currency, itemList, 5);
    btn(
        currency,
        "+ Add shop item",
        false,
        () -> {
          if (items.size() < 24) items.add(new CatalogRow(itemList, items, true));
          else message("Maximum 24 items.");
        });
    add(currency, challengeList, 5);
    btn(
        currency,
        "+ Add challenge",
        false,
        () -> {
          if (challenges.size() < 24)
            challenges.add(new CatalogRow(challengeList, challenges, false));
          else message("Maximum 24 challenges.");
        });
    btn(
        body,
        "Create private lobby",
        true,
        () -> {
          try {
            JSONArray a = new JSONArray(),
                assigned = new JSONArray(),
                shop = new JSONArray(),
                tasks = new JSONArray(),
                stageData = new JSONArray();
            for (int i = 0; i < total; i++) {
              JSONObject t =
                  new JSONObject()
                      .put("colour", colours[i])
                      .put("name", names[i].getText().toString().trim());
              if (!hide)
                t.put("destination", destinations[i].getText().toString().trim())
                    .put("lat", Double.parseDouble(goals[i][0].getText().toString()))
                    .put("lon", Double.parseDouble(goals[i][1].getText().toString()));
              a.put(t);
              if (manual && initial[i].isChecked()) assigned.put(i);
            }
            if (manual && assigned.length() != active) {
              error(
                  "Select exactly "
                      + active
                      + " starting "
                      + labelRole.toLowerCase(Locale.ROOT)
                      + "(s).");
              return;
            }
            if (end.value <= System.currentTimeMillis() + delay.value * 1000L) {
              error("Choose an end time after the initial grace period.");
              return;
            }
            JSONObject score =
                new JSONObject()
                    .put("catch_enabled", catchOn.isChecked())
                    .put("catch_points", catchOn.isChecked() ? integer(catchPoints) : 1)
                    .put("time_enabled", timeOn.isChecked())
                    .put("time_points", timeOn.isChecked() ? integer(timePoints) : 1)
                    .put("time_interval_seconds", timeOn.isChecked() ? interval.value : 60)
                    .put("distance_enabled", !hide && distOn.isChecked());
            if (!hide && distOn.isChecked())
              score
                  .put("distance_max_points", integer(dMax))
                  .put("distance_step_m", integer(dStep))
                  .put("distance_deduction", integer(dDeduct));
            for (CatalogRow row : items) shop.put(row.json());
            for (CatalogRow row : challenges) tasks.put(row.json());
            JSONObject payload =
                new JSONObject()
                    .put("player", hostName.getText().toString().trim())
                    .put("public_logs", logs.isChecked())
                    .put("host_approval", approval.isChecked())
                    .put("mode", hide ? "hide" : "tag")
                    .put("teams", a)
                    .put("active_count", active)
                    .put("seeker_count", seekers)
                    .put("hide_action", hideAction)
                    .put("head_start_seconds", delay.value)
                    .put("ends_at", end.value)
                    .put("seekers_visible", !hide && seekerVisible.isChecked())
                    .put("scoring", score)
                    .put("starting_tokens", integer(tokens))
                    .put("items", shop)
                    .put("challenges", tasks);
            if (manual) payload.put("initial_active", assigned);
            if (hide) {
              for (StageRow stage : stages) stageData.put(stage.json());
              payload.put(
                  "zone",
                  new JSONObject()
                      .put("lat", Double.parseDouble(center[0].getText().toString()))
                      .put("lon", Double.parseDouble(center[1].getText().toString()))
                      .put("start_radius_m", integer(radiusStart))
                      .put("stages", stageData)
                      .put("reveal_seconds", reveal.value)
                      .put("remove_seconds", remove.value));
            }
            createLobby(payload);
          } catch (Exception e) {
            error("Complete all team names, map points and valid timing / scoring settings.");
          }
        });
    btn(body, "Back", false, () -> groupScreen(hide));
  }

  interface PickListener {
    void selected(double lat, double lon);
  }

  public static final class PointPickerBridge {
    private final PickListener listener;

    PointPickerBridge(PickListener listener) {
      this.listener = listener;
    }

    @JavascriptInterface
    public void selected(double lat, double lon) {
      listener.selected(lat, lon);
    }
  }

  private void pickPoint(EditText lat, EditText lon) {
    double[] chosen = {Double.NaN, Double.NaN};
    boolean selected = false;
    try {
      chosen[0] = Double.parseDouble(lat.getText().toString());
      chosen[1] = Double.parseDouble(lon.getText().toString());
      selected =
          Double.isFinite(chosen[0])
              && Double.isFinite(chosen[1])
              && Math.abs(chosen[0]) <= 85
              && Math.abs(chosen[1]) <= 180;
    } catch (Exception ignored) {
    }
    if (!selected) {
      chosen[0] = Double.NaN;
      chosen[1] = Double.NaN;
    }
    final boolean initial = selected;
    double startLat = selected ? chosen[0] : Double.isFinite(lastPickLat) ? lastPickLat : 20;
    double startLon = selected ? chosen[1] : Double.isFinite(lastPickLon) ? lastPickLon : 0;
    int zoom = selected || Double.isFinite(lastPickLat) ? 13 : 2;
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(10), dp(4), dp(10), dp(6));
    TextView status =
        text(
            selected
                ? String.format(Locale.ROOT, "%.5f, %.5f", chosen[0], chosen[1])
                : "Zoom, pan and tap to place a pin.",
            14,
            WHITE,
            true);
    add(content, status, 0);
    WebView picker = new WebView(this);
    picker.setBackgroundColor(0xff24173D);
    picker.getSettings().setJavaScriptEnabled(true);
    picker.getSettings().setAllowFileAccess(true);
    picker.getSettings().setAllowContentAccess(false);
    picker
        .getSettings()
        .setUserAgentString("TagSeek/5.0 Android (OpenStreetMap interactive viewer)");
    picker.addJavascriptInterface(
        new PointPickerBridge(
            (a, b) -> {
              if (Double.isFinite(a)
                  && Double.isFinite(b)
                  && Math.abs(a) <= 85
                  && Math.abs(b) <= 180)
                ui.post(
                    () -> {
                      chosen[0] = a;
                      chosen[1] = b;
                      status.setText(String.format(Locale.ROOT, "%.5f, %.5f", a, b));
                    });
            }),
        "PointPicker");
    picker.setWebViewClient(
        new WebViewClient() {
          @Override
          public void onPageFinished(WebView w, String url) {
            if (url.equals("file:///android_asset/picker.html"))
              w.evaluateJavascript(
                  String.format(
                      Locale.ROOT, "initPicker(%f,%f,%d,%s)", startLat, startLon, zoom, initial),
                  null);
          }

          @Override
          public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
            return true;
          }
        });
    picker.loadUrl("file:///android_asset/picker.html");
    content.addView(picker, new LinearLayout.LayoutParams(-1, dp(370)));
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("Choose map point")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Use point", null)
            .create();
    dialog.setOnDismissListener(
        d -> {
          picker.removeJavascriptInterface("PointPicker");
          picker.destroy();
        });
    dialog.show();
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (!Double.isFinite(chosen[0]) || !Double.isFinite(chosen[1])) {
                message("Tap the map to select a point.");
                return;
              }
              lastPickLat = chosen[0];
              lastPickLon = chosen[1];
              lat.setText(String.format(Locale.ROOT, "%.6f", chosen[0]));
              lon.setText(String.format(Locale.ROOT, "%.6f", chosen[1]));
              dialog.dismiss();
            });
  }

  private void joinScreen() {
    base("join");
    title("Join your team", "Ask the host for the lobby code.");
    label(body, "Lobby code");
    EditText code =
        input(
            body,
            "8-character code",
            joinCode,
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    btn(
        body,
        "Find lobby",
        true,
        () -> {
          joinCode = code.getText().toString().trim().toUpperCase(Locale.ROOT);
          if (!joinCode.matches("[A-Z2-9]{8}")) {
            error("Enter the 8-character lobby code.");
            return;
          }
          action(
              () -> {
                Api.requireV5(serverInput);
                return Api.call(serverInput, "GET", "/rooms/" + joinCode + "/slots", null, null);
              },
              this::slotsScreen);
        });
    btn(body, "Back", false, this::home);
  }

  private void slotsScreen(JSONObject data) {
    base("slots");
    title(
        "Choose a team",
        (data.optString("mode").equals("hide") ? "Hide & Seek" : "Tag") + " · Lobby " + joinCode);
    add(
        body,
        text(
            "First to join leads GPS. Everyone shares team tokens. Team 1 also manages the lobby.",
            14,
            MUTED,
            false),
        9);
    label(body, "Your player name");
    EditText player = input(body, "Name", "", InputType.TYPE_CLASS_TEXT);
    JSONArray teams = data.optJSONArray("teams");
    if (teams != null)
      for (int i = 0; i < teams.length(); i++) {
        JSONObject t = teams.optJSONObject(i);
        if (t == null) continue;
        int index = t.optInt("index");
        boolean joined = t.optBoolean("joined");
        Button b =
            btn(
                body,
                t.optString("name")
                    + (t.isNull("initial_role") ? "" : " · " + t.optString("initial_role"))
                    + " · Join ("
                    + t.optInt("count")
                    + ")",
                false,
                () -> {
                  try {
                    JSONObject payload =
                        new JSONObject()
                            .put("team", index)
                            .put("player", player.getText().toString().trim());
                    action(
                        () -> {
                          Api.requireV5(serverInput);
                          return Api.call(
                              serverInput, "POST", "/rooms/" + joinCode + "/join", null, payload);
                        },
                        r -> {
                          session.connect(serverInput, r);
                          showGame();
                        });
                  } catch (Exception e) {
                    error(e.getMessage());
                  }
                });
        b.setBackground(bg(PANEL, 12, colour(t.optInt("colour"))));
      }
    btn(
        body,
        "Refresh teams",
        false,
        () ->
            action(
                () -> Api.call(serverInput, "GET", "/rooms/" + joinCode + "/slots", null, null),
                this::slotsScreen));
    btn(body, "Back", false, this::joinScreen);
  }

  private void tabButton(LinearLayout row, String name, String key) {
    int icon =
        key.equals("game")
            ? android.R.drawable.ic_menu_mylocation
            : key.equals("scores")
                ? android.R.drawable.ic_menu_sort_by_size
                : key.equals("updates")
                    ? android.R.drawable.ic_menu_camera
                    : key.equals("tokens")
                        ? android.R.drawable.ic_menu_agenda
                        : android.R.drawable.ic_menu_recent_history;
    ImageButton b = new ImageButton(this);
    b.setImageResource(icon);
    b.setContentDescription(name);
    b.setTooltipText(name);
    boolean selected = tab.equals(key);
    b.setColorFilter(selected ? TEAL : MUTED);
    GradientDrawable shape = bg(selected ? PANEL : 0xff211634, 0, 0);
    float r = dp(12);
    shape.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    b.setBackground(shape);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), 1);
    lp.setMargins(dp(1), selected ? 0 : dp(6), dp(1), 0);
    row.addView(b, lp);
    b.setOnClickListener(
        v -> {
          tab = key;
          showGame();
        });
  }

  private void showGame() {
    JSONObject s = session.state();
    base("game");
    gameKey = "";
    auxKey = "";
    role = null;
    scoreboardText = null;
    aux = null;
    connection = text("", 13, MUTED, true);
    add(body, connection, 10);
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER);
    tabButton(row, "Game", "game");
    tabButton(row, "Scores", "scores");
    tabButton(row, "Updates", "updates");
    tabButton(row, "Tokens", "tokens");
    if (s.optBoolean("public_logs")) tabButton(row, "Logs", "logs");
    row.setGravity(Gravity.BOTTOM);
    add(body, row, 10);
    LinearLayout folder = new LinearLayout(this);
    folder.setOrientation(LinearLayout.VERTICAL);
    folder.setBackgroundColor(PANEL);
    folder.setPadding(dp(9), 0, dp(9), dp(12));
    add(body, folder, 0);
    body = folder;
    String phase = s.optString("phase"), myRole = s.optString("role");
    boolean end = phase.equals("finished") || phase.equals("cancelled"),
        ending = phase.equals("ending"),
        hide = s.optString("mode").equals("hide"),
        inactive = myRole.equals("eliminated") || myRole.equals("survived");
    if (end) btn(body, "Save printable PDF", true, this::exportPdf);
    if (!tab.equals("game")) {
      aux = new LinearLayout(this);
      aux.setOrientation(LinearLayout.VERTICAL);
      add(body, aux, 14);
      updateGame();
      return;
    }
    LinearLayout banner = panel();
    add(body, banner, 10);
    add(banner, text(hide ? "HIDE & SEEK" : "TAG", 13, TEAL, true), 0);
    role = text("", 30, TEAL, true);
    add(banner, role, 6);
    subrole = text("", 15, MUTED, false);
    add(banner, subrole, 6);
    timer = text("", 24, AMBER, true);
    add(banner, timer, 8);
    endText = text("", 14, MUTED, false);
    add(banner, endText, 5);
    zoneText = text("", 15, WHITE, true);
    add(banner, zoneText, 4);
    eventText = text("", 14, WHITE, false);
    add(banner, eventText, 8);
    LinearLayout lobby = panel();
    add(body, lobby, 12);
    TextView room = text("Lobby  " + session.code(), 20, WHITE, true);
    add(lobby, room, 0);
    room.setOnClickListener(
        v -> {
          ClipboardManager c = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
          c.setPrimaryClip(ClipData.newPlainText("Lobby code", session.code()));
          message("Lobby code copied");
        });
    teamsText = text("", 15, WHITE, false);
    add(lobby, teamsText, 10);
    if (!end && !inactive && !ending) {
      trackButton = btn(lobby, "Enable GPS tracking", true, this::toggleTracking);
      gpsText = text("", 14, MUTED, false);
      add(lobby, gpsText, 8);
      if (s.optBoolean("host") && "lobby".equals(phase))
        startButton = btn(lobby, "Start game", true, () -> roomAction("start", null));
      else startButton = null;
    } else {
      trackButton = null;
      startButton = null;
      gpsText =
          text(
              inactive
                  ? "You are no longer active. You may still review photos."
                  : ending
                      ? "Gameplay ended. Finish outstanding reviews."
                      : "Location sharing stopped.",
              14,
              MUTED,
              false);
      add(lobby, gpsText, 8);
    }
    photoButton = null;
    catchText = null;
    positionText = null;
    goalText = null;
    reviewButton = null;
    if (!end) {
      reviewButton =
          btn(
              body,
              "Updates",
              false,
              () -> {
                tab = "updates";
                showGame();
              });
    }
    if (!end && (!inactive || hide) && !ending) {
      photoButton = btn(body, "Take catch photo", true, this::capturePhoto);
      catchText = text("", 14, MUTED, false);
      add(body, catchText, 6);
      LinearLayout mapPanel = panel();
      add(body, mapPanel, 12);
      add(mapPanel, text(hide ? "Play zone" : "Live map", 20, WHITE, true), 0);
      map = new WebView(this);
      map.setBackgroundColor(0xff24173D);
      map.getSettings().setJavaScriptEnabled(true);
      map.getSettings().setAllowFileAccess(true);
      map.getSettings().setAllowContentAccess(false);
      map.getSettings()
          .setUserAgentString("TagSeek/5.0 Android (interactive OpenStreetMap viewer)");
      map.setWebViewClient(
          new WebViewClient() {
            @Override
            public void onPageFinished(WebView w, String url) {
              if (w == map) {
                mapReady = true;
                mapUpdate(session.state());
              }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
              if ("https".equals(r.getUrl().getScheme()))
                try {
                  startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
                } catch (Exception ignored) {
                }
              return true;
            }
          });
      map.loadUrl("file:///android_asset/map.html");
      LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-1, dp(360));
      mp.topMargin = dp(12);
      mapPanel.addView(map, mp);
      map.setOnTouchListener(
          (v, e) -> {
            v.getParent()
                .requestDisallowInterceptTouchEvent(
                    e.getAction() != MotionEvent.ACTION_UP
                        && e.getAction() != MotionEvent.ACTION_CANCEL);
            return false;
          });
      btn(
          mapPanel,
          "Fit markers",
          false,
          () -> {
            if (mapReady) map.evaluateJavascript("fitGame()", null);
          });
      positionText = text("", 14, MUTED, false);
      add(mapPanel, positionText, 7);
      goalText = text("", 16, WHITE, true);
      add(mapPanel, goalText, 10);
      if (!hide)
        btn(
            mapPanel,
            "Open your destination in Maps",
            false,
            () -> {
              JSONObject d = session.state().optJSONObject("destination");
              if (d != null)
                try {
                  startActivity(
                      new Intent(
                          Intent.ACTION_VIEW,
                          Uri.parse(
                              "geo:"
                                  + d.optDouble("lat")
                                  + ","
                                  + d.optDouble("lon")
                                  + "?q="
                                  + d.optDouble("lat")
                                  + ","
                                  + d.optDouble("lon")
                                  + "("
                                  + Uri.encode(d.optString("destination"))
                                  + ")")));
                } catch (Exception e) {
                  message("No map app is installed.");
                }
            });
    }
    btn(
        body,
        end ? "Return to home" : "Leave game",
        false,
        () ->
            new AlertDialog.Builder(this)
                .setTitle(end ? "Return to home?" : "Leave this game?")
                .setMessage(
                    end
                        ? "Clear the local game session."
                        : inactive || ending
                            ? "Leave this device's game view."
                            : "If you are the last active member of a team, leaving during play"
                                  + " cancels the game. GPS sharing will stop.")
                .setNegativeButton("Keep playing", null)
                .setNeutralButton(
                    "Forget locally",
                    (d, w) ->
                        new AlertDialog.Builder(this)
                            .setTitle("Forget this device’s session?")
                            .setMessage(
                                "Use only for an expired or unreachable lobby. This stops local"
                                    + " tracking, but will not notify other teams or release your"
                                    + " server slot.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Forget", (d2, w2) -> leave(true))
                            .show())
                .setPositiveButton("Leave", (d, w) -> leave(end))
                .show());
    updateGame();
  }

  private String time(long seconds) {
    seconds = Math.max(0, seconds);
    return seconds >= 3600
        ? String.format(
            Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)
        : String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
  }

  private String teamName(JSONObject s, int index) {
    JSONArray a = s.optJSONArray("teams");
    if (a != null) {
      JSONObject t = a.optJSONObject(index);
      if (t != null) return t.optString("name");
    }
    return "Team " + (index + 1);
  }

  private JSONObject team(JSONObject s, int index) {
    JSONArray a = s.optJSONArray("teams");
    return a != null ? a.optJSONObject(index) : null;
  }

  private JSONArray array(JSONObject s, String key) {
    if (s == null) return new JSONArray();
    JSONArray a = s.optJSONArray(key);
    return a == null ? new JSONArray() : a;
  }

  private void updateGame() {
    if (!"game".equals(screen) || !session.joined()) return;
    JSONObject s = session.state();
    String phase = s.optString("phase"), ownRole = s.optString("role");
    String actualKey = phase + ":" + ownRole + ":" + s.optInt("role_epoch", 0);
    if (!gameKey.isEmpty() && !gameKey.equals(actualKey)) {
      showGame();
      return;
    }
    gameKey = actualKey;
    long age = Math.max(0, System.currentTimeMillis() - session.lastSuccess());
    boolean online = age < 15000;
    long serverNow = s.optLong("server_time") + age;
    connection.setText(
        (online ? "● Connected" : "● Server may be starting / reconnecting…")
            + "  ·  "
            + (GameService.running ? "GPS service active" : "GPS service off"));
    connection.setTextColor(online ? TEAL : AMBER);
    notifyPlayers(s);
    if (!tab.equals("game")) {
      updateAux(s);
      return;
    }
    if (role == null) return;
    boolean end = phase.equals("finished") || phase.equals("cancelled"),
        ending = phase.equals("ending"),
        hide = s.optString("mode").equals("hide"),
        inactive = ownRole.equals("eliminated") || ownRole.equals("survived");
    String activeRole = hide ? "hider" : "runner";
    int me = s.optInt("team", -1);
    boolean isActive = ownRole.equals(activeRole), isSeeker = ownRole.equals("seeker");
    JSONArray ts = array(s, "teams"), wins = array(s, "winning_teams");
    StringBuilder winners = new StringBuilder();
    boolean allReady = true;
    int total = ts.length(),
        numActive = 0,
        numSeekers = 0,
        joinedCount = 0,
        ready = 0,
        eligible = 0;
    for (int i = 0; i < total; i++) {
      JSONObject t = ts.optJSONObject(i);
      if (t == null) continue;
      boolean joined = t.optBoolean("joined"), gps = t.optBoolean("gps_ready");
      allReady &= joined && gps;
      if (joined) joinedCount++;
      if (gps) ready++;
      String tr = t.optString("role");
      if (tr.equals(activeRole)) {
        numActive++;
        if (t.optLong("protected_until") <= serverNow && !t.optBoolean("pending")) eligible++;
      }
      if (tr.equals("seeker")) numSeekers++;
      for (int j = 0; j < wins.length(); j++)
        if (wins.optInt(j, -1) == i) {
          if (winners.length() > 0) winners.append(" & ");
          winners.append(t.optString("name"));
        }
    }
    teamsText.setText(
        phase.equals("lobby")
            ? joinedCount
                + "/"
                + total
                + " joined · "
                + ready
                + " GPS ready\n"
                + s.optInt("active_count")
                + " "
                + activeRole
                + "(s) · "
                + s.optInt("seeker_count")
                + " seeker(s)"
            : numActive + " " + activeRole + "(s) active · " + numSeekers + " seeker(s)");
    teamsText.append("\n" + teamName(s, me) + " · " + s.optString("player") + " · ★ leader");
    for (int ti = 0; ti < ts.length(); ti++) {
      if (ti != me && !phase.equals("lobby")) continue;
      JSONObject tt = ts.optJSONObject(ti);
      JSONArray mm = array(tt, "members");
      teamsText.append("\n" + tt.optString("name") + "  ");
      for (int k = 0; k < mm.length(); k++) {
        JSONObject m = mm.optJSONObject(k);
        teamsText.append(
            (m.optBoolean("leader") ? "★ " : "")
                + m.optString("name")
                + (m.isNull("out") ? (m.optBoolean("ready") ? " ✓  " : " …  ") : " ×  "));
      }
    }
    role.setTextColor(isActive ? AMBER : TEAL);
    timer.setVisibility(View.GONE);
    zoneText.setVisibility(View.GONE);
    endText.setText(s.optLong("ends_at") > 0 ? "Game ends: " + clock(s.optLong("ends_at")) : "");
    if (phase.equals("lobby")) {
      role.setText("Awaiting players");
      subrole.setText("All configured slots need to join and enable precise GPS before starting.");
    } else if (phase.equals("finished")) {
      role.setText(
          winners.length() == 0
              ? "Time is up"
              : winners + (wins.length() == 1 ? " wins!" : " win!"));
      subrole.setText("See Scores for the final points breakdown.");
    } else if (phase.equals("cancelled")) {
      role.setText("Game cancelled");
      subrole.setText("An active team left the game.");
    } else if (ending) {
      role.setText("Game ended");
      subrole.setText(
          "Outstanding catch photos can still be reviewed. Scores will finalise afterwards.");
    } else if (inactive) {
      role.setText(ownRole.equals("survived") ? "You survived!" : "You are eliminated");
      subrole.setText("Follow scores and review photo claims.");
    } else {
      role.setText(isActive ? "You are a " + activeRole : "You are a seeker");
      subrole.setText(
          isActive
              ? (hide
                  ? "Stay inside the zone until the game ends."
                  : "Reach your finish without being tagged.")
              : (hide
                  ? "Find hiders within the play area."
                  : "Track an unprotected runner and take a catch photo."));
      long until =
          phase.equals("head_start")
              ? s.optLong("grace_until", s.optLong("head_start_until"))
              : isActive ? s.optLong("own_protected_until") : 0;
      if (until > serverNow) {
        timer.setText(time((until - serverNow + 999) / 1000) + " · GRACE PERIOD");
        timer.setVisibility(View.VISIBLE);
      } else if (!end) {
        timer.setText(time((s.optLong("ends_at") - serverNow + 999) / 1000) + " · TIME LEFT");
        timer.setVisibility(View.VISIBLE);
      }
    }
    if (hide && !end) {
      JSONObject z = s.optJSONObject("zone");
      if (z != null) {
        String txt = "Radius: " + Math.round(z.optDouble("radius_m")) + " m";
        if (phase.equals("head_start") && z.optInt("stage_index", -1) >= 0)
          txt += " → " + z.optInt("target_radius_m") + " m";
        JSONObject next = z.optJSONObject("next_stage");
        if (next != null)
          txt += "\nNext: " + clock(next.optLong("at")) + " · " + next.optInt("radius_m") + " m";
        if (!s.isNull("outside_seconds_remaining"))
          txt +=
              "\n"
                  + (s.optBoolean("own_revealed")
                      ? "REVEALED on everyone's map"
                      : "Reveal in " + time(s.optInt("reveal_seconds_remaining")))
                  + " · removal in "
                  + time(s.optInt("outside_seconds_remaining"));
        zoneText.setText(txt);
        zoneText.setTextColor(s.isNull("outside_seconds_remaining") ? WHITE : RED);
        zoneText.setVisibility(View.VISIBLE);
      }
    }
    JSONObject e = s.optJSONObject("event");
    eventText.setText(e == null ? "" : e.optString("text"));
    if (reviewButton != null) {
      int count = s.optInt("pending_count");
      reviewButton.setText("Updates" + (count > 0 ? " (" + count + " pending)" : ""));
      reviewButton.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
    }
    if (trackButton != null) {
      trackButton.setVisibility(GameService.running ? View.GONE : View.VISIBLE);
      gpsText.setText(
          GameService.running
              ? "GPS on · Stay within 20 m of your leader. 5 min away or 10 min without GPS"
                    + " eliminates you."
              : "GPS sharing is off. Enable it before playing.");
      if (s.optLong("away_since") > 0)
        gpsText.append(
            "\nReturn to leader in " + time((s.optLong("away_since") + 300000 - serverNow) / 1000));
      if (s.optLong("last_gps") > 0 && serverNow - s.optLong("last_gps") > 45000)
        gpsText.append(
            "\nGPS timeout in " + time((s.optLong("last_gps") + 600000 - serverNow) / 1000));
      if (!session.error().isEmpty()) gpsText.setText(gpsText.getText() + "\n" + session.error());
      if (startButton != null) startButton.setEnabled(allReady && online);
    }
    if (positionText != null) {
      JSONObject d = s.optJSONObject("destination"), own = s.optJSONObject("own_position");
      String pos =
          own == null
              ? "Waiting for your GPS fix."
              : "Team GPS: ±"
                  + Math.round(own.optDouble("accuracy"))
                  + "m · "
                  + Math.max(0, (serverNow - own.optLong("updated_at")) / 1000)
                  + "s ago";
      if (hide) pos += "\nHider GPS is hidden unless an outside-zone penalty reveals it.";
      else if (phase.equals("head_start")) pos += "\nRunner locations hidden during grace.";
      else if (isSeeker)
        pos +=
            "\n"
                + array(s, "runner_positions").length()
                + " visible runners · "
                + array(s, "seeker_positions").length()
                + " visible seekers";
      positionText.setText(pos);
      goalText.setText(
          hide
              ? "Shaded circle = current play area"
              : d == null ? "" : "Your finish: " + d.optString("destination"));
      mapUpdate(s);
    }
    if (photoButton != null) {
      boolean can =
          phase.equals("playing")
              && isSeeker
              && eligible > 0
              && online
              && GameService.running
              && s.optJSONObject("pending_catch") == null;
      photoButton.setVisibility(can ? View.VISIBLE : View.GONE);
      catchText.setText(
          phase.equals("head_start")
              ? "No catches during grace."
              : s.optJSONObject("pending_catch") != null
                  ? "Your team is involved in a pending catch. See Updates."
                  : isSeeker && eligible > 0
                      ? "Photograph a consenting participant you found in person. All teams can"
                            + " review it."
                      : isSeeker
                          ? "No eligible target right now."
                          : "Review catch requests in Updates.");
    }
  }

  private void updateAux(JSONObject s) {
    if (aux == null) return;
    String key =
        tab.equals("scores")
            ? array(s, "teams").toString() + array(s, "winning_teams").toString()
            : tab.equals("logs")
                ? array(s, "logs").toString()
                : tab.equals("updates")
                    ? array(s, "review_claims").toString()
                        + ":"
                        + s.optInt("revision")
                        + ":"
                        + s.optInt("update_count")
                        + ":"
                        + array(s, "logs").length()
                    : s.optJSONObject("economy") == null
                        ? ""
                        : s.optJSONObject("economy").toString();
    if (key.equals(auxKey) && aux.getChildCount() > 0) return;
    auxKey = key;
    aux.removeAllViews();
    if (tab.equals("logs")) {
      add(aux, text("Activity log", 25, WHITE, true), 0);
      renderLogs(aux, s);
      return;
    }
    if (tab.equals("scores")) {
      add(aux, text("Scoreboard", 25, WHITE, true), 0);
      JSONArray teams = array(s, "teams"), wins = array(s, "winning_teams");
      java.util.ArrayList<JSONObject> sorted = new java.util.ArrayList<>();
      for (int i = 0; i < teams.length(); i++) sorted.add(teams.optJSONObject(i));
      sorted.sort((a, b) -> Integer.compare(b.optInt("points"), a.optInt("points")));
      for (JSONObject t : sorted) {
        LinearLayout p = panel();
        add(aux, p, 10);
        int i = t.optInt("index");
        boolean won = false;
        for (int j = 0; j < wins.length(); j++) won |= wins.optInt(j, -1) == i;
        roster(p, t);
        if (won || i == s.optInt("team"))
          add(
              p,
              text(
                  (i == s.optInt("team") ? "YOUR TEAM  " : "") + (won ? "WINNER" : ""),
                  13,
                  AMBER,
                  true),
              4);
        add(p, text(t.optInt("points") + " points", 25, TEAL, true), 5);
        JSONObject sc = t.optJSONObject("score");
        String detail = t.optString("role") + " · " + t.optInt("catches") + " catches";
        if (sc != null)
          detail +=
              "\nCatch "
                  + sc.optInt("catch")
                  + " · Time "
                  + sc.optInt("time")
                  + " · Distance "
                  + sc.optInt("distance")
                  + "\nRunner / hider time: "
                  + time(sc.optLong("active_seconds"));
        if (!t.isNull("distance_remaining_m"))
          detail += " · " + t.optInt("distance_remaining_m") + "m remaining";
        add(p, text(detail, 14, MUTED, false), 5);
      }
      return;
    }
    if (tab.equals("updates")) {
      add(aux, text("Updates", 25, WHITE, true), 0);
      add(
          aux,
          text(
              "Each player can vote. Any rejection cancels the claim. Unanswered votes default to"
                  + " approval after five minutes.",
              14,
              MUTED,
              false),
          7);
      JSONArray claims = array(s, "review_claims");
      if (claims.length() == 0) add(aux, text("No pending photos.", 16, MUTED, false), 18);
      for (int i = 0; i < claims.length(); i++) {
        JSONObject p = claims.optJSONObject(i);
        if (p == null) continue;
        LinearLayout c = panel();
        add(aux, c, 10);
        add(
            c,
            text(
                teamName(s, p.optInt("submitted_by")) + " found " + teamName(s, p.optInt("target")),
                18,
                WHITE,
                true),
            0);
        add(
            c,
            text(
                p.optInt("votes")
                    + "/"
                    + p.optInt("total_votes")
                    + " approved · resolves "
                    + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                        .format(new java.util.Date(p.optLong("expires_at"))),
                14,
                MUTED,
                false),
            7);
        btn(
            c,
            p.optBoolean("can_vote") ? "View & vote" : "View photo · approved",
            p.optBoolean("can_vote"),
            () -> openReview(p));
      }
      add(aux, text("Game evidence", 20, TEAL, true), 18);
      LinearLayout history = new LinearLayout(this);
      history.setOrientation(LinearLayout.VERTICAL);
      add(aux, history, 0);
      if (s.optInt("update_count") > 0) loadUpdates(history, s, 2000);
      else add(history, text("No submissions yet.", 15, MUTED, false), 8);
      if (!s.optBoolean("public_logs")) {
        add(aux, text("Your activity", 20, TEAL, true), 18);
        renderLogs(aux, s);
      }
      return;
    }
    renderEconomy(s);
  }

  private void renderLogs(LinearLayout l, JSONObject s) {
    JSONArray logs = array(s, "logs");
    for (int k = logs.length() - 1; k >= 0; k--) {
      JSONObject e = logs.optJSONObject(k);
      add(l, text(clock(e.optLong("time")) + "   " + e.optString("text"), 14, WHITE, false), 12);
    }
  }

  private void openReview(JSONObject p) {
    String id = p.optString("id"), code = session.code(), token = session.token();
    action(
        () ->
            Api.call(
                session.base(), "GET", "/rooms/" + code + "/catch/" + id + "/photo", token, null),
        j -> {
          byte[] data =
              android.util.Base64.decode(j.optString("photo"), android.util.Base64.DEFAULT);
          Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
          if (image == null) {
            error("Unable to load photo.");
            return;
          }
          ImageView iv = new ImageView(this);
          iv.setImageBitmap(image);
          iv.setAdjustViewBounds(true);
          iv.setMaxHeight(dp(350));
          iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
          AlertDialog.Builder dialog =
              new AlertDialog.Builder(this)
                  .setTitle(
                      teamName(session.state(), p.optInt("submitted_by"))
                          + " → "
                          + teamName(session.state(), p.optInt("target")))
                  .setView(iv);
          if (p.optBoolean("can_vote"))
            dialog
                .setNegativeButton("Reject", (d, w) -> reviewCatch(id, false))
                .setNeutralButton("Close", null)
                .setPositiveButton("Approve", (d, w) -> reviewCatch(id, true));
          else dialog.setPositiveButton("Close", null);
          if (resumed
              && code.equals(session.code())
              && array(session.state(), "review_claims").toString().contains(id)) {
            popup = dialog.show();
            session.p.edit().putBoolean("shown" + id, true).apply();
          }
        });
  }

  private void renderEconomy(JSONObject s) {
    JSONObject eco = s.optJSONObject("economy");
    add(aux, text("Tokens", 25, WHITE, true), 0);
    if (eco == null) {
      add(aux, text("No token data available.", 14, MUTED, false), 10);
      return;
    }
    add(aux, text(eco.optInt("tokens") + " ◇", 32, TEAL, true), 6);
    add(aux, text("Shop · inventory · challenges", 14, MUTED, false), 6);
    boolean active =
        (s.optString("phase").equals("playing") || s.optString("phase").equals("head_start"))
            && !s.optString("role").equals("eliminated")
            && !s.optString("role").equals("survived");
    JSONArray items = array(eco, "items"),
        inventory = array(eco, "inventory"),
        tasks = array(eco, "challenges"),
        claims = array(eco, "challenge_claims"),
        messages = array(eco, "messages");
    add(aux, text("Shop", 20, WHITE, true), 18);
    if (items.length() == 0) add(aux, text("No custom items configured.", 14, MUTED, false), 5);
    for (int i = 0; i < items.length(); i++) {
      final int index = i;
      JSONObject item = items.optJSONObject(i);
      LinearLayout p = panel();
      add(aux, p, 9);
      add(
          p,
          text(item.optString("name") + " · " + item.optInt("cost") + " tokens", 18, WHITE, true),
          0);
      add(
          p,
          text(
              item.optString("kind").toUpperCase(Locale.ROOT)
                  + " · "
                  + item.optString("description"),
              14,
              MUTED,
              false),
          5);
      int qty = 0;
      for (int j = 0; j < inventory.length(); j++) {
        JSONObject q = inventory.optJSONObject(j);
        if (q.optInt("item") == i) qty = q.optInt("quantity");
      }
      Button buy = btn(p, "Buy", true, () -> confirmBuy(index, item));
      buy.setEnabled(active && eco.optInt("tokens") >= item.optInt("cost"));
      if (qty > 0) {
        Button send =
            btn(p, "Send from inventory (" + qty + ")", false, () -> chooseRecipient(index, item));
        send.setEnabled(active);
      }
    }
    add(aux, text("Bonuses & curses", 20, WHITE, true), 18);
    if (messages.length() == 0) add(aux, text("No delivered items yet.", 14, MUTED, false), 5);
    for (int i = messages.length() - 1; i >= 0; i--) {
      JSONObject m = messages.optJSONObject(i);
      LinearLayout p = panel();
      add(aux, p, 9);
      add(p, text(m.optString("name") + " · " + m.optString("kind"), 18, WHITE, true), 0);
      add(
          p,
          text(
              teamName(s, m.optInt("from"))
                  + " → "
                  + teamName(s, m.optInt("target"))
                  + "\n"
                  + m.optString("description"),
              14,
              MUTED,
              false),
          6);
    }
    add(aux, text("Challenges", 20, WHITE, true), 18);
    if (tasks.length() == 0)
      add(aux, text("No custom challenges configured.", 14, MUTED, false), 5);
    for (int i = 0; i < tasks.length(); i++) {
      final int index = i;
      JSONObject t = tasks.optJSONObject(i);
      LinearLayout p = panel();
      add(aux, p, 9);
      add(
          p,
          text(t.optString("name") + " · +" + t.optInt("reward") + " tokens", 18, WHITE, true),
          0);
      add(p, text(t.optString("description"), 14, MUTED, false), 5);
      String status = "";
      for (int j = 0; j < claims.length(); j++) {
        JSONObject c = claims.optJSONObject(j);
        if (c.optInt("team") == s.optInt("team") && c.optInt("challenge") == i)
          status = c.optString("status");
      }
      Button submit =
          btn(
              p,
              status.equals("approved")
                  ? "Completed"
                  : status.equals("pending") ? "Awaiting host review" : "Submit completion",
              true,
              () -> submitTask(index));
      submit.setEnabled(active && !status.equals("pending") && !status.equals("approved"));
    }
    if (s.optBoolean("host") && s.optBoolean("host_approval")) {
      add(aux, text("Host review", 20, WHITE, true), 18);
      boolean any = false;
      for (int i = 0; i < claims.length(); i++) {
        JSONObject c = claims.optJSONObject(i);
        if (!c.optString("status").equals("pending")) continue;
        any = true;
        int teamId = c.optInt("team"), task = c.optInt("challenge");
        JSONObject t = tasks.optJSONObject(task);
        LinearLayout p = panel();
        add(aux, p, 9);
        add(
            p,
            text(
                teamName(s, teamId) + " · " + (t == null ? "Challenge" : t.optString("name")),
                18,
                WHITE,
                true),
            0);
        add(p, text(c.optString("note"), 14, MUTED, false), 5);
        if (c.optBoolean("image"))
          btn(p, "View evidence", false, () -> showEvidence(c.optString("id")));
        Button
            yes = btn(p, "Approve & award tokens", true, () -> challengeVote(teamId, task, true)),
            no = btn(p, "Reject", false, () -> challengeVote(teamId, task, false));
        boolean playing = s.optString("phase").matches("playing|head_start");
        yes.setEnabled(playing);
        no.setEnabled(playing);
      }
      if (!any) add(aux, text("No pending challenge submissions.", 14, MUTED, false), 5);
    }
  }

  private void confirmBuy(int index, JSONObject item) {
    new AlertDialog.Builder(this)
        .setTitle("Buy " + item.optString("name") + "?")
        .setMessage(item.optInt("cost") + " tokens")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Buy",
            (d, w) -> {
              try {
                roomAction("shop/buy", new JSONObject().put("item", index));
              } catch (Exception e) {
                error(e.getMessage());
              }
            })
        .show();
  }

  private void chooseRecipient(int index, JSONObject item) {
    JSONObject s = session.state();
    JSONArray ts = array(s, "teams");
    java.util.ArrayList<Integer> ids = new java.util.ArrayList<>();
    java.util.ArrayList<String> names = new java.util.ArrayList<>();
    for (int i = 0; i < ts.length(); i++) {
      JSONObject t = ts.optJSONObject(i);
      String r = t.optString("role");
      if (i != s.optInt("team")
          && (r.equals("runner") || r.equals("hider") || r.equals("seeker"))) {
        ids.add(i);
        names.add(t.optString("name"));
      }
    }
    if (ids.isEmpty()) {
      message("No other active teams.");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("Send " + item.optString("name") + " to…")
        .setItems(
            names.toArray(new String[0]),
            (d, w) -> {
              try {
                roomAction(
                    "shop/use", new JSONObject().put("item", index).put("target", ids.get(w)));
              } catch (Exception e) {
                error(e.getMessage());
              }
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private static final int IMPORT = 410, PROOF = 411, PDF = 412;
  private static final String[] PALETTE = {
    "FF5279", "5299FF", "46DC88", "FFE358", "AC7BFF", "FF933D", "26F6E2", "FF55D4", "D62C45",
    "3452FF", "A2EC3D", "FFD0A8", "DCB1FF", "FF7254", "4CC3F6", "FFB7DD", "AC4066", "818AFF",
    "009F88", "D7B235", "8047B9", "CF6935", "54FFFD", "F5F5FF", "FF9891", "B0DFFF", "BCF7AF",
    "D2DB71", "A6A1C7", "CEAB91", "6FBDC3", "8992A9"
  };

  private int colour(int i) {
    return Color.parseColor("#" + PALETTE[i]);
  }

  private Button colourPicker(LinearLayout p, int[] colours, int index, Button[] buttons) {
    Button b =
        btn(
            p,
            "",
            false,
            () -> {
              GridLayout grid = new GridLayout(this);
              grid.setColumnCount(4);
              grid.setPadding(dp(10), dp(10), dp(10), dp(10));
              AlertDialog dialog =
                  new AlertDialog.Builder(this)
                      .setTitle("Colour · swaps if taken")
                      .setView(grid)
                      .create();
              for (int i = 0; i < 32; i++) {
                final int k = i;
                Button swatch = new Button(this);
                paintColour(swatch, k);
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.width = 0;
                lp.height = dp(45);
                lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
                lp.setMargins(4, 4, 4, 4);
                grid.addView(swatch, lp);
                swatch.setOnClickListener(
                    v -> {
                      for (int j = 0; j < colours.length; j++)
                        if (colours[j] == k) {
                          colours[j] = colours[index];
                          paintColour(buttons[j], colours[j]);
                          break;
                        }
                      colours[index] = k;
                      paintColour(buttons[index], k);
                      dialog.dismiss();
                    });
              }
              dialog.show();
            });
    paintColour(b, index);
    return b;
  }

  private void paintColour(Button b, int k) {
    int c = colour(k);
    b.setText("#" + (k + 1));
    b.setTextColor(Color.luminance(c) > .32 ? BG : WHITE);
    b.setBackground(bg(c, 10, 0));
    b.setContentDescription("Team colour " + (k + 1));
  }

  private LinearLayout options(LinearLayout l, CheckBox c) {
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(14), 0, 0, dp(8));
    add(l, box, 0);
    String label = c.getText().toString();
    Runnable update =
        () -> {
          box.setVisibility(c.isChecked() ? View.VISIBLE : View.GONE);
          c.setText(label + (c.isChecked() ? "  ▾" : "  ▸"));
        };
    c.setOnCheckedChangeListener((v, on) -> update.run());
    update.run();
    return box;
  }

  private void openDocument(int request, String type) {
    try {
      startActivityForResult(
          new Intent(Intent.ACTION_OPEN_DOCUMENT)
              .setType(type)
              .addCategory(Intent.CATEGORY_OPENABLE),
          request);
    } catch (Exception e) {
      error("No file picker installed.");
    }
  }

  private void createLobby(JSONObject payload) {
    action(
        () -> {
          Api.requireV5(serverInput);
          return Api.call(serverInput, "POST", "/rooms", null, payload);
        },
        r -> {
          session.connect(serverInput, r);
          tab = "game";
          showGame();
        });
  }

  private void importLobby(Uri uri) {
    action(
        () -> {
          ByteArrayOutputStream buf = new ByteArrayOutputStream();
          try (InputStream in = getContentResolver().openInputStream(uri)) {
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) != -1) {
              if (buf.size() + n > 320000) throw new IOException("JSON must be under 320 KB.");
              buf.write(chunk, 0, n);
            }
          }
          JSONObject config = new JSONObject(buf.toString("UTF-8"));
          if (config.has("duration_seconds")) {
            if (config.has("ends_at"))
              throw new IOException("Choose either duration_seconds or ends_at.");
            long seconds = config.getLong("duration_seconds");
            if (seconds < 1 || seconds > 604800)
              throw new IOException("Duration must be between 1 second and 7 days.");
            long now = System.currentTimeMillis();
            config.put("ends_at", now + seconds * 1000);
            config.remove("duration_seconds");
            JSONObject zone = config.optJSONObject("zone");
            JSONArray stages = array(zone, "stages");
            for (int i = 0; i < stages.length(); i++) {
              JSONObject stage = stages.getJSONObject(i);
              if (stage.has("after_seconds")) {
                if (stage.has("at")) throw new IOException("Stage time specified twice.");
                stage.put("at", now + stage.getLong("after_seconds") * 1000);
                stage.remove("after_seconds");
              }
            }
          }
          return config;
        },
        config -> {
          LinearLayout panel = panel();
          label(panel, "Your player name");
          EditText name =
              input(panel, "Name", config.optString("player", "Host"), InputType.TYPE_CLASS_TEXT);
          String summary =
              config.getString("mode")
                  + " · "
                  + config.getJSONArray("teams").length()
                  + " teams\n"
                  + array(config, "items").length()
                  + " items · "
                  + array(config, "challenges").length()
                  + " challenges\nEnds "
                  + clock(config.getLong("ends_at"))
                  + "\n"
                  + (config.optBoolean("public_logs") ? "Public logs" : "Private logs")
                  + " · "
                  + (config.optBoolean("host_approval", true) ? "Host approval" : "Auto approval");
          new AlertDialog.Builder(this)
              .setTitle("Import lobby")
              .setMessage(summary)
              .setView(panel)
              .setNegativeButton("Cancel", null)
              .setPositiveButton(
                  "Create",
                  (d, w) -> {
                    try {
                      createLobby(config.put("player", name.getText().toString().trim()));
                    } catch (Exception e) {
                      error(e.getMessage());
                    }
                  })
              .show();
        });
  }

  private void exportPdf() {
    try {
      startActivityForResult(
          new Intent(Intent.ACTION_CREATE_DOCUMENT)
              .setType("application/pdf")
              .addCategory(Intent.CATEGORY_OPENABLE)
              .putExtra(Intent.EXTRA_TITLE, "Tag-Seek-" + session.code() + ".pdf"),
          PDF);
    } catch (Exception e) {
      error("No file picker installed.");
    }
  }

  private void savePdf(Uri uri) {
    String url = session.base() + "/rooms/" + session.code() + "/report.pdf",
        token = session.token();
    action(
        () -> {
          java.net.HttpURLConnection c =
              (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
          try {
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setConnectTimeout(20000);
            c.setReadTimeout(120000);
            if (c.getResponseCode() != 200 || !c.getContentType().startsWith("application/pdf"))
              throw new IOException("Report unavailable. Check your connection and lobby.");
            try (InputStream in = c.getInputStream();
                OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
              byte[] buf = new byte[16384];
              int n;
              while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
          } finally {
            c.disconnect();
          }
          return new JSONObject();
        },
        j ->
            new AlertDialog.Builder(this)
                .setTitle("PDF saved")
                .setMessage("Open it to review or print the game record.")
                .setNegativeButton("Done", null)
                .setPositiveButton(
                    "Open",
                    (d, w) -> {
                      try {
                        startActivity(
                            new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "application/pdf")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                      } catch (Exception e) {
                        message("Open the saved PDF in your files app.");
                      }
                    })
                .show());
  }

  private int proofTask = -1;
  private String proofNote = "", proofRoom = "";

  private void submitTask(int index) {
    EditText note = new EditText(this);
    note.setHint("Answer or completion details");
    note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    note.setFilters(
        new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(500)});
    new AlertDialog.Builder(this)
        .setTitle("Challenge evidence")
        .setMessage(
            "All players can read this and save the photo in the final PDF. Use photos with"
                + " permission.")
        .setView(note)
        .setNegativeButton("Cancel", null)
        .setNeutralButton(
            "Add photo",
            (d, w) -> {
              proofTask = index;
              proofNote = note.getText().toString();
              proofRoom = session.code();
              openDocument(PROOF, "image/*");
            })
        .setPositiveButton("Submit", (d, w) -> sendTask(index, note.getText().toString(), null))
        .show();
  }

  private void sendTask(int index, String note, String image) {
    try {
      roomAction(
          "challenges/submit",
          new JSONObject().put("challenge", index).put("note", note).put("photo", image));
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void attachProof(Uri uri) {
    if (!session.code().equals(proofRoom) || proofTask < 0) return;
    final int index = proofTask;
    final String note = proofNote;
    action(
        () -> {
          File file = File.createTempFile("proof", ".img", getCacheDir());
          try {
            try (InputStream in = getContentResolver().openInputStream(uri);
                OutputStream out = new FileOutputStream(file)) {
              int n;
              byte[] buf = new byte[8192];
              while ((n = in.read(buf)) != -1) {
                if (file.length() + n > 25000000)
                  throw new IOException("Choose an image under 25 MB.");
                out.write(buf, 0, n);
              }
            }
            Bitmap bitmap = loadPhoto(file, null);
            return new JSONObject()
                .put(
                    "photo",
                    android.util.Base64.encodeToString(
                        compressPhoto(bitmap), android.util.Base64.NO_WRAP));
          } finally {
            file.delete();
          }
        },
        j ->
            new AlertDialog.Builder(this)
                .setTitle("Submit evidence?")
                .setMessage(note)
                .setView(photoView(j))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Submit", (d, w) -> sendTask(index, note, j.optString("photo")))
                .show());
  }

  private ImageView photoView(JSONObject j) {
    byte[] bytes = android.util.Base64.decode(j.optString("photo"), android.util.Base64.DEFAULT);
    ImageView iv = new ImageView(this);
    iv.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
    iv.setAdjustViewBounds(true);
    iv.setMaxHeight(dp(350));
    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
    return iv;
  }

  private void showEvidence(String id) {
    String code = session.code(), token = session.token();
    action(
        () ->
            Api.call(
                session.base(), "GET", "/rooms/" + code + "/updates/" + id + "/photo", token, null),
        j ->
            new AlertDialog.Builder(this)
                .setTitle("Evidence")
                .setView(photoView(j))
                .setPositiveButton("Close", null)
                .show());
  }

  private void loadUpdates(LinearLayout container, JSONObject s, int before) {
    String code = session.code(), token = session.token();
    net.submit(
        () -> {
          try {
            JSONObject response =
                Api.call(
                    session.base(),
                    "GET",
                    "/rooms/" + code + "/updates?before=" + before,
                    token,
                    null);
            ui.post(
                () -> {
                  if (!container.isAttachedToWindow() || !session.code().equals(code)) return;
                  JSONArray entries = array(response, "entries");
                  for (int i = 0; i < entries.length(); i++) {
                    JSONObject u = entries.optJSONObject(i);
                    LinearLayout card = panel();
                    add(container, card, 12);
                    String heading = teamName(s, u.optInt("team")) + " · " + u.optString("player");
                    add(card, text(heading, 17, WHITE, true), 0);
                    add(
                        card,
                        text(
                            clock(u.optLong("time")) + " · " + u.optString("status"),
                            14,
                            TEAL,
                            true),
                        5);
                    String description =
                        u.optString("kind").equals("catch")
                            ? "Catch → " + teamName(s, u.optInt("target"))
                            : u.optString("name")
                                + " · "
                                + u.optInt("reward")
                                + " tokens\n"
                                + u.optString("description")
                                + "\n"
                                + u.optString("note");
                    add(card, text(description, 16, WHITE, false), 8);
                    if (u.optBoolean("image"))
                      btn(card, "View evidence", false, () -> showEvidence(u.optString("id")));
                  }
                  int next = response.optInt("before");
                  if (next > 0) {
                    Button more =
                        btn(
                            container,
                            "Older submissions",
                            false,
                            () -> loadUpdates(container, s, next));
                    more.setOnClickListener(
                        v -> {
                          container.removeView(v);
                          loadUpdates(container, s, next);
                        });
                  }
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  if (container.isAttachedToWindow())
                    btn(
                        container,
                        "Retry loading evidence",
                        false,
                        () -> {
                          container.removeAllViews();
                          loadUpdates(container, s, before);
                        });
                });
          }
        });
  }

  private AlertDialog popup;
  private long nextPopup;

  private void notifyPlayers(JSONObject s) {
    if (!resumed
        || busy
        || System.currentTimeMillis() < nextPopup
        || popup != null && popup.isShowing()) return;
    JSONArray alerts = array(s, "alerts");
    String key = "alerts" + session.code();
    int seen = session.p.getInt(key, 0);
    if (seen < alerts.length()) {
      StringBuilder info = new StringBuilder();
      for (int i = seen; i < alerts.length(); i++)
        info.append(alerts.optJSONObject(i).optString("text")).append("\n");
      popup =
          new AlertDialog.Builder(this)
              .setTitle("Elimination")
              .setMessage(info)
              .setPositiveButton("OK", null)
              .show();
      session.p.edit().putInt(key, alerts.length()).apply();
      return;
    }
    JSONArray reviews = array(s, "review_claims");
    for (int i = 0; i < reviews.length(); i++) {
      JSONObject claim = reviews.optJSONObject(i);
      if (!session.p.getBoolean("shown" + claim.optString("id"), false)) {
        nextPopup = System.currentTimeMillis() + 5000;
        openReview(claim);
        return;
      }
    }
  }

  private void roster(LinearLayout p, JSONObject t) {
    TextView header = text("  " + t.optString("name"), 17, WHITE, true);
    GradientDrawable dot = bg(colour(t.optInt("colour")), 9, 0);
    dot.setBounds(0, 0, dp(16), dp(16));
    header.setCompoundDrawables(dot, null, null, null);
    add(p, header, 12);
    JSONArray players = array(t, "members");
    for (int k = 0; k < players.length(); k++) {
      JSONObject m = players.optJSONObject(k);
      add(
          p,
          text(
              (m.optBoolean("leader") ? "★ " : "")
                  + m.optString("name")
                  + (m.isNull("out")
                      ? (m.optBoolean("ready") ? " · GPS ready" : " · no recent GPS")
                      : " · " + m.optString("out")),
              14,
              MUTED,
              false),
          3);
    }
  }

  private void challengeVote(int team, int task, boolean yes) {
    try {
      roomAction(
          "challenges/decision",
          new JSONObject().put("team", team).put("challenge", task).put("accept", yes));
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void mapUpdate(JSONObject s) {
    if (map == null || !mapReady) return;
    try {
      JSONObject filtered =
          new JSONObject()
              .put("round", s.optInt("round"))
              .put("phase", s.optString("phase"))
              .put("mode", s.optString("mode"));
      for (String k : new String[] {"destination", "own_position", "zone"}) {
        JSONObject p = s.optJSONObject(k);
        if (p != null) filtered.put(k, p);
      }
      for (String k : new String[] {"runner_positions", "seeker_positions", "revealed_positions"}) {
        JSONArray positions = s.optJSONArray(k);
        if (positions != null) filtered.put(k, positions);
      }
      String data = filtered.toString();
      if (!data.equals(loadedMapKey)) {
        loadedMapKey = data;
        map.evaluateJavascript("updateGame(" + data + ")", null);
      }
    } catch (Exception ignored) {
    }
  }

  private boolean eligibleTarget(JSONObject s, JSONObject t) {
    String desired = s.optString("mode").equals("hide") ? "hider" : "runner";
    long serverNow =
        s.optLong("server_time") + Math.max(0, System.currentTimeMillis() - session.lastSuccess());
    return t != null
        && t.optString("role").equals(desired)
        && t.optLong("protected_until") <= serverNow
        && !t.optBoolean("pending");
  }

  private void capturePhoto() {
    JSONObject s = session.state();
    if (!s.optString("phase").equals("playing")
        || !s.optString("role").equals("seeker")
        || s.optJSONObject("pending_catch") != null
        || !GameService.running) {
      message("Catching is not available right now.");
      return;
    }
    java.util.ArrayList<Integer> ids = new java.util.ArrayList<>();
    java.util.ArrayList<String> names = new java.util.ArrayList<>();
    JSONArray ts = s.optJSONArray("teams");
    if (ts != null)
      for (int i = 0; i < ts.length(); i++) {
        JSONObject t = ts.optJSONObject(i);
        if (eligibleTarget(s, t)) {
          ids.add(i);
          names.add(t.optString("name"));
        }
      }
    if (ids.isEmpty()) {
      message("No eligible targets right now.");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("Which player or team did you find?")
        .setItems(
            names.toArray(new String[0]),
            (d, w) -> {
              int target = ids.get(w);
              new AlertDialog.Builder(this)
                  .setTitle("Photograph " + names.get(w) + "?")
                  .setMessage(
                      "Photograph only the consenting participant you found in person. All"
                          + " participating teams can review the photo. Any team can reject it;"
                          + " unanswered votes approve after five minutes.")
                  .setNegativeButton("Cancel", null)
                  .setPositiveButton("Open camera", (x, y) -> launchCamera(target))
                  .show();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void launchCamera(int target) {
    try {
      JSONObject s = session.state(), t = team(s, target);
      if (!s.optString("role").equals("seeker") || !eligibleTarget(s, t)) {
        message("This target is no longer available.");
        return;
      }
      captureTarget = target;
      captureSeekerEpoch = s.optInt("role_epoch", -1);
      captureTargetEpoch = t.optInt("role_epoch", -1);
      captureRoom = session.code();
      captureTime = System.currentTimeMillis();
      File f = new File(getCacheDir(), "catch.jpg");
      if (f.exists()) f.delete();
      Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
      intent.putExtra(MediaStore.EXTRA_OUTPUT, CatchPhotoProvider.URI);
      intent.setClipData(ClipData.newRawUri("Catch photo", CatchPhotoProvider.URI));
      intent.addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      startActivityForResult(intent, CAPTURE);
    } catch (Exception e) {
      error("Could not open camera: " + e.getMessage());
    }
  }

  private boolean validCapture(String room, int target, int seekerEpoch, int targetEpoch) {
    JSONObject s = session.state(), t = team(s, target);
    return session.joined()
        && room.equals(session.code())
        && s.optString("phase").equals("playing")
        && s.optString("role").equals("seeker")
        && s.optInt("role_epoch", -1) == seekerEpoch
        && t != null
        && t.optInt("role_epoch", -2) == targetEpoch
        && eligibleTarget(s, t);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request != CAPTURE) {
      if (result == RESULT_OK && data != null && data.getData() != null) {
        Uri uri = data.getData();
        if (request == IMPORT) importLobby(uri);
        else if (request == PDF) savePdf(uri);
        else if (request == PROOF) attachProof(uri);
      }
      return;
    }
    File file = new File(getCacheDir(), "catch.jpg");
    try {
      revokeUriPermission(
          CatchPhotoProvider.URI,
          Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    } catch (Exception ignored) {
    }
    if (result != RESULT_OK) {
      file.delete();
      return;
    }
    final int target = captureTarget,
        seekerEpoch = captureSeekerEpoch,
        targetEpoch = captureTargetEpoch;
    final String room = captureRoom;
    final long captured = System.currentTimeMillis();
    if (!validCapture(room, target, seekerEpoch, targetEpoch)) {
      file.delete();
      message("One of the selected teams changed roles. Take another catch photo.");
      return;
    }
    net.submit(
        () -> {
          try {
            Bitmap bitmap = loadPhoto(file, data);
            file.delete();
            byte[] image = compressPhoto(bitmap);
            ui.post(
                () ->
                    photoPreview(bitmap, image, room, target, seekerEpoch, targetEpoch, captured));
          } catch (Exception e) {
            file.delete();
            ui.post(() -> error("Unable to read camera photo. Please try again."));
          }
        });
  }

  private Bitmap loadPhoto(File file, Intent data) throws Exception {
    Bitmap bitmap = null;
    if (file.length() > 0) {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getAbsolutePath(), o);
      int sample = 1;
      while (Math.max(o.outWidth, o.outHeight) / sample > 1600) sample *= 2;
      o.inSampleSize = sample;
      o.inJustDecodeBounds = false;
      bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), o);
      if (bitmap != null) {
        try {
          ExifInterface exif = new ExifInterface(file.getAbsolutePath());
          int ori =
              exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
          int deg =
              ori == ExifInterface.ORIENTATION_ROTATE_90
                  ? 90
                  : ori == ExifInterface.ORIENTATION_ROTATE_180
                      ? 180
                      : ori == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
          if (deg != 0) {
            Matrix matrix = new Matrix();
            matrix.postRotate(deg);
            bitmap =
                Bitmap.createBitmap(
                    bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
          }
        } catch (Exception ignored) {
        }
      }
    }
    if (bitmap == null && data != null && data.getExtras() != null) {
      Object thumb = data.getExtras().get("data");
      if (thumb instanceof Bitmap) bitmap = (Bitmap) thumb;
    }
    if (bitmap == null) throw new IOException("No camera image");
    int max = Math.max(bitmap.getWidth(), bitmap.getHeight());
    if (max > 1000) {
      bitmap =
          Bitmap.createScaledBitmap(
              bitmap,
              Math.max(1, bitmap.getWidth() * 1000 / max),
              Math.max(1, bitmap.getHeight() * 1000 / max),
              true);
    }
    return bitmap;
  }

  private byte[] compressPhoto(Bitmap bitmap) throws IOException {
    for (int quality = 82; quality >= 32; quality -= 10) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= 215000)
        return out.toByteArray();
    }
    throw new IOException("Photo too large");
  }

  private void photoPreview(
      Bitmap bitmap,
      byte[] image,
      String room,
      int target,
      int seekerEpoch,
      int targetEpoch,
      long captured) {
    if (isFinishing() || !validCapture(room, target, seekerEpoch, targetEpoch)) {
      message("This catch is no longer current.");
      return;
    }
    ImageView iv = new ImageView(this);
    iv.setImageBitmap(bitmap);
    iv.setAdjustViewBounds(true);
    iv.setMaxHeight(dp(300));
    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
    new AlertDialog.Builder(this)
        .setTitle("Submit catch of " + teamName(session.state(), target) + "?")
        .setView(iv)
        .setNegativeButton("Discard", null)
        .setPositiveButton(
            "Submit",
            (d, w) -> {
              try {
                JSONObject payload =
                    new JSONObject()
                        .put("target", target)
                        .put("seeker_epoch", seekerEpoch)
                        .put("target_epoch", targetEpoch)
                        .put("captured_at", captured)
                        .put(
                            "photo",
                            android.util.Base64.encodeToString(image, android.util.Base64.NO_WRAP));
                roomAction("catch", payload);
              } catch (Exception e) {
                error(e.getMessage());
              }
            })
        .show();
  }

  private void reviewCatch(String id, boolean accept) {
    try {
      roomAction("catch/decision", new JSONObject().put("id", id).put("accept", accept));
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void roomAction(String endpoint, JSONObject data) {
    String code = session.code(), token = session.token(), base = session.base();
    if (!GameService.running && endpoint.equals("catch")) {
      message("Enable GPS first.");
      return;
    }
    action(
        () -> Api.call(base, "POST", "/rooms/" + code + "/" + endpoint, token, data),
        r -> {
          session.save(token, r);
          showGame();
        });
  }

  private void pollState() {
    JSONObject s = session.state();
    String phase = s.optString("phase");
    if (phase.equals("finished") || phase.equals("cancelled")) return;
    polling = true;
    String code = session.code(), token = session.token(), base = session.base();
    net.submit(
        () -> {
          try {
            JSONObject r = Api.call(base, "GET", "/rooms/" + code + "/state", token, null);
            session.save(token, r);
          } catch (Exception e) {
            if (session.token().equals(token)) session.error(e.getMessage());
          } finally {
            ui.post(() -> polling = false);
          }
        });
  }

  private void toggleTracking() {
    if (GameService.running) return;
    new AlertDialog.Builder(this)
        .setTitle("Enable location sharing?")
        .setMessage(
            "This phone sends precise location to your private game server while the service is"
                + " running, including when the screen is locked. Tag seekers receive unprotected"
                + " runner locations and, if enabled, other seekers. Hide & Seek may reveal hiders"
                + " who remain outside the zone. All teams can review catch photos. Tracking is"
                + " required during play. A 10-minute GPS gap or more than 5 minutes over 20 m from"
                + " the leader eliminates you. Evidence is visible to all players and can be saved"
                + " as a PDF. Location data is removed when the game ends or expires.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Enable", (d, w) -> permission())
        .show();
  }

  private void permission() {
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(
          new String[] {
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
          },
          100);
      return;
    }
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 101);
      return;
    }
    startTracking();
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(request, permissions, results);
    if (request == 100) {
      if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
          == PackageManager.PERMISSION_GRANTED) permission();
      else message("Precise location is required. Enable it in Android Settings.");
    } else if (request == 101) startTracking();
  }

  private void startTracking() {
    try {
      startForegroundService(new Intent(this, GameService.class));
      message("Starting GPS service…");
    } catch (Exception e) {
      error("Cannot start tracking: " + e.getMessage());
    }
  }

  private void leave(boolean local) {
    String base = session.base(), code = session.code(), token = session.token();
    new File(getCacheDir(), "catch.jpg").delete();
    if (local) {
      stopService(new Intent(this, GameService.class));
      session.clear();
      tab = "game";
      serverReady = false;
      home();
      return;
    }
    action(
        () -> Api.call(base, "POST", "/rooms/" + code + "/leave", token, null),
        r -> {
          stopService(new Intent(this, GameService.class));
          session.clear();
          tab = "game";
          serverReady = false;
          home();
        });
  }

  @Override
  public void onBackPressed() {
    if (session.joined()) {
      if (!tab.equals("game")) {
        tab = "game";
        showGame();
      } else message("Use Leave game to exit, or Home to keep tracking.");
      return;
    }
    if (!screen.equals("home")) home();
    else super.onBackPressed();
  }
}
