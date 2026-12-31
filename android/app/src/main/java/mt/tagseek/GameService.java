package mt.tagseek;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.*;
import android.os.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class GameService extends Service implements LocationListener {
  static volatile boolean running = false;
  private static final String CHANNEL = "tagseek_tracking", ALERTS = "tagseek_alerts";
  static final int SEPARATION = 25;
  private ScheduledExecutorService scheduler;
  private LocationManager manager;
  private volatile Location fix;
  private volatile boolean active = false;
  private Session session;
  private PowerManager.WakeLock wake;
  private String lastEvent = "";
  private long lastSentFix = -1;
  private int lastSentRound = -1;
  private NotificationManager notifications;
  private final Handler main = new Handler(Looper.getMainLooper());

  @Override
  public void onCreate() {
    super.onCreate();
    session = new Session(this);
    notifications = getSystemService(NotificationManager.class);
    notifications.createNotificationChannel(
        new NotificationChannel(
            CHANNEL, "Game location service", NotificationManager.IMPORTANCE_LOW));
    notifications.createNotificationChannel(
        new NotificationChannel(ALERTS, "Role changes", NotificationManager.IMPORTANCE_HIGH));
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (running) return START_NOT_STICKY;
    if (!session.joined()
        || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
      stopSelf();
      return START_NOT_STICKY;
    }
    try {
      startForeground(21, notification("Getting your GPS position…"));
      running = true;
      active = true;
      PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
      wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Pixelbound:game");
      wake.setReferenceCounted(false);
      wake.acquire(24 * 60 * 60 * 1000L);
      manager = (LocationManager) getSystemService(LOCATION_SERVICE);
      for (String provider :
          new String[] {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER})
        try {
          {
            manager.requestLocationUpdates(provider, 3000, 0, this);
            Location old = manager.getLastKnownLocation(provider);
            if (old != null) onLocationChanged(old);
          }
        } catch (Exception ignored) {
        }
      scheduler = Executors.newSingleThreadScheduledExecutor();
      scheduler.scheduleWithFixedDelay(this::tick, 0, 2, TimeUnit.SECONDS);
      return START_NOT_STICKY;
    } catch (Exception e) {
      session.error("Could not start GPS: " + e.getMessage());
      stopSelf();
      return START_NOT_STICKY;
    }
  }

  @Override
  public void onLocationChanged(Location location) {
    if (location == null || !location.hasAccuracy() || location.getAccuracy() <= 0) return;
    long age = System.currentTimeMillis() - location.getTime();
    if (age > 35000 || age < -10000) return;
    Location old = fix;
    if (old == null
        || location.getTime() - old.getTime() > 12000
        || location.getAccuracy() <= old.getAccuracy() + 20
        || System.currentTimeMillis() - old.getTime() > 15000) fix = new Location(location);
  }

  @Override
  public void onProviderDisabled(String provider) {}

  @Override
  public void onProviderEnabled(String provider) {}

  @Override
  public void onStatusChanged(String p, int s, Bundle b) {}

  private Notification notification(String status) {
    PendingIntent open =
        PendingIntent.getActivity(
            this,
            0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    return new Notification.Builder(this, CHANNEL)
        .setContentTitle("Pixelbound · GPS active")
        .setContentText(status)
        .setSmallIcon(android.R.drawable.ic_menu_mylocation)
        .setContentIntent(open)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build();
  }

  private void tick() {
    try {
      if (!active) return;
      if (!session.joined()) {
        main.post(this::stopSelf);
        return;
      }
      String base = session.base(), code = session.code(), token = session.token();
      JSONObject prior = session.state();
      int round = prior.optInt("role_epoch", 0);
      String path = "/rooms/" + code;
      Location l = fix;
      JSONObject result;
      if (!prior.optString("phase").equals("ending")
          && l != null
          && System.currentTimeMillis() - l.getTime() < 35000
          && (lastSentFix != l.getTime() || lastSentRound != round)) {
        JSONObject data = new JSONObject();
        data.put("lat", l.getLatitude());
        data.put("lon", l.getLongitude());
        data.put("accuracy", l.getAccuracy());
        data.put("captured_at", l.getTime());
        data.put("role_epoch", round);
        result = Api.call(base, "POST", path + "/location", token, data);
        lastSentFix = l.getTime();
        lastSentRound = round;
      } else result = Api.call(base, "GET", path + "/state", token, null);
      if (!active) return;
      session.save(token, result);
      if (!token.equals(session.token())) return;
      result = session.state();
      String phase = result.optString("phase");
      JSONObject event = result.optJSONObject("event");
      String eventId = event != null ? event.optString("id") : "";
      if (!lastEvent.isEmpty()
          && !eventId.equals(lastEvent)
          && event != null
          && (!phase.equals("lobby") || prior.optInt("round") != result.optInt("round"))) {
        PendingIntent open =
            PendingIntent.getActivity(
                this,
                2,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        notifications.notify(
            22,
            new Notification.Builder(this, ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Pixelbound")
                .setContentText(event.optString("text"))
                .setStyle(new Notification.BigTextStyle().bigText(event.optString("text")))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
      }
      PendingIntent details =
          PendingIntent.getActivity(
              this,
              3,
              new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
              PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
      JSONObject warning = result.optJSONObject("separation_warning");
      String warningKey = "separation-notified-" + code;
      if (warning == null) {
        if (session.p.contains(warningKey)) {
          notifications.cancel(SEPARATION);
          session.p.edit().remove(warningKey).apply();
        }
      } else if (session.p.getLong(warningKey, -1) != warning.optLong("order")
          && session.p.getLong("separation-seen-" + code, -1) != warning.optLong("order")) {
        long left = warning.optLong("deadline") - result.optLong("server_time");
        if (left > 0) {
          String body = "Return safely to within 20 m of your team leader to avoid elimination.";
          notifications.notify(SEPARATION, new Notification.Builder(this, ALERTS)
              .setSmallIcon(android.R.drawable.ic_dialog_alert)
              .setContentTitle(warning.optBoolean("final") ? "Final minute away from leader" : "Too far from team leader")
              .setContentText(body)
              .setStyle(new Notification.BigTextStyle().bigText(body))
              .setWhen(System.currentTimeMillis() + left)
              .setUsesChronometer(true).setChronometerCountDown(true)
              .setTimeoutAfter(left).setVisibility(Notification.VISIBILITY_PRIVATE)
              .setContentIntent(details).setAutoCancel(true).build());
          session.p.edit().putLong(warningKey, warning.optLong("order")).apply();
        }
      }
      JSONObject economy = result.optJSONObject("economy");
      org.json.JSONArray flags = economy == null ? null : economy.optJSONArray("movement_flags");
      if (flags != null && flags.length() > 0) {
        JSONObject flag = flags.getJSONObject(flags.length() - 1);
        String key = "movement-notification-" + code;
        if (result.optBoolean("host")
            && flag.optLong("time") > session.p.getLong(key, 0)) {
          notifications.notify(24, new Notification.Builder(this, ALERTS)
              .setSmallIcon(android.R.drawable.ic_dialog_info)
              .setContentTitle(flag.optBoolean("frozen") ? "Frozen warning" : "Movement review")
              .setContentText(flag.optString("text"))
              .setStyle(new Notification.BigTextStyle().bigText(flag.optString("text")))
              .setVisibility(Notification.VISIBILITY_PRIVATE)
              .setContentIntent(details).setAutoCancel(true).build());
          session.p.edit().putLong(key, flag.optLong("time")).apply();
        }
      }
      org.json.JSONArray reviews = result.optJSONArray("review_claims");
      if (reviews != null) {
        java.util.HashSet<String> pending = new java.util.HashSet<>();
        for (int i = 0; i < reviews.length(); i++)
          pending.add(reviews.getJSONObject(i).getString("id"));
        for (android.service.notification.StatusBarNotification n : notifications.getActiveNotifications())
          if (n.getId() == 23 && !pending.contains(n.getTag()))
            notifications.cancel(n.getTag(), 23);
        for (int i = 0; i < reviews.length(); i++) {
          JSONObject review = reviews.getJSONObject(i);
          String id = review.getString("id");
          if (session.p.getBoolean("notified" + id, false)) continue;
          session.p.edit().putBoolean("notified" + id, true).apply();
          if (!review.optBoolean("can_vote") || review.optInt("submitted_by") == result.optInt("team")) continue;
          notifications.notify(
              id,
              23,
              new Notification.Builder(this, ALERTS)
                  .setSmallIcon(android.R.drawable.ic_menu_camera)
                  .setContentTitle("Catch photo ready")
                  .setContentText("The first approval or rejection decides the catch.")
                  .setTimeoutAfter(
                      Math.max(1000, review.getLong("expires_at") - result.getLong("server_time")))
                  .setContentIntent(details)
                  .setAutoCancel(true)
                  .build());
        }
      }
      org.json.JSONArray alerts = result.optJSONArray("alerts"),
          oldAlerts = prior.optJSONArray("alerts");
      if (alerts != null)
        for (int index = oldAlerts == null ? 0 : oldAlerts.length();
            index < alerts.length();
            index++) {
          String text = alerts.getJSONObject(index).getString("text");
          notifications.notify(
              100 + index,
              new Notification.Builder(this, ALERTS)
                  .setSmallIcon(android.R.drawable.ic_dialog_alert)
                  .setContentTitle("Player status")
                  .setContentIntent(details)
                  .setContentText(text)
                  .setStyle(new Notification.BigTextStyle().bigText(text))
                  .setAutoCancel(true)
                  .build());
        }
      lastEvent = eventId;
      String myRole = result.optString("role");
      boolean runner = myRole.equals("runner") || myRole.equals("hider");
      String role = result.optString("mode").equals("hide") ? "hider" : "runner";
      String status =
          phase.equals("lobby")
              ? "Lobby " + code + " · waiting"
              : phase.equals("ending")
                  ? "Game ended · reviewing photos"
                  : phase.equals("head_start")
                      ? (runner ? "Grace period — no catches" : "Seeker — wait for grace")
                      : runner ? "You are the " + role : "You are a seeker";
      notifications.notify(21, notification(status));
      if ("finished".equals(phase)
          || "cancelled".equals(phase)
          || myRole.equals("eliminated")
          || myRole.equals("survived")) main.post(this::stopSelf);
    } catch (Exception e) {
      if (!active) return;
      session.error(e.getMessage());
      notifications.notify(21, notification("Server may be starting · retrying"));
      if (e instanceof Api.Failure
          && (((Api.Failure) e).status == 401 || ((Api.Failure) e).status == 404))
        main.post(this::stopSelf);
    }
  }

  @Override
  public void onDestroy() {
    active = false;
    running = false;
    if (scheduler != null) scheduler.shutdownNow();
    if (manager != null)
      try {
        manager.removeUpdates(this);
      } catch (Exception ignored) {
      }
    if (wake != null && wake.isHeld()) wake.release();
    notifications.cancel(SEPARATION);
    stopForeground(STOP_FOREGROUND_REMOVE);
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
