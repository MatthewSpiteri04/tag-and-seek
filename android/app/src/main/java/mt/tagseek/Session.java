package mt.tagseek;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

final class Session {
  final SharedPreferences p;
  private static final Object LOCK = new Object();

  // Only game metadata is persisted; catch photos are fetched on demand.
  Session(Context c) {
    p = c.getSharedPreferences("session", Context.MODE_PRIVATE);
  }

  String base() {
    return p.getString("base", Api.DEFAULT_BASE);
  }

  String code() {
    return p.getString("code", "");
  }

  String token() {
    return p.getString("token", "");
  }

  boolean joined() {
    return !code().isEmpty() && !token().isEmpty();
  }

  JSONObject state() {
    synchronized (LOCK) {
      try {
        return new JSONObject(p.getString("state", "{}"));
      } catch (Exception e) {
        return new JSONObject();
      }
    }
  }

  private String cacheState(String token, JSONObject s) {
    return s.toString();
  }

  void connect(String base, JSONObject response) throws Exception {
    synchronized (LOCK) {
      JSONObject s = response.getJSONObject("state");
      String t = response.getString("token");
      p.edit()
          .putString("base", base)
          .putString("code", s.getString("code"))
          .putString("token", t)
          .putString("state", cacheState(t, s))
          .putLong("lastSuccess", System.currentTimeMillis())
          .putString("error", "")
          .apply();
    }
  }

  void saveBase(String base) {
    p.edit().putString("base", base).apply();
  }

  void clear() {
    synchronized (LOCK) {
      String base = base();
      p.edit().clear().putString("base", base).apply();
    }
  }

  void error(String msg) {
    p.edit().putString("error", msg == null ? "Network error" : msg).apply();
  }

  String error() {
    return p.getString("error", "");
  }

  long lastSuccess() {
    return p.getLong("lastSuccess", 0);
  }

  void save(String expectedToken, JSONObject s) {
    synchronized (LOCK) {
      if (!token().equals(expectedToken) || !s.optString("code").equals(code())) return;
      JSONObject prior = state();
      if (s.optLong("server_time", 0) < prior.optLong("server_time", 0)
          || s.optLong("notice_order") < prior.optLong("notice_order")) return;
      p.edit()
          .putString("state", cacheState(expectedToken, s))
          .putString("error", "")
          .putLong("lastSuccess", System.currentTimeMillis())
          .apply();
    }
  }
}
