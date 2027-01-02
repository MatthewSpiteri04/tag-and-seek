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
  private static final int CAPTURE = 302, CHEESE_CAMERA = 303;
  private static final String[] MODES = {"bus", "metro", "tram", "train"};
  private Session session;
  private LinearLayout root, body;
  private ScrollView scroll;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ExecutorService net = Executors.newSingleThreadExecutor();
  private String screen = "", gameKey = "", loadedMapKey = "", tab = "game", auxKey = "";
  private LinearLayout aux;
  private TextView endText;
  private Button reviewButton;
  private boolean updatesExpanded;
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
      cameraCurse = b.getString("cameraCurse", "");
      cameraRoom = b.getString("cameraRoom", "");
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
    b.putString("cameraCurse", cameraCurse);
    b.putString("cameraRoom", cameraRoom);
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
    if (cheeseDialog != null) cheeseDialog.dismiss();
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
    d.setCornerRadius(dp(Math.min(radius, 2)));
    if (border != 0) d.setStroke(dp(1), border);
    return d;
  }

  private TextView text(String s, int size, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setGravity(Gravity.START);
    t.setTypeface(getResources().getFont(R.font.game_text), bold ? Typeface.BOLD : Typeface.NORMAL);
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
    l.setBackground(new PixelFrame(dp(2), PANEL, LINE, false));
    return l;
  }

  private LinearLayout base(String s) {
    destroyMap();
    screen = s;
    setupTabs = null;
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(BG);
    root.setPadding(dp(18), dp(12), dp(18), 0);
    setContentView(root);
    LinearLayout h = new LinearLayout(this);
    h.setGravity(Gravity.CENTER_VERTICAL);
    h.addView(text("Pixelbound", 23, TEAL, true));
    TextView accent = text("▪ ▪ ▪", 20, AMBER, true);
    LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, -2, 1);
    accent.setGravity(Gravity.END);
    if ("game".equals(s) || "create".equals(s)) accent.setVisibility(View.INVISIBLE);
    h.addView(accent, ap);
    if (!"home".equals(s)) add(root, h, 0);
    scroll = new ScrollView(this);
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(0, 0, 0, dp(22));
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    msg = text("", 14, RED, false);
    msg.setVisibility(View.GONE);
    add(body, msg, 12);
    return h;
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
    e.setTypeface(getResources().getFont(R.font.game_text));
    e.setText(value);
    add(l, e, 7);
    return e;
  }

  private Button btn(LinearLayout l, String s, boolean primary, Runnable action) {
    Button b = new Button(this) {
      @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : .38f);
      }
    };
    b.setText(s);
    b.setAllCaps(false);
    b.setTextSize(18);
    b.setTypeface(getResources().getFont(R.font.game_text), Typeface.BOLD);
    b.setTextColor(primary ? BG : WHITE);
    b.setStateListAnimator(null);
    b.setBackground(new PixelFrame(dp(2), primary ? TEAL : 0xff46306f,
        primary ? 0xffa4fff7 : 0xffab8aea, true));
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
  private LinearLayout lobbyMenu, connecting;
  private boolean checkingServer = false, serverReady = false;
  private long nextHealth = 0, healthStarted = 0;

  private void home() {
    base("home");
    serverReady = false;
    scroll.setFillViewport(true);
    body.setGravity(Gravity.CENTER_VERTICAL);
    serverInput = Api.DEFAULT_BASE;
    session.saveBase(serverInput);
    TextView logo = text("Pixelbound", 52, TEAL, true);
    logo.setGravity(Gravity.CENTER);
    logo.setSingleLine();
    logo.setAutoSizeTextTypeUniformWithConfiguration(20, 52, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    logo.setShadowLayer(1, 0, dp(4), 0xff6452bd);
    add(body, logo, 32);
    View skyline = new View(this);
    skyline.setBackgroundResource(R.drawable.skyline);
    skyline.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    LinearLayout.LayoutParams skylineParams = new LinearLayout.LayoutParams(-1, dp(104));
    skylineParams.topMargin = dp(8);
    body.addView(skyline, skylineParams);
    lobbyMenu = panel();
    lobbyMenu.setVisibility(View.GONE);
    add(body, lobbyMenu, 0);
    btn(lobbyMenu, "Create a lobby", true, () -> openWhenReady(true));
    btn(lobbyMenu, "Join a lobby", false, () -> openWhenReady(false));
    connecting = panel();
    connecting.setGravity(Gravity.CENTER);
    connecting.setMinimumHeight(dp(200));
    add(body, connecting, 0);
    ProgressBar spinner = new ProgressBar(this);
    spinner.setIndeterminate(true);
    connecting.addView(spinner, new LinearLayout.LayoutParams(dp(40), dp(40)));
    serverStatus = text("Connecting to server…", 17, WHITE, true);
    serverStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    serverStatus.setGravity(Gravity.CENTER);
    add(connecting, serverStatus, 16);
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
                    connecting.setVisibility(View.GONE);
                    lobbyMenu.setVisibility(View.VISIBLE);
                  }
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  checkingServer = false;
                  serverReady = false;
                  if (screen.equals("home")) {
                    lobbyMenu.setVisibility(View.GONE);
                    connecting.setVisibility(View.VISIBLE);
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

  private JSONArray cardCatalog = new JSONArray();

  private void openWhenReady(boolean create) {
    if (serverReady) {
      action(
          () -> Api.checkHealth(serverInput, create),
          r -> {
            if (create) {
              cardCatalog = array(r, "cards");
              modeScreen();
            } else joinScreen();
          });
      return;
    }
    checkServer();
    message("Waiting for the game server to start. Try again when connected.");
  }

  private void modeScreen() {
    base("modes");
    title("Choose a game mode", "");
    btn(body, "Tag", true, () -> groupScreen(false));
    btn(body, "Hide & Seek", true, () -> groupScreen(true));
    btn(body, "Import lobby from JSON", false, () -> openDocument(IMPORT, "*/*"));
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
        "2 to 32 teams");
    LinearLayout group = panel();
    add(body, group, 14);
    label(group, hide ? "Starting hider teams" : "Starting runner teams");
    EditText active = input(group, "1", "1", InputType.TYPE_CLASS_NUMBER);
    label(group, "Starting seeker teams");
    EditText seekers = input(group, "2", "2", InputType.TYPE_CLASS_NUMBER);
    CheckBox manual = new CheckBox(this);
    manual.setTypeface(getResources().getFont(R.font.game_text));
    manual.setText("Choose starting roles manually");
    manual.setTextColor(WHITE);
    add(group, manual, 14);
    RadioGroup rules = new RadioGroup(this);
    rules.setOrientation(RadioGroup.VERTICAL);
    RadioButton eliminate = new RadioButton(this);
    eliminate.setTypeface(getResources().getFont(R.font.game_text));
    eliminate.setText("Eliminate caught hiders");
    eliminate.setTextColor(WHITE);
    eliminate.setId(View.generateViewId());
    rules.addView(eliminate);
    RadioButton convert = new RadioButton(this);
    convert.setTypeface(getResources().getFont(R.font.game_text));
    convert.setText("Convert caught hiders into seekers");
    convert.setTextColor(WHITE);
    convert.setId(View.generateViewId());
    rules.addView(convert);
    rules.check(eliminate.getId());
    if (hide) {
      label(group, "When a hider is caught");
      add(group, rules, 4);
    }
    btn(
        body,
        "Continue",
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
    c.setTypeface(getResources().getFont(R.font.game_text));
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

    CatalogRow(LinearLayout parent, java.util.ArrayList<CatalogRow> rows) {
      p = panel();
      add(parent, p, 10);
      add(p, text("Custom challenge", 18, TEAL, true), 0);
      label(p, "Name");
      name = input(p, "Name", "", InputType.TYPE_CLASS_TEXT);
      label(p, "Unique type key");
      type = input(p, "e.g. photo_task", "", InputType.TYPE_CLASS_TEXT);
      label(p, "Rules / instructions");
      description = input(p, "What participants must do", "", InputType.TYPE_CLASS_TEXT);
      description.setSingleLine(false);
      description.setMinLines(2);
      label(p, "Token reward");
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
              .put("reward", integer(amount));
      return j;
    }
  }

  // Keep the same input views alive across tabs, including map points and custom rows.
  private final class SetupTabs {
    final java.util.LinkedHashMap<String, LinearLayout> pages = new java.util.LinkedHashMap<>();
    final java.util.Map<String, ImageButton> buttons = new java.util.HashMap<>();
    final String[] names;
    int selected;

    SetupTabs(boolean hide) {
      names = hide ? new String[]{"Game", "Teams", "Zone", "Scoring", "Transport", "Cards", "Tokens"}
                   : new String[]{"Game", "Teams", "Scoring", "Transport", "Cards", "Tokens"};
      LinearLayout row = new LinearLayout(MainActivity.this);
      row.setGravity(Gravity.BOTTOM);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
      lp.topMargin = dp(12);
      if (hide) root.setPadding(dp(8), dp(12), dp(8), 0);
      root.addView(row, 1, lp);
      scroll.setBackgroundColor(PANEL);
      body.setPadding(dp(15), 0, dp(15), dp(20));
      for (String name : names) {
        int icon;
        switch (name) {
          case "Game": icon = R.drawable.tab_game; break;
          case "Teams": icon = R.drawable.tab_teams; break;
          case "Zone": icon = R.drawable.tab_zone; break;
          case "Scoring": icon = R.drawable.tab_scoring; break;
          case "Transport": icon = R.drawable.tab_transport; break;
          case "Cards": icon = R.drawable.tab_cards; break;
          default: icon = R.drawable.tab_tokens;
        }
        buttons.put(name, folderTab(row, name, icon, false, () -> show(name)));
        LinearLayout page = new LinearLayout(MainActivity.this);
        page.setOrientation(LinearLayout.VERTICAL);
        add(page, text(name, 23, TEAL, true), 16);
        pages.put(name, page);
        add(body, page, 0);
      }
    }

    void show(String name) {
      View focused = getCurrentFocus();
      if (focused != null) {
        focused.clearFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class)
            .hideSoftInputFromWindow(focused.getWindowToken(), 0);
      }
      for (int i = 0; i < names.length; i++) {
        boolean on = names[i].equals(name);
        if (on) selected = i;
        pages.get(names[i]).setVisibility(on ? View.VISIBLE : View.GONE);
        styleFolderTab(buttons.get(names[i]), on);
      }
      msg.setVisibility(View.GONE);
      scroll.scrollTo(0, 0);
    }

    void navigation(boolean hide) {
      for (int i = 0; i < names.length; i++) {
        final int index = i;
        LinearLayout page = pages.get(names[i]);
        if (i + 1 < names.length)
          btn(page, "Next", true, () -> show(names[index + 1]));
        btn(page, i > 0 ? "Previous" : "Back to team count", false, () -> {
          if (index > 0) show(names[index - 1]);
          else groupScreen(hide);
        });
      }
      show(names[0]);
    }
  }

  private final class CardSettings {
    final java.util.Map<String, CheckBox> switches = new java.util.LinkedHashMap<>();

    CardSettings(LinearLayout page, boolean hide) {
      if (cardCatalog.length() == 0) {
        add(page, text("Card settings require the updated server.", 14, AMBER, false), 10);
        return;
      }
      String mode = hide ? "hide" : "tag";
      String[] groups = {"bonus", "curse", "task curse"};
      String[] titles = {"Bonuses", "Curses", "Tasks"};
      LinearLayout strip = new LinearLayout(MainActivity.this);
      add(page, strip, 10);
      LinearLayout[] lists = new LinearLayout[3];
      Button[] tabs = new Button[3];
      for (int i = 0; i < groups.length; i++) {
        final int index = i;
        LinearLayout list = new LinearLayout(MainActivity.this);
        list.setOrientation(LinearLayout.VERTICAL);
        lists[i] = list;
        add(page, list, 8);
        Button tab = new Button(MainActivity.this);
        tabs[i] = tab;
        tab.setText(titles[i]);
        tab.setTypeface(getResources().getFont(R.font.game_text), Typeface.BOLD);
        tab.setTextSize(13);
        tab.setPadding(0, 0, 0, 0);
        tab.setAllCaps(false);
        strip.addView(tab, new LinearLayout.LayoutParams(0, dp(46), 1));
        tab.setOnClickListener(v -> {
          for (int j = 0; j < lists.length; j++) {
            boolean on = index == j;
            lists[j].setVisibility(on ? View.VISIBLE : View.GONE);
            tabs[j].setSelected(on);
            tabs[j].setTextColor(on ? BG : WHITE);
            tabs[j].setBackground(bg(on ? TEAL : PANEL, 10, on ? 0 : LINE));
          }
        });
        String hint = i == 0 ? "Spins need an eligible Epic or Legendary prize."
            : i == 1 ? "Draw two random cards and keep one."
            : "Tasks require Herculean Task. Turn all off to exclude it.";
        add(list, text(hint, 14, MUTED, false), 6);
        java.util.ArrayList<CheckBox> boxes = new java.util.ArrayList<>();
        LinearLayout bulk = new LinearLayout(MainActivity.this);
        add(list, bulk, 8);
        for (boolean enable : new boolean[]{true, false}) {
          Button b = btn(bulk, enable ? "Select all" : "Clear all", false,
              () -> { for (CheckBox box : boxes) box.setChecked(enable); });
          b.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        for (int j = 0; j < cardCatalog.length(); j++) {
          JSONObject card = cardCatalog.optJSONObject(j);
          String role = card.optString(mode);
          if (!groups[i].equals(card.optString("kind")) || role.equals("unavailable")) continue;
          String name = card.optString("name");
          CheckBox box = check(list, name, true);
          box.setMinHeight(dp(40));
          box.setTooltipText(card.optString("description"));
          boxes.add(box);
          switches.put(name, box);
          String note = i == 2 ? card.optString("description")
              : card.optString("rarity").toUpperCase(Locale.ROOT) + " / "
                  + (role.equals("any") ? "Any role" : role);
          TextView detail = text(note, 13, MUTED, false);
          detail.setPadding(dp(32), 0, 0, 0);
          add(list, detail, 0);
        }
      }
      tabs[0].performClick();
    }

    JSONArray disabled() {
      JSONArray result = new JSONArray();
      for (String name : switches.keySet())
        if (!switches.get(name).isChecked()) result.put(name);
      return result;
    }
  }

  private SetupTabs setupTabs;

  private void createScreen(
      boolean hide, int active, int seekers, String hideAction, boolean manual) {
    LinearLayout header = base("create");
    header.addView(text(hide ? "Hide & Seek" : "Tag", 15, MUTED, true));
    int total = active + seekers;
    String labelRole = hide ? "Hider" : "Runner";
    SetupTabs tabs = new SetupTabs(hide);
    setupTabs = tabs;
    LinearLayout game = tabs.pages.get("Game"), teamsPage = tabs.pages.get("Teams");
    label(game, "Your player name");
    EditText hostName = input(game, "Name", "Host", InputType.TYPE_CLASS_TEXT);
    LinearLayout timings = game;
    DateValue end =
        new DateValue(timings, "Game ends at", System.currentTimeMillis() + 2 * 3600000L);
    DurationValue delay = new DurationValue(timings, "Initial grace / head start", 300);
    CheckBox logs = check(timings, "Public activity log", false);
    CheckBox shareDestinations = hide ? null : check(timings, "Show all team destinations", false);
    CheckBox seekerVisible = hide ? null : check(timings, "Seekers can see other seekers", false);
    LinearLayout scoring = tabs.pages.get("Scoring");
    CheckBox catchOn = check(scoring, "Confirmed catches", true);
    LinearLayout catchOnBox = options(scoring, catchOn);
    label(catchOnBox, "Points per catch");
    EditText catchPoints = input(catchOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
    CheckBox timeOn = check(scoring, hide ? "Time as hider" : "Time as runner", false);
    LinearLayout timeOnBox = options(scoring, timeOn);
    label(timeOnBox, "Points per interval");
    EditText timePoints = input(timeOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
    DurationValue interval = new DurationValue(timeOnBox, "Time interval", 60);
    CheckBox distOn =
        hide ? null : check(scoring, "Distance remaining at game end", false);
    EditText distMax = null, distStep = null, distDeduct = null;
    if (!hide) {
      LinearLayout distOnBox = options(scoring, distOn);
      label(distOnBox, "Maximum distance points");
      distMax = input(distOnBox, "100", "100", InputType.TYPE_CLASS_NUMBER);
      label(distOnBox, "Distance interval (metres)");
      distStep = input(distOnBox, "100", "100", InputType.TYPE_CLASS_NUMBER);
      label(distOnBox, "Points deducted per started interval remaining");
      distDeduct = input(distOnBox, "1", "1", InputType.TYPE_CLASS_NUMBER);
    }
    final EditText dMax = distMax, dStep = distStep, dDeduct = distDeduct;
    final EditText[] center;
    final EditText radiusStart;
    final DurationValue reveal, remove;
    java.util.ArrayList<StageRow> stages = new java.util.ArrayList<>();
    if (hide) {
      LinearLayout z = tabs.pages.get("Zone");
      center = coords(z);
      label(z, "Initial radius (metres)");
      radiusStart = input(z, "1500", "1500", InputType.TYPE_CLASS_NUMBER);
      reveal = new DurationValue(z, "Reveal after time outside", 30);
      remove = new DurationValue(z, "Remove or convert after", 120);
      add(z, text("Grace periods pause catches and outside timers.", 13, MUTED, false), 8);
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
    add(teamsPage, text(active + (hide ? " hider" : " runner") + (active == 1 ? "" : "s")
        + " / " + seekers + (seekers == 1 ? " seeker" : " seekers"), 14, MUTED, false), 4);
    for (int i = 0; i < total; i++) {
      LinearLayout p = panel();
      add(teamsPage, p, 12);
      add(p, text("Team " + (i + 1), 19, WHITE, true), 0);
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
    CardSettings cards = new CardSettings(tabs.pages.get("Cards"), hide);
    LinearLayout currency = tabs.pages.get("Tokens");
    label(currency, "Starting tokens per team");
    EditText tokens = input(currency, "0", "0", InputType.TYPE_CLASS_NUMBER);
    LinearLayout transport = tabs.pages.get("Transport");
    add(transport, text("Golden Tickets cover all modes.", 14, MUTED, false), 6);
    LinearLayout labels = new LinearLayout(this);
    add(transport, labels, 18);
    for (String title : new String[]{"Standard tickets", "Tokens / min"})
      labels.addView(text(title, 14, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
    EditText[] prices = new EditText[MODES.length];
    CheckBox[] enabledModes = new CheckBox[MODES.length];
    for (int i = 0; i < MODES.length; i++) {
      String mode = MODES[i];
      LinearLayout row = new LinearLayout(this);
      row.setGravity(Gravity.CENTER_VERTICAL);
      add(transport, row, 10);
      String modeName = mode.substring(0, 1).toUpperCase(Locale.ROOT) + mode.substring(1);
      CheckBox toggle = check(row, modeName, true);
      enabledModes[i] = toggle;
      toggle.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1));
      EditText price = input(row, "0.00", mode.equals("train") ? "0.30" : "0.15",
          InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
      price.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1));
      price.setContentDescription(modeName + " tokens per minute");
      price.setSelectAllOnFocus(true);
      prices[i] = price;
      toggle.setOnCheckedChangeListener((v, on) -> {
        price.setEnabled(on);
        price.setAlpha(on ? 1f : .38f);
      });
    }
    add(currency, text("Team cards", 17, TEAL, true), 14);
    label(currency, "Spin cost");
    EditText spinPrice = input(currency, "5", "5", InputType.TYPE_CLASS_NUMBER);
    label(currency, "Two-card draw cost");
    EditText drawPrice = input(currency, "5", "5", InputType.TYPE_CLASS_NUMBER);
    java.util.ArrayList<CatalogRow> challenges = new java.util.ArrayList<>();
    LinearLayout challengeList = new LinearLayout(this);
    challengeList.setOrientation(LinearLayout.VERTICAL);
    add(currency, challengeList, 5);
    btn(
        currency,
        "+ Add challenge",
        false,
        () -> {
          if (challenges.size() < 24)
            challenges.add(new CatalogRow(challengeList, challenges));
          else message("Maximum 24 challenges.");
        });
    btn(
        tabs.pages.get("Tokens"),
        "Create private lobby",
        true,
        () -> {
          try {
            JSONArray a = new JSONArray(),
                assigned = new JSONArray(),
                tasks = new JSONArray(),
                stageData = new JSONArray();
            for (int i = 0; i < total; i++) {
              if (names[i].getText().toString().trim().isEmpty() || (!hide &&
                  (destinations[i].getText().toString().trim().isEmpty()
                   || goals[i][0].length() == 0 || goals[i][1].length() == 0))) {
                tabs.show("Teams");
                error("Complete the name and any destination details for team " + (i + 1) + ".");
                return;
              }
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
              tabs.show("Teams");
              error(
                  "Select exactly "
                      + active
                      + " starting "
                      + labelRole.toLowerCase(Locale.ROOT)
                      + "(s).");
              return;
            }
            if (end.value <= System.currentTimeMillis() + delay.value * 1000L) {
              tabs.show("Game");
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
            JSONObject ticketRates = new JSONObject();
            for (int i = 0; i < MODES.length; i++) {
              if (!enabledModes[i].isChecked()) continue;
              String rate = prices[i].getText().toString().trim().replace(',', '.');
              if (!rate.matches("[0-9]+([.][0-9]{1,2})?") || Double.parseDouble(rate) > 100000) {
                tabs.show("Transport");
                error("Enter a " + MODES[i] + " rate from 0 to 100000 with up to two decimals.");
                return;
              }
              ticketRates.put(MODES[i], Double.parseDouble(rate));
            }
            for (CatalogRow row : challenges) tasks.put(row.json());
            JSONObject payload =
                new JSONObject()
                    .put("player", hostName.getText().toString().trim())
                    .put("public_logs", logs.isChecked())
                    .put("mode", hide ? "hide" : "tag")
                    .put("teams", a)
                    .put("active_count", active)
                    .put("seeker_count", seekers)
                    .put("hide_action", hideAction)
                    .put("head_start_seconds", delay.value)
                    .put("ends_at", end.value)
                    .put("share_destinations", !hide && shareDestinations.isChecked())
                    .put("seekers_visible", !hide && seekerVisible.isChecked())
                    .put("scoring", score)
                    .put("starting_tokens", integer(tokens))
                    .put("ticket_rates", ticketRates)
                    .put("spin_price", integer(spinPrice))
                    .put("draw_price", integer(drawPrice))
                    .put("challenges", tasks);
            if (cardCatalog.length() > 0) payload.put("disabled_cards", cards.disabled());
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
    tabs.navigation(hide);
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
        .setUserAgentString("Pixelbound/0.1.0 Android (OpenStreetMap interactive viewer)");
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

  private void iconButton(LinearLayout row, int icon, String label, int tint, Runnable action) {
    ImageButton button = new ImageButton(this);
    button.setImageResource(icon);
    button.setColorFilter(tint);
    button.setContentDescription(label);
    button.setTooltipText(label);
    android.util.TypedValue ripple = new android.util.TypedValue();
    getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
    button.setBackgroundResource(ripple.resourceId);
    button.setOnClickListener(v -> action.run());
    row.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
  }

  private void openDestination() {
    JSONObject d = session.state().optJSONObject("destination");
    if (d == null) {
      message("Your destination is unavailable.");
      return;
    }
    Uri url = Uri.parse("https://www.google.com/maps/search/").buildUpon()
        .appendQueryParameter("api", "1")
        .appendQueryParameter("query", d.optDouble("lat") + "," + d.optDouble("lon"))
        .build();
    try {
      startActivity(new Intent(Intent.ACTION_VIEW, url));
    } catch (ActivityNotFoundException e) {
      message("Install Google Maps or a browser to open the destination.");
    }
  }

  private void tabButton(LinearLayout row, String name, String key) {
    int icon =
        key.equals("game")
            ? android.R.drawable.ic_menu_mylocation
            : key.equals("scores")
                ? android.R.drawable.ic_menu_sort_by_size
                : key.equals("updates")
                    ? android.R.drawable.ic_dialog_email
                    : key.equals("tokens")
                        ? android.R.drawable.ic_menu_agenda
                        : android.R.drawable.ic_menu_save;
    folderTab(row, name, icon, tab.equals(key), () -> {
      updatesExpanded = false;
      tab = key;
      showGame();
    });
  }

  private ImageButton folderTab(LinearLayout row, String name, int icon,
      boolean selected, Runnable action) {
    ImageButton b = new ImageButton(this);
    b.setImageResource(icon);
    b.setContentDescription(name);
    b.setTooltipText(name);
    b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    b.setPadding(dp(6), dp(6), dp(6), dp(6));
    b.setOnClickListener(v -> action.run());
    styleFolderTab(b, selected);
    row.addView(b);
    return b;
  }

  private void styleFolderTab(ImageButton b, boolean selected) {
    b.setSelected(selected);
    b.setColorFilter(selected ? TEAL : MUTED);
    GradientDrawable shape = bg(selected ? PANEL : 0xff211634, 0, 0);
    float r = dp(12);
    shape.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    b.setBackground(shape);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(selected ? 54 : 48), 1);
    lp.setMargins(dp(1), selected ? 0 : dp(6), dp(1), 0);
    b.setLayoutParams(lp);
  }

  private void showGame() {
    JSONObject s = session.state();
    LinearLayout header = base("game");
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
    tabButton(row, "Shop", "tokens");
    tabButton(row, "Inventory", "inventory");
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
    iconButton(
        header, R.drawable.ic_exit,
        end ? "Return to home" : "Leave game",
        RED,
        () ->
            new AlertDialog.Builder(this)
                .setTitle(end ? "Return to home?" : "Leave this game?")
                .setMessage(
                    end
                        ? "Clear the local game session."
                        : inactive || ending
                            ? "Leave this device's game view."
                            : phase.equals("lobby")
                                ? "Leave the lobby? If you are the only host, the lobby closes."
                                : "Withdraw permanently? Your team is out if nobody remains. "
                                    + "To reconnect later, close the app without leaving.")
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
                updatesExpanded = true;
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
      LinearLayout tools = new LinearLayout(this);
      tools.setGravity(Gravity.CENTER_VERTICAL);
      tools.addView(text(hide ? "Play zone" : "Live map", 20, WHITE, true),
          new LinearLayout.LayoutParams(0, -2, 1));
      iconButton(tools, R.drawable.ic_fit, "Fit map to markers", TEAL, () -> {
        if (mapReady) map.evaluateJavascript("fitGame()", null);
      });
      if (!hide)
        iconButton(tools, R.drawable.ic_pin, "Open your finish in Google Maps", TEAL,
            this::openDestination);
      add(mapPanel, tools, 0);
      map = new WebView(this);
      map.setBackgroundColor(0xff24173D);
      map.getSettings().setJavaScriptEnabled(true);
      map.getSettings().setAllowFileAccess(true);
      map.getSettings().setAllowContentAccess(false);
      map.getSettings()
          .setUserAgentString("Pixelbound/0.1.0 Android (interactive OpenStreetMap viewer)");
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
      positionText = text("", 14, MUTED, false);
      add(mapPanel, positionText, 7);
      goalText = text("", 16, WHITE, true);
      add(mapPanel, goalText, 10);
    }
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
    JSONObject economy = s.optJSONObject("economy");
    String ride = "";
    if (economy != null && economy.has("tickets")) {
      String mode = economy.optString("transport");
      JSONObject ticket = economy.optJSONObject("tickets").optJSONObject(mode);
      if (!mode.equals("walk")) {
        JSONObject timers = economy.optJSONObject("timers");
        long left = Math.max(ticket == null ? 0 : ticket.optLong("until"),
            timers == null ? 0 : timers.optLong("Golden Ticket")) - serverNow;
        ride = left > 0 ? " | " + (mode.equals("golden ticket") ? "Golden Ticket" : mode) + " " + time((left + 999) / 1000) : " | Ticket expired";
      }
    }
    connection.setText(
        (online ? "● Connected" : "● Server may be starting / reconnecting…")
            + "  ·  "
            + (GameService.running ? "GPS service active" : "GPS service off") + ride);
    if (s.optBoolean("seeker_nearby")) connection.append("\nSixth Sense: seeker within 200 m");
    connection.setTextColor(s.optBoolean("seeker_nearby") ? RED : online ? TEAL : AMBER);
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
                + (m.isNull("out") ? (m.optBoolean("offline") ? " (offline)  " : m.optBoolean("ready") ? " ✓  " : " …  ") : " ×  "));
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
      subrole.setText("The lobby closed before play started.");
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
          txt += " to " + z.optInt("target_radius_m") + " m";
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
              ? "GPS on. Stay within 20 m of your leader. 5 minutes away eliminates you."
              : "GPS sharing is off. Enable it before playing.");
      if (s.optLong("away_since") > 0)
        gpsText.append(
            "\nReturn to leader in " + time((s.optLong("away_since") + 300000 - serverNow) / 1000));
      if (s.optLong("last_gps") > 0 && serverNow - s.optLong("last_gps") > 45000)
        gpsText.append("\nWaiting for GPS. Play resumes automatically with a fresh fix.");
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

  private String travelLabel(JSONObject travel, boolean connected) {
    String mode = travel.optString("mode", "walk");
    String vehicle = mode.equals("walk") ? "On foot" : mode.equals("golden ticket") ? "Golden Ticket"
        : mode.substring(0, 1).toUpperCase(Locale.ROOT) + mode.substring(1);
    if (!connected) return "Reconnecting / last selection: " + vehicle;
    switch (travel.optString("state")) {
      case "moving": return "Moving / " + vehicle;
      case "stationary": return "Stationary / " + vehicle;
      case "offline":
      case "signal_lost":
        String state = travel.optString("state").equals("offline") ? "Offline" : "No GPS";
        long last = travel.optLong("last_at");
        return state + " / " + vehicle + (last == 0 ? "" : " / last fix "
            + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new java.util.Date(last)));
      default: return "Checking movement / " + vehicle;
    }
  }

  private void showMovementFlags(JSONArray flags) {
    StringBuilder history = new StringBuilder("GPS estimates only. No automatic penalties.");
    for (int i = flags.length() - 1; i >= 0; i--) {
      JSONObject flag = flags.optJSONObject(i);
      history.append("\n\n").append(clock(flag.optLong("time"))).append("\n").append(flag.optString("text"));
    }
    new AlertDialog.Builder(this).setTitle("Movement review").setMessage(history)
        .setPositiveButton("Close", null).show();
  }

  private void updateAux(JSONObject s) {
    if (aux == null) return;
    JSONArray flags = array(s.optJSONObject("economy"), "movement_flags");
    boolean connected = System.currentTimeMillis() - session.lastSuccess() < 15000;
    String key =
        tab.equals("scores")
            ? array(s, "teams").toString() + array(s, "winning_teams").toString() + connected
                : tab.equals("updates")
                    ? flags.toString() + array(s, "review_claims").toString()
                        + ":"
                        + s.optInt("revision")
                        + ":"
                        + s.optInt("update_count")
                        + ":"
                        + (s.optBoolean("public_logs") ? array(s, "logs").toString() : "")
                    : s.optJSONObject("economy") == null
                        ? ""
                        : s.optJSONObject("economy").toString() + s.optString("phase") + s.optString("role");
    if (key.equals(auxKey) && aux.getChildCount() > 0) return;
    auxKey = key;
    aux.removeAllViews();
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
        JSONObject travel = t.optJSONObject("travel");
        if (travel != null) {
          String state = travel.optString("state");
          int color = !connected || state.equals("offline") || state.equals("signal_lost")
              ? AMBER : state.equals("moving") ? TEAL : WHITE;
          add(p, text(travelLabel(travel, connected), 15, color, true), 6);
        }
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
      LinearLayout preview = panel();
      add(aux, preview, 0);
      JSONObject latest = s.optJSONObject("latest_update");
      add(preview, text("Updates", 23, WHITE, true), 0);
      String summary = "No submissions yet.";
      if (latest != null) {
        String title = latest.optString("kind").equals("catch")
            ? "Catch against " + teamName(s, latest.optInt("target"))
            : latest.optString("name") + " (+" + latest.optInt("reward") + " tokens)";
        summary = clock(latest.optLong("time")) + "  " + latest.optString("player")
            + " (" + teamName(s, latest.optInt("team")) + ")\n" + title
            + " - " + latest.optString("status");
      }
      add(preview, text(summary, 16, WHITE, false), 10);
      Runnable toggle = () -> {
        updatesExpanded = !updatesExpanded;
        auxKey = "";
        updateAux(session.state());
      };
      preview.setOnClickListener(v -> toggle.run());
      btn(
          preview,
          updatesExpanded ? "Hide updates" : "View all updates (" + s.optInt("update_count") + ")",
          false,
          toggle);
      if (s.optBoolean("host") && flags.length() > 0)
        btn(aux, "Movement flags (" + flags.length() + ")", false, () -> showMovementFlags(flags));
      if (updatesExpanded) renderUpdateHistory(s);
      if (s.optBoolean("public_logs")) {
        add(aux, text("Activity log", 20, TEAL, true), 18);
        renderLogs(aux, s);
      }
      return;
    }
    renderEconomy(s);
  }

  private void renderUpdateHistory(JSONObject s) {
    JSONArray claims = array(s, "review_claims");
    if (claims.length() > 0) {
      add(aux, text("Pending catches", 20, TEAL, true), 18);
      add(aux, text("The first approval or rejection from another team decides the catch. No response within five minutes "
          + "means automatic approval.", 14, MUTED, false), 7);
    }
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
              "Awaiting one review. Auto-approval at "
                  + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                      .format(new java.util.Date(p.optLong("expires_at"))),
              14,
              MUTED,
              false),
          7);
      boolean vote = p.optBoolean("can_vote") && p.optInt("submitted_by") != s.optInt("team");
      btn(
          c,
          vote ? "View & vote" : "View photo",
          vote,
          () -> openReview(p));
    }
    add(aux, text("Game evidence", 20, TEAL, true), 18);
    LinearLayout history = new LinearLayout(this);
    history.setOrientation(LinearLayout.VERTICAL);
    add(aux, history, 0);
    if (s.optInt("update_count") > 0) loadUpdates(history, s, 2000);
    else add(history, text("No submissions yet.", 15, MUTED, false), 8);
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
    if (!pendingReview(session.state(), id)) return;
    boolean vote = p.optBoolean("can_vote") && p.optInt("submitted_by") != session.state().optInt("team");
    CardDialog dialog = new CardDialog(vote ? "Catch validation" : "Catch pending", AMBER);
    reviewDialog = dialog;
    reviewId = id;
    add(dialog.deck, text(teamName(session.state(), p.optInt("submitted_by"))
        + " reported a catch of " + teamName(session.state(), p.optInt("target")), 18, WHITE, true), 10);
    LinearLayout evidence = new LinearLayout(this);
    evidence.setOrientation(LinearLayout.VERTICAL);
    add(dialog.deck, evidence, 10);
    String rules = vote ? "Check the photo. The first approval or rejection decides the catch."
        : "Waiting for a player on another team to review the photo.";
    add(dialog.deck, text(rules + " Auto-approval at " + clock(p.optLong("expires_at"))
        + " if nobody responds.", 15, WHITE, false), 10);
    if (!vote) btn(dialog.deck, "I understand", false, () -> {
      session.p.edit().putBoolean("shown" + id, true).apply();
      dialog.dismiss();
    });
    dialog.show();
    TextView status = text("Loading photo...", 15, MUTED, false);
    add(evidence, status, 0);
    net.submit(() -> {
      try {
        JSONObject j = Api.call(session.base(), "GET", "/rooms/" + code + "/catch/" + id + "/photo", token, null);
        byte[] data = android.util.Base64.decode(j.optString("photo"), android.util.Base64.DEFAULT);
        Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (image == null) throw new java.io.IOException();
        ui.post(() -> {
          if (!dialog.isShowing() || !code.equals(session.code())) return;
          if (!pendingReview(session.state(), id)) {
            dialog.dismiss();
            return;
          }
          evidence.removeAllViews();
          ImageView iv = new ImageView(this);
          iv.setImageBitmap(image);
          iv.setAdjustViewBounds(true);
          iv.setMaxHeight(dp(350));
          iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
          add(evidence, iv, 0);
          if (vote) {
            btn(evidence, "Approve", true, () -> reviewCatch(id, true));
            btn(evidence, "Reject", false, () -> reviewCatch(id, false));
          }
        });
      } catch (Exception e) {
        ui.post(() -> {
          if (!dialog.isShowing()) return;
          status.setText("Photo unavailable. Waiting for an updated review.");
          btn(evidence, "Retry photo", false, () -> {
            dialog.dismiss();
            openReview(p);
          });
          if (!polling) pollState();
        });
      }
    });
  }

  private void renderEconomy(JSONObject s) {
    JSONObject eco = s.optJSONObject("economy");
    add(aux, text(tab.equals("inventory") ? "Inventory" : "Shop", 25, WHITE, true), 0);
    if (eco == null) {
      add(aux, text("No token data available.", 14, MUTED, false), 10);
      return;
    }
    add(aux, text(eco.optInt("tokens") + " ◇", 32, TEAL, true), 6);
    boolean active =
        (s.optString("phase").equals("playing") || s.optString("phase").equals("head_start"))
            && !s.optString("role").equals("eliminated")
            && !s.optString("role").equals("survived");
    JSONArray tasks = array(eco, "challenges"), claims = array(eco, "challenge_claims");
    if (eco.has("prices")) renderCards(s, eco, active);
    if (eco.has("tickets")) renderTickets(s, eco, active);
    if (tab.equals("inventory")) return;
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
              status.equals("approved") ? "Completed" : "Submit completion",
              true,
              () -> submitTask(index));
      submit.setEnabled(active && !status.equals("pending") && !status.equals("approved"));
    }
  }

  private void renderTickets(JSONObject s, JSONObject eco, boolean active) {
    String current = eco.optString("transport");
    add(aux, text("Team transport  /  " + current.toUpperCase(Locale.ROOT), 19, TEAL, true), 16);
    JSONObject rates = eco.optJSONObject("ticket_rates");
    String instructions = rates == null
        ? "Activate before boarding. Check the duration on each ticket."
        : rates.length() == 0 ? "Standard transport is disabled for this game."
        : "Choose the minutes to buy. Activate before boarding. Switching modes does not pause a timer.";
    add(aux, text(tab.equals("inventory") ? "Activate before boarding. Switching modes does not pause a timer." : instructions, 14, MUTED, false), 6);
    if (tab.equals("inventory") && !current.equals("walk") && !current.equals("golden ticket") && active)
      btn(aux, "Switch to walking", false, () -> ticketAction("walk", "select", "Walk"));
    JSONObject timers = eco.optJSONObject("timers");
    JSONObject locks = eco.optJSONObject("restrictions");
    boolean task = locks != null && locks.optBoolean("task");
    boolean golden = timers != null && timers.has("Golden Ticket") && !task;
    if (task) add(aux, text("Transport locked until all tasks are complete.", 14, AMBER, true), 8);
    if (golden && active) {
      add(aux, text("Golden Ticket until " + clock(timers.optLong("Golden Ticket")), 16, TEAL, true), 8);
    }
    boolean owned = tab.equals("inventory");
    boolean anyTicket = false;
    for (String mode : MODES) {
      if (rates != null && !rates.has(mode)) continue;
      JSONObject ticket = eco.optJSONObject("tickets").optJSONObject(mode);
      int price = eco.optJSONObject("ticket_prices").optInt(mode);
      long until = ticket.optLong("until");
      boolean running = until > s.optLong("server_time");
      if (owned && !running && ticket.optInt("quantity") == 0) continue;
      anyTicket = true;
      LinearLayout card = panel();
      add(aux, card, 8);
      boolean free = rates == null ? price == 0 : rates.optDouble(mode) == 0;
      boolean canBuy = active && !task && (locks == null ||
          (!locks.optBoolean("tickets") && (free || !locks.optBoolean("wallet"))));
      String cost = rates == null ? price + (mode.equals("bus") ? " tokens / 30 min" : " tokens") : rates.optString(mode) + " tokens/min";
      add(card, text(mode.toUpperCase(Locale.ROOT) + "  /  " + cost, 17, WHITE, true), 0);
      add(card, text(ticket.optInt("quantity") + " unused"
          + (running ? "  /  expires " + clock(until) : ""), 14, MUTED, false), 4);
      boolean bus = mode.equals("bus") && eco.has("bus_options");
      if (owned) {
        renderTicketControls(card, ticket, mode, current, running, active, task, golden, rates, bus);
        continue;
      }
      if (bus) {
        JSONArray options = array(eco, "bus_options");
        for (int i = 0; i < options.length(); i++) {
          JSONObject option = options.optJSONObject(i);
          int minutes = option.optInt("minutes"), fare = option.optInt("price");
          int discount = option.optInt("discount");
          String label = minutes + " min / " + fare + " tokens"
              + (discount > 0 ? " / " + discount + "% off" : "");
          btn(card, label, false, () -> ticketAction(mode, "buy", "Buy " + label, fare, minutes))
              .setEnabled(canBuy && eco.optInt("tokens") >= fare);
        }
      } else if (rates != null) {
        int percent = eco.optInt("ticket_percent", 100);
        if (percent > 100)
          add(card, text("Inflation: +" + (percent - 100) + "% on your next ticket", 14, AMBER, true), 6);
        btn(card, "Choose minutes", false, () -> buyMinutes(mode, rates.optDouble(mode),
            percent, eco.optInt("tokens"))).setEnabled(canBuy && eco.optInt("tokens") >= Math.ceil(rates.optDouble(mode) * percent / 100));
      } else {
        btn(card, "Buy ticket", false, () -> ticketAction(mode, "buy", "Buy for " + price + " tokens", price))
            .setEnabled(canBuy && eco.optInt("tokens") >= price);
      }
    }
    if (owned && !anyTicket) add(aux, text("No tickets held", 14, MUTED, false), 6);
  }

  private void renderTicketControls(LinearLayout card, JSONObject ticket, String mode, String current,
      boolean running, boolean active, boolean task, boolean golden, JSONObject rates, boolean bus) {
    if (running && !mode.equals(current))
      btn(card, "Resume " + mode, true, () -> ticketAction(mode, "select", "Resume")).setEnabled(active && !task && !golden);
    boolean canActivate = active && !task && !golden && !running;
    if (rates == null && !bus && ticket.optInt("quantity") > 0) {
      btn(card, "Activate " + mode, true, () -> ticketAction(mode, "activate", "Start timer")).setEnabled(canActivate);
    } else if (rates != null || bus) {
      JSONObject durations = ticket.optJSONObject("durations");
      java.util.TreeSet<Integer> sorted = new java.util.TreeSet<>();
      for (java.util.Iterator<String> it = durations.keys(); it.hasNext();)
        sorted.add(Integer.valueOf(it.next()));
      for (int minutes : sorted) {
        String held = minutes + " min (x" + durations.optInt(String.valueOf(minutes)) + ")";
        btn(card, "Activate " + held, true,
            () -> ticketAction(mode, "activate", "Start " + minutes + " minutes", null, minutes))
            .setEnabled(canActivate);
      }
    }
  }

  private void buyMinutes(String mode, double rate, int percent, int balance) {
    LinearLayout p = panel();
    label(p, "Minutes of travel");
    EditText minutes = input(p, "Enter minutes", "10", InputType.TYPE_CLASS_NUMBER);
    minutes.setSelectAllOnFocus(true);
    TextView total = text("", 17, TEAL, true);
    add(p, total, 12);
    add(p, text("Team balance: " + balance + " tokens. "
        + (percent > 100 ? "Includes " + (percent - 100) + "% Inflation. " : "")
        + "The total rounds up. Activate later to start the timer.", 14, MUTED, false), 8);
    AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Buy " + mode + " time")
        .setView(p).setNegativeButton("Cancel", null).setPositiveButton("Buy", null).show();
    Button buy = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    Runnable preview = () -> {
      buy.setEnabled(false);
      int duration;
      try {
        duration = integer(minutes);
      } catch (NumberFormatException ignored) {
        duration = 0;
      }
      if (duration < 1 || duration > 10080) {
        total.setText("Enter 1 to 10080 whole minutes.");
        return;
      }
      final int count = duration;
      long price = (Math.round(rate * 100) * count * percent + 9999L) / 10000L;
      total.setText(count + " min at " + rate + " tokens/min = " + price + " tokens"
          + (price > balance ? " (insufficient balance)" : ""));
      buy.setEnabled(price <= balance);
      buy.setOnClickListener(v -> {
        try {
          roomAction("shop/ticket", new JSONObject().put("mode", mode).put("action", "buy")
              .put("minutes", count).put("quoted_price", price));
          dialog.dismiss();
        } catch (Exception e) {
          error(e.getMessage());
        }
      });
    };
    minutes.addTextChangedListener(new android.text.TextWatcher() {
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      public void onTextChanged(CharSequence s, int start, int before, int count) {}
      public void afterTextChanged(android.text.Editable s) { preview.run(); }
    });
    preview.run();
  }

  private void ticketAction(String mode, String action, String label) {
    ticketAction(mode, action, label, null);
  }

  private void ticketAction(String mode, String action, String label, Integer quotedPrice) {
    ticketAction(mode, action, label, quotedPrice, null);
  }

  private void ticketAction(String mode, String action, String label, Integer quotedPrice, Integer minutes) {
    new AlertDialog.Builder(this)
        .setTitle("Team transport / " + mode)
        .setMessage(label + "? This applies to the whole team.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Confirm", (d, w) -> {
          try {
            roomAction("shop/ticket", new JSONObject().put("mode", mode).put("action", action).put("quoted_price", quotedPrice).put("minutes", minutes));
          } catch (Exception e) {
            error(e.getMessage());
          }
        }).show();
  }

  private void cardAction(String path, String key, String value, String number, int n) {
    try {
      JSONObject body = new JSONObject().put(key, value);
      if (number != null) body.put(number, n);
      roomAction("cards/" + path, body);
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void renderCards(JSONObject s, JSONObject eco, boolean active) {
    JSONObject offer = eco.optJSONObject("offer"), prices = eco.optJSONObject("prices");
    JSONObject locks = eco.optJSONObject("restrictions");
    boolean canPlay = active && !locks.optBoolean("power");
    boolean inventoryTab = tab.equals("inventory");
    if (inventoryTab) renderCurses(s, eco, active);
    else add(aux, text("Spin or draw", 20, WHITE, true), 16);
    int held = eco.optInt("hand_size"), limit = eco.optInt("hand_limit", 5);
    add(aux, text("Playable cards  " + held + " / " + limit, 15, held >= limit ? AMBER : TEAL, true), 6);
    if (!inventoryTab && offer == null) {
      for (String method : new String[] {"spin", "draw"}) {
        int cost = prices.optInt(method);
        String title = (method.equals("spin") ? "Spin" : "Draw two") + " / " + cost + " tokens";
        boolean spin = method.equals("spin");
        int draws = eco.optInt("draw_count", 2);
        int bonuses = eco.optInt("draw_bonuses", 1);
        boolean available = spin ? eco.optInt("spin_count", 1) > 0 : draws >= 2;
        String explanation = spin
            ? (eco.optInt("spin_bonus_percent") == 100 ? "Win an Epic or Legendary bonus."
                : "Win an Epic or Legendary bonus, or take an immediate curse.")
            : bonuses == 0 ? "Choose one of two curses to send to another team."
            : bonuses == draws ? "Choose one of two bonuses."
            : "Keep a bonus or a curse to send to another team.";
        String rule = available ? explanation
            : spin ? "No eligible spin prize." : "Fewer than two eligible cards.";
        add(aux, text(rule, 14, MUTED, false), 8);
        if (spin && available && eco.optInt("spin_count") > 0) {
          int chance = eco.optInt("spin_bonus_percent",
              100 - Math.round(100f * eco.optInt("spin_curses") / eco.optInt("spin_count")));
          add(aux, text(chance + "% bonus  /  " + (100 - chance) + "% curse", 14, TEAL, true), 4);
        }
        btn(aux, title, true, () -> confirmCard(title, rule,
            () -> cardAction("draw", "method", method, null, 0)))
            .setEnabled(active && available && !locks.optBoolean("wallet") && eco.optInt("tokens") >= cost);
      }
    }
    JSONObject timers = eco.optJSONObject("timers");
    if (timers != null)
      for (java.util.Iterator<String> it = timers.keys(); it.hasNext();) {
        String key = it.next();
        add(aux, text(key + " until " + clock(timers.optLong(key)), 14, TEAL, true), 8);
      }
    if (!inventoryTab) return;
    JSONArray inventory = array(eco, "inventory");
    add(aux, text("Team cards", 18, WHITE, true), 14);
    if (inventory.length() == 0) add(aux, text("No cards held", 14, MUTED, false), 4);
    for (int i = 0; i < inventory.length(); i++) {
      JSONObject card = inventory.optJSONObject(i);
      LinearLayout p = card.optString("kind").equals("bonus") || cardArt(card.optString("name")) != 0
          ? inventoryCard(card) : cardPanel(card);
      JSONArray targets = array(card, "targets");
      String name = card.optString("name");
      boolean ready = canPlay && card.optBoolean("ready", true);
      if (name.equals("Lucky Spin")) {
        btn(p, "Lucky Spin", true, () -> confirmCard(name, card.optString("description"),
            () -> cardAction("use", "name", name, "target", s.optInt("team")))).setEnabled(ready && targets.length() > 0);
      } else if (name.equals("Cleanse")) {
        btn(p, "Remove a curse", true, () -> chooseCleanse(s, eco)).setEnabled(ready);
      } else if (card.optBoolean("automatic")) {
        add(p, text("Triggers automatically", 14, TEAL, true), 5);
      } else if (targets.length() == 0) {
        add(p, text("No eligible recipient right now", 14, MUTED, false), 5);
      } else {
        String[] names = new String[targets.length()];
        for (int j = 0; j < names.length; j++)
          names[j] = teamName(s, targets.optInt(j)) + " / " + team(s, targets.optInt(j)).optString("role");
        btn(p, card.optString("kind").equals("curse") ? "Send curse" : "Use bonus", true,
            () -> new AlertDialog.Builder(this).setTitle(name + " / choose team")
                .setItems(names, (d, w) -> cardAction("use", "name", name, "target", targets.optInt(w)))
                .setNegativeButton("Cancel", null).show())
            .setEnabled(ready);
      }
      btn(p, "Discard one", false, () -> confirmCard("Discard " + name + "?",
          "Your team will lose one copy.", () -> cardAction("discard", "name", name, null, 0)))
          .setEnabled(active);
    }
    JSONArray history = array(eco, "messages");
    if (history.length() > 0) {
      btn(aux, "Card history", false, () -> {
        StringBuilder log = new StringBuilder();
        for (int i = history.length() - 1; i >= 0; i--) {
          JSONObject m = history.optJSONObject(i);
          log.append(clock(m.optLong("at"))).append(" / ").append(m.optString("action"))
              .append(" / ").append(m.optString("name")).append("\n")
              .append(teamName(s, m.optInt("from"))).append(" to ").append(teamName(s, m.optInt("target")))
              .append("\n").append(m.optString("description")).append("\n\n");
        }
        new AlertDialog.Builder(this).setTitle("Card history").setMessage(log)
            .setPositiveButton("Close", null).show();
      });
    }
  }

  private void chooseCleanse(JSONObject s, JSONObject eco) {
    JSONArray curses = array(eco, "curses");
    String[] choices = new String[curses.length() + 1];
    choices[0] = "Oldest active curse (including hidden)";
    for (int i = 0; i < curses.length(); i++) choices[i + 1] = curses.optJSONObject(i).optString("name");
    new AlertDialog.Builder(this).setTitle("Cleanse one curse")
        .setItems(choices, (d, w) -> {
          try {
            JSONObject body = new JSONObject().put("name", "Cleanse").put("target", s.optInt("team"));
            if (w > 0) body.put("curse_id", curses.optJSONObject(w - 1).optString("id"));
            roomAction("cards/use", body);
          } catch (Exception e) {
            error(e.getMessage());
          }
        }).setNegativeButton("Cancel", null).show();
  }

  private void renderCurses(JSONObject s, JSONObject eco, boolean active) {
    JSONArray curses = array(eco, "curses"), photos = array(eco, "photos");
    if (curses.length() > 0) add(aux, text("Active curses", 20, AMBER, true), 12);
    for (int i = 0; i < curses.length(); i++) {
      JSONObject curse = curses.optJSONObject(i);
      String name = curse.optString("name"), id = curse.optString("id");
      LinearLayout p = cardPanel(curse);
      long until = curse.optLong("until");
      if (until > 0)
        add(p, text("Until " + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            .format(new java.util.Date(until)), 15, AMBER, true), 6);
      if (!active) continue;
      if (name.equals("Say Cheese")) {
        add(p, text("Take a new photo now for the seekers.", 15, AMBER, true), 6);
      } else if (curse.optString("kind").equals("task curse")) {
        add(p, text("Herculean Task: disembark at the next safe stop. Complete this task before using transport.",
            14, AMBER, true), 6);
        btn(p, "Confirm completion", false, () -> new AlertDialog.Builder(this)
            .setTitle("Has your team completed " + name + "?")
            .setMessage("Keep any required evidence to show the other players.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Completed", (d, w) -> curseAction(id, "complete", null)).show());
      } else if (name.startsWith("Frozen ") && until == 0) {
        btn(p, "Safely stopped / start timer", true, () -> curseAction(id, "start", null));
      }
    }
    for (int i = photos.length() - 1; i >= 0; i--) {
      JSONObject photo = photos.optJSONObject(i);
      btn(aux, "Say Cheese / " + teamName(s, photo.optInt("team")) + " / " + clock(photo.optLong("at")),
          false, () -> showPhoto("/cards/photos/" + photo.optString("id")));
    }
  }

  private void curseAction(String uid, String action, String photo) {
    try {
      roomAction("cards/curse", new JSONObject().put("uid", uid).put("action", action).put("photo", photo));
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void chooseCard(JSONObject offer, int slot, String replace, boolean decline) {
    try {
      roomAction("cards/pick", new JSONObject().put("offer", offer.optString("id"))
          .put("slot", slot).put("replace", replace).put("decline", decline));
    } catch (Exception e) {
      error(e.getMessage());
    }
  }

  private void revealDraw(JSONObject offer, JSONObject eco) {
    JSONArray cards = array(offer, "cards");
    if (cards.length() == 0) return;
    boolean lucky = offer.optString("method").equals("lucky");
    CardDialog dialog = new CardDialog(lucky ? "Lucky Spin" : cards.length() == 1 ? "Spin prize" : "Draw two / keep one", TEAL);
    pendingDialog = dialog;
    pendingId = offer.optString("id");
    LinearLayout deck = dialog.deck;
    if (lucky) add(deck, text("Chosen curses apply to your team immediately.", 15, AMBER, true), 6);
    boolean full = eco.optInt("hand_size") >= eco.optInt("hand_limit", 5);
    if (full) add(deck, text("Hand full. Replace one playable card or pass. Automatic bonuses use no space.", 15, AMBER, true), 8);
    for (int i = 0; i < cards.length(); i++) {
      final int slot = i;
      FrameLayout holder = new FrameLayout(this);
      add(deck, holder, 10);
      LinearLayout face = cardFace(cards.optJSONObject(i));
      holder.addView(face);
      boolean swap = full && !lucky && !cards.optJSONObject(i).optBoolean("automatic");
      Button keep = btn(face, swap ? "Choose card to replace" : lucky ? "Take outcome" : "Keep this card", true, () -> {
        if (!swap) {
          chooseCard(offer, slot, null, false);
          return;
        }
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        JSONArray held = array(eco, "inventory");
        for (int j = 0; j < held.length(); j++) {
          JSONObject card = held.optJSONObject(j);
          if (!card.optBoolean("automatic")) names.add(card.optString("name"));
        }
        new AlertDialog.Builder(this).setTitle("Replace one copy with " + cards.optJSONObject(slot).optString("name"))
            .setItems(names.toArray(new String[0]), (d, index) -> chooseCard(offer, slot, names.get(index), false))
            .setNegativeButton("Cancel", null).show();
      });
      if (!android.animation.ValueAnimator.areAnimatorsEnabled()) continue;
      TextView back = text("Pixelbound", 20, TEAL, true);
      back.setGravity(Gravity.CENTER);
      back.setLetterSpacing(0.14f);
      back.setBackground(bg(0xff402360, 19, TEAL));
      holder.addView(back, new FrameLayout.LayoutParams(-1, -1));
      holder.setCameraDistance(dp(3600));
      face.setVisibility(View.INVISIBLE);
      keep.setEnabled(false);
      holder.setAlpha(0f);
      holder.setTranslationY(dp(60));
      holder.setTranslationX(dp(i == 0 ? -42 : 42));
      holder.setRotation(i == 0 ? -9 : 9);
      holder.animate().alpha(1f).rotation(0).translationX(0).translationY(0)
          .setStartDelay(i * 160L).setDuration(280)
          .withEndAction(() -> holder.animate().rotationY(90).setStartDelay(160 + slot * 90L)
              .setDuration(175).withEndAction(() -> {
                back.setVisibility(View.GONE);
                face.setVisibility(View.VISIBLE);
                holder.setRotationY(-90);
                holder.animate().rotationY(0).setStartDelay(0).setDuration(220)
                    .withEndAction(() -> keep.setEnabled(true)).start();
              }).start()).start();
    }
    if (full && !lucky) btn(deck, "Pass without refund", false, () -> chooseCard(offer, 0, null, true));
    dialog.show();
  }

  private int cardArt(String name) {
    switch (name) {
      case "Cleanse": return R.drawable.cleanse;
      case "Golden Ticket": return R.drawable.golden_ticket;
      case "Radar Pulse": return R.drawable.radar_pulse;
      case "Frozen I": return R.drawable.frozen;
      case "Frozen II": return R.drawable.frozen_2;
      case "Trojan Horse": return R.drawable.trojan_horse;
      default: return 0;
    }
  }

  private final android.util.SparseArray<Bitmap> cardImages = new android.util.SparseArray<>();

  // Measure visible pixels once so uneven transparent margins don't shift the icons.
  private Bitmap cardImage(int art) {
    Bitmap cached = cardImages.get(art);
    if (cached != null) return cached;
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inSampleSize = 2;
    Bitmap source = BitmapFactory.decodeResource(getResources(), art, options);
    int w = source.getWidth(), h = source.getHeight();
    int[] row = new int[w];
    Rect bounds = new Rect();
    for (int y = 0; y < h; y++) {
      source.getPixels(row, 0, w, 0, y, w, 1);
      for (int x = 0; x < w; x++)
        if (Color.alpha(row[x]) > 32) bounds.union(x, y, x + 1, y + 1);
    }
    Bitmap image = bounds.isEmpty() ? source :
        Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width(), bounds.height());
    cardImages.put(art, image);
    return image;
  }

  private ImageView cardIcon(int art, int size) {
    ImageView icon = new ImageView(this);
    icon.setImageBitmap(cardImage(art));
    int inset = dp(size / 12f);
    icon.setPadding(inset, inset, inset, inset);
    icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(size), dp(size));
    params.gravity = Gravity.CENTER;
    icon.setLayoutParams(params);
    return icon;
  }

  private LinearLayout inventoryCard(JSONObject card) {
    String name = card.optString("name");
    int art = cardArt(name);
    int accent = "bonus".equals(card.optString("kind")) ? TEAL : AMBER;
    LinearLayout p = panel();
    add(aux, p, 8);
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    if (art != 0) header.addView(cardIcon(art, 64));
    LinearLayout labels = new LinearLayout(this);
    labels.setOrientation(LinearLayout.VERTICAL);
    if (art != 0) labels.setPadding(dp(12), 0, 0, 0);
    add(labels, text(name + " ×" + card.optInt("quantity", 1), 18, WHITE, true), 0);
    add(labels, text((card.optString("rarity") + " / " + card.optString("kind")).toUpperCase(Locale.ROOT),
        13, accent, true), 3);
    add(labels, text("Tap for details", 14, MUTED, false), 3);
    header.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    add(p, header, 0);
    p.setFocusable(true);
    p.setOnClickListener(v -> {
      CardDialog details = new CardDialog(name, accent);
      details.setCancelable(true);
      if (art != 0) details.deck.addView(cardIcon(art, 148));
      add(details.deck, text(card.optString("description"), 17, WHITE, false), 12);
      btn(details.deck, "Close", false, details::dismiss);
      details.show();
    });
    return p;
  }

  private LinearLayout cardPanel(JSONObject card) {
    LinearLayout p = cardFace(card);
    add(aux, p, 8);
    return p;
  }

  private LinearLayout cardFace(JSONObject card) {
    LinearLayout p = panel();
    int art = cardArt(card.optString("name"));
    if (art != 0) p.addView(cardIcon(art, 64));
    add(p, text(card.optString("name") + (card.has("quantity") ? " x" + card.optInt("quantity") : ""),
        18, WHITE, true), 0);
    add(p, text(card.optString("rarity").toUpperCase(Locale.ROOT) + " / " + card.optString("kind"),
        13, card.optString("kind").equals("bonus") ? TEAL : AMBER, true), 4);
    add(p, text(card.optString("description"), 14, MUTED, false), 5);
    return p;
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
    box.setVisibility(c.isChecked() ? View.VISIBLE : View.GONE);
    c.setOnCheckedChangeListener((v, on) -> box.setVisibility(on ? View.VISIBLE : View.GONE));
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
                  + "Spin " + config.optInt("spin_price", 5)
                  + " / Draw " + config.optInt("draw_price", 5) + " tokens, "
                  + array(config, "challenges").length()
                  + " challenges\nEnds "
                  + clock(config.getLong("ends_at"))
                  + "\n"
                  + (config.optBoolean("public_logs") ? "Public logs" : "Private logs")
                  + " - Automatic challenge rewards"
                  + ("tag".equals(config.optString("mode"))
                      ? (config.optBoolean("share_destinations")
                          ? "\nAll teams see every destination" : "\nTeam-only destinations")
                      : "");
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
              .putExtra(Intent.EXTRA_TITLE, "Pixelbound-" + session.code() + ".pdf"),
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
    note.setTypeface(getResources().getFont(R.font.game_text));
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
    if (!session.code().equals(proofRoom) || proofTask == -1) return;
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
                .setPositiveButton("Submit", (d, w) -> {
                  if (!session.code().equals(proofRoom)) return;
                  sendTask(index, note, j.optString("photo"));
                })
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
    showPhoto("/updates/" + id + "/photo");
  }

  private void showPhoto(String path) {
    String code = session.code(), token = session.token();
    action(
        () ->
            Api.call(
                session.base(), "GET", "/rooms/" + code + path, token, null),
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
                            ? "Catch: " + teamName(s, u.optInt("target"))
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

  private Dialog popup, pendingDialog, reviewDialog;
  private String reviewId;
  private CardDialog separationDialog;
  private long separationOrder;
  private TextView separationCountdown;
  private JSONObject queuedWheel;

  private boolean pendingReview(JSONObject s, String id) {
    JSONArray reviews = array(s, "review_claims");
    for (int i = 0; i < reviews.length(); i++)
      if (id.equals(reviews.optJSONObject(i).optString("id"))) return true;
    return false;
  }
  private String pendingId;

  private final class CardDialog extends Dialog {
    java.util.function.Consumer<JSONObject> refreshFreeze;
    final LinearLayout deck = new LinearLayout(MainActivity.this);

    CardDialog(String title, int accent) {
      super(MainActivity.this);
      requestWindowFeature(Window.FEATURE_NO_TITLE);
      setCancelable(false);
      setCanceledOnTouchOutside(false);
      getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
      ScrollView viewport = new ScrollView(MainActivity.this);
      viewport.setBackground(bg(BG, 22, accent));
      deck.setOrientation(LinearLayout.VERTICAL);
      deck.setPadding(dp(18), dp(18), dp(18), dp(18));
      viewport.addView(deck);
      add(deck, text(title, 22, accent, true), 0);
      FrameLayout inset = new FrameLayout(MainActivity.this);
      inset.setPadding(0, dp(24), 0, dp(24));
      inset.addView(viewport, new FrameLayout.LayoutParams(-1, -2));
      setContentView(inset);
    }

    @Override public void show() {
      super.show();
      getWindow().setDimAmount(0.65f);
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      if (android.os.Build.VERSION.SDK_INT >= 31) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.setBlurBehindRadius(dp(18));
        getWindow().setAttributes(params);
      }
      getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(48), dp(440)),
          WindowManager.LayoutParams.WRAP_CONTENT);
      if (this != cheeseDialog) popup = this;
    }
  }

  private void confirmCard(String title, String detail, Runnable action) {
    CardDialog d = new CardDialog(title, TEAL);
    add(d.deck, text(detail, 16, WHITE, false), 12);
    btn(d.deck, "Confirm", true, () -> {
      d.dismiss();
      action.run();
    });
    btn(d.deck, "Cancel", false, d::dismiss);
    d.show();
  }

  private String cardKey(JSONObject m) {
    return "ack-" + session.code() + "-" + m.optString("id");
  }

  private void cardNotice(JSONObject s, JSONObject m, JSONObject wheel) {
    boolean curse = m.optBoolean("acknowledge") && m.optInt("target") == s.optInt("team");
    CardDialog d = new CardDialog(wheel != null ? "Team spin" : curse ? "Your team was cursed"
        : m.optString("action"), curse ? AMBER : TEAL);
    if (wheel != null) add(d.deck, new CardWheel(this, wheel), 10);
    LinearLayout result = new LinearLayout(this);
    result.setOrientation(LinearLayout.VERTICAL);
    add(d.deck, result, 10);
    add(result, text(m.optString("name"), 20, WHITE, true), 0);
    add(result, text((curse || wheel != null ? m.optString("action") + " / " : "")
        + teamName(s, m.optInt("target")) + "\n" + m.optString("description"), 16, WHITE, false), 8);
    String key = cardKey(m);
    if (curse && m.optString("kind").equals("task curse"))
      add(result, text("Get off at the next safe stop. Complete the task in Inventory before using transport.", 15, AMBER, true), 8);
    String freeze = curse ? m.optString("freeze_id") : "";
    TextView freezeStatus = text("", 15, AMBER, true);
    if (!freeze.isEmpty()) add(result, freezeStatus, 8);
    Runnable finishNotice = () -> {
      session.p.edit().putBoolean(key, true).apply();
      d.dismiss();
      notifyPlayers(session.state());
    };
    Button confirm = btn(result, curse ? "I understand" : "Continue", true, () -> {
      if (freezeDeadline(session.state(), freeze) != 0) {
        finishNotice.run();
        return;
      }
      String code = session.code(), token = session.token(), base = session.base();
      action(() -> Api.call(base, "POST", "/rooms/" + code + "/cards/curse", token,
              new JSONObject().put("uid", freeze).put("action", "start")),
          r -> {
            session.save(token, r);
            finishNotice.run();
            showGame();
          });
    });
    if (!freeze.isEmpty()) {
      d.refreshFreeze = state -> {
        long until = freezeDeadline(state, freeze);
        long now = state.optLong("server_time") + Math.max(0, System.currentTimeMillis() - session.lastSuccess());
        confirm.setText(until == 0 ? "Team safely stopped / start timer" : "I understand");
        freezeStatus.setText(until == 0
            ? "Wait until everyone is safely stopped. One confirmation starts the timer and GPS checks for the whole team."
            : until > now ? "Team freeze in progress. Stay safely stopped for " + time((until - now + 999) / 1000)
            : "This team freeze has ended.");
      };
      d.refreshFreeze.accept(s);
    }
    if (wheel != null) {
      result.setVisibility(View.INVISIBLE);
      ui.postDelayed(() -> result.setVisibility(View.VISIBLE), 2000);
    }
    d.show();
  }

  // -1 means inactive, 0 means waiting for the first teammate to start.
  private long freezeDeadline(JSONObject state, String id) {
    if (id.isEmpty() || !(state.optString("phase").equals("playing")
        || state.optString("phase").equals("head_start"))) return -1;
    JSONArray curses = array(state.optJSONObject("economy"), "curses");
    for (int i = 0; i < curses.length(); i++) {
      JSONObject c = curses.optJSONObject(i);
      if (id.equals(c.optString("id"))) return c.optLong("until");
    }
    return -1;
  }

  private CardDialog cheeseDialog;
  private TextView cheeseCountdown;
  private String cheeseId = "", cameraRoom = "", cameraCurse = "";
  private JSONObject cheesePreview;

  // Follow the team's live curse, not historical notices. Another teammate can resolve it.
  private boolean requireCheesePhoto(JSONObject s, long now) {
    JSONArray curses = array(s.optJSONObject("economy"), "curses");
    JSONObject active = null;
    boolean playing = ("playing".equals(s.optString("phase")) || "head_start".equals(s.optString("phase")))
        && !"eliminated".equals(s.optString("role")) && !"survived".equals(s.optString("role"));
    for (int i = 0; playing && i < curses.length(); i++) {
      JSONObject c = curses.optJSONObject(i);
      if ("Say Cheese".equals(c.optString("name")) && c.optLong("until") > now) {
        active = c;
        break;
      }
    }
    String id = active == null ? "" : active.optString("id");
    if (!id.equals(cheeseId)) {
      if (cheeseDialog != null) cheeseDialog.dismiss();
      cheeseDialog = null;
      cheeseId = id;
      cheesePreview = null;
    }
    if (active == null || id.isEmpty()) return false;
    if (!resumed || busy) return true;
    if (cheeseDialog == null) {
      cheeseDialog = new CardDialog("Say Cheese!", AMBER);
      LinearLayout deck = cheeseDialog.deck;
      cheeseCountdown = text("", 16, AMBER, true);
      add(deck, cheeseCountdown, 8);
      add(deck, text("Your team must take a photo now. Only seekers will see it. Keep people and private details out of the frame.",
          16, WHITE, false), 8);
      if (cheesePreview != null) {
        add(deck, photoView(cheesePreview), 10);
        btn(deck, "Share with seekers", true, () -> {
          if (!busy && id.equals(cheeseId) && session.code().equals(cameraRoom))
            curseAction(id, "photo", cheesePreview.optString("photo"));
        });
      }
      btn(deck, cheesePreview == null ? "Take photo now" : "Retake photo", cheesePreview == null, () -> {
        if (busy || !id.equals(cheeseId)) return;
        cameraCurse = id;
        cameraRoom = session.code();
        openCamera(CHEESE_CAMERA);
      });
      cheeseDialog.show();
    }
    cheeseCountdown.setText("Time left  " + time((active.optLong("until") - now + 999) / 1000));
    return true;
  }

  private void notifyPlayers(JSONObject s) {
    if (popup instanceof CardDialog && popup.isShowing()) {
      CardDialog dialog = (CardDialog) popup;
      if (dialog.refreshFreeze != null) dialog.refreshFreeze.accept(s);
    }
    JSONObject eco = s.optJSONObject("economy");
    JSONObject offer = eco == null ? null : eco.optJSONObject("offer");
    String phase = s.optString("phase"), role = s.optString("role");
    if (!(phase.equals("head_start") || phase.equals("playing"))
        || role.equals("eliminated") || role.equals("survived")) offer = null;
    if (pendingDialog != null && (offer == null || !pendingId.equals(offer.optString("id")))) {
      pendingDialog.dismiss();
      pendingDialog = null;
    }
    if (reviewDialog != null && !pendingReview(s, reviewId)) {
      reviewDialog.dismiss();
      getSystemService(NotificationManager.class).cancel(reviewId, 23);
      reviewDialog = null;
    }
    JSONObject warning = s.optJSONObject("separation_warning");
    long now = s.optLong("server_time") + Math.max(0, System.currentTimeMillis() - session.lastSuccess());
    long left = warning == null ? 0 : warning.optLong("deadline") - now;
    if (separationDialog != null) {
      if (left <= 0 || warning.optLong("order") != separationOrder || !separationDialog.isShowing()) {
        separationDialog.dismiss();
        separationDialog = null;
        separationCountdown = null;
      } else {
        separationCountdown.setText("Time left  " + time((left + 999) / 1000));
      }
    }
    if (requireCheesePhoto(s, now)) return;
    if (!resumed || busy || popup != null && popup.isShowing()) return;

    // Rebuild from the current snapshot so resolved catches vanish even while queued.
    java.util.TreeMap<Long, Runnable> queue = new java.util.TreeMap<>();
    String warningKey = "separation-seen-" + session.code();
    if (left > 0 && session.p.getLong(warningKey, -1) != warning.optLong("order")) {
      long order = warning.optLong("order");
      queue.put(order, () -> {
        separationOrder = order;
        CardDialog dialog = new CardDialog(warning.optBoolean("final")
            ? "Final minute away from leader" : "Too far from team leader", AMBER);
        separationDialog = dialog;
        add(dialog.deck, text("Return safely to within 20 m of your team leader. Staying outside "
            + "that range for over five minutes eliminates you.", 16, WHITE, false), 12);
        separationCountdown = text("Time left  " + time((left + 999) / 1000), 20, AMBER, true);
        add(dialog.deck, separationCountdown, 12);
        btn(dialog.deck, "I understand", true, () -> {
          session.p.edit().putLong(warningKey, order).apply();
          getSystemService(NotificationManager.class).cancel(GameService.SEPARATION);
          dialog.dismiss();
        });
        dialog.show();
      });
    }
    JSONArray reviews = array(s, "review_claims");
    for (int i = 0; i < reviews.length(); i++) {
      JSONObject claim = reviews.optJSONObject(i);
      if (!session.p.getBoolean("shown" + claim.optString("id"), false)) {
        queue.putIfAbsent(claim.optLong("order", 0), () -> openReview(claim));
      }
    }
    JSONArray history = array(eco, "messages");
    for (int i = 0; i < history.length(); i++) {
      JSONObject m = history.optJSONObject(i);
      if (session.p.getBoolean(cardKey(m), false)) continue;
      if ("Say Cheese".equals(m.optString("name")) && m.optBoolean("acknowledge")
          && m.optInt("target") == s.optInt("team")) continue;
      queue.putIfAbsent(m.optLong("order", 1), () -> {
        JSONObject wheel = null;
        if (queuedWheel != null && queuedWheel.optJSONObject("outcome").optString("id").equals(m.optString("id"))) {
          wheel = queuedWheel;
          queuedWheel = null;
        }
        cardNotice(s, m, wheel);
      });
    }
    if (offer != null) {
      JSONObject choice = offer;
      queue.putIfAbsent(choice.optLong("order", 2), () -> revealDraw(choice, eco));
    }
    JSONArray alerts = array(s, "alerts");
    String key = "alerts" + session.code();
    int seen = session.p.getInt(key, 0);
    if (seen < alerts.length()) {
      JSONObject alert = alerts.optJSONObject(seen);
      queue.putIfAbsent(alert.optLong("order", 3), () -> {
        CardDialog dialog = new CardDialog("Player status", AMBER);
        add(dialog.deck, text(alert.optString("text"), 16, WHITE, false), 10);
        btn(dialog.deck, "I understand", true, () -> {
          session.p.edit().putInt(key, seen + 1).apply();
          dialog.dismiss();
        });
        dialog.show();
      });
    }
    if (!queue.isEmpty()) queue.firstEntry().getValue().run();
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
                      ? (m.optBoolean("offline") ? " (offline)  " : m.optBoolean("ready") ? " · GPS ready" : " · no recent GPS")
                      : " · " + m.optString("out")),
              14,
              MUTED,
              false),
          3);
    }
  }

  private void mapUpdate(JSONObject s) {
    if (map == null || !mapReady) return;
    try {
      JSONObject filtered =
          new JSONObject()
              .put("disconnected", System.currentTimeMillis() - session.lastSuccess() >= 15000)
              .put("round", s.optInt("round"))
              .put("phase", s.optString("phase"))
              .put("mode", s.optString("mode"));
      for (String k : new String[] {"destination", "own_position", "zone"}) {
        JSONObject p = s.optJSONObject(k);
        if (p != null) filtered.put(k, p);
      }
      for (String k : new String[] {"card_positions", "runner_positions", "metro_positions", "transit_positions", "seeker_positions", "revealed_positions", "other_destinations"}) {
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
                          + " participating teams can see the photo. The first approval or rejection from another team"
                          + " decides the catch. It is approved after five minutes without a response.")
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
      openCamera(CAPTURE);
    } catch (Exception e) {
      error("Could not open camera: " + e.getMessage());
    }
  }

  private void openCamera(int request) {
    try {
      File f = new File(getCacheDir(), "catch.jpg");
      if (f.exists()) f.delete();
      Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
      intent.putExtra(MediaStore.EXTRA_OUTPUT, CatchPhotoProvider.URI);
      intent.setClipData(ClipData.newRawUri("Catch photo", CatchPhotoProvider.URI));
      intent.addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      startActivityForResult(intent, request);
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
    if (request != CAPTURE && request != CHEESE_CAMERA) {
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
    if (request == CHEESE_CAMERA) {
      String id = cameraCurse, room = cameraRoom;
      action(() -> {
        try {
          return new JSONObject().put("photo", android.util.Base64.encodeToString(
              compressPhoto(loadPhoto(file, data)), android.util.Base64.NO_WRAP));
        } finally {
          file.delete();
        }
      }, preview -> {
        if (!session.code().equals(room) || !id.equals(cheeseId)) return;
        cheesePreview = preview;
        if (cheeseDialog != null) cheeseDialog.dismiss();
        cheeseDialog = null;
        updateGame();
      });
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
    if (busy || !pendingReview(session.state(), id)) return;
    String code = session.code(), token = session.token(), base = session.base();
    action(() -> {
      String path = "/rooms/" + code;
      try {
        return Api.call(base, "POST", path + "/catch/decision", token,
            new JSONObject().put("id", id).put("accept", accept));
      } catch (Api.Failure e) {
        if (e.status != 409) throw e;
        // A competing reviewer or the deadline may have resolved it first.
        return Api.call(base, "GET", path + "/state", token, null);
      }
    }, result -> {
      session.save(token, result);
      showGame();
    });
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
          JSONObject wheel = r.optJSONObject("wheel");
          r.remove("wheel");
          session.save(token, r);
          if (wheel != null) queuedWheel = wheel;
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
                + " who remain outside the zone. Radar Pulse reveals teams within 300 m for one minute."
                + " Inside Information can reveal a chosen seeker for five minutes."
                + " Wanted reveals a hider for a minute and Tick Tock shares their zone quarter."
                + " All teams can review catch photos. Tracking is"
                + " required during play. After 10 minutes without GPS you appear offline. More than 5 minutes over 20 m from"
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
    if (screen.equals("create") && setupTabs != null && setupTabs.selected > 0) {
      setupTabs.show(setupTabs.names[setupTabs.selected - 1]);
      return;
    }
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
