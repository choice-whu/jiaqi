package me.choicelab.jiaqi;

import java.io.IOException;
import java.time.*;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class DailyQuota {
  private final JdbcTemplate db;
  private final Environment env;

  DailyQuota(JdbcTemplate db, Environment env) {
    this.db = db;
    this.env = env;
  }

  // Reserve before each outgoing request, including retries. Never store queries or keys.
  interface Meter {
    void reserve(String name) throws IOException;
  }

  static final ThreadLocal<Meter> meter = new ThreadLocal<>();

  void take(String provider, int fallback) throws IOException {
    if (meter.get() != null) meter.get().reserve(provider);
    int limit = env.getProperty(provider + "_DAILY_LIMIT", Integer.class, fallback);
    if (limit < 1) throw new IOException("provider disabled");
    String day = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
    if (db.queryForObject(
            "select count(*) from provider_usage where provider=? and usage_day=?",
            Integer.class,
            provider,
            day)
        == 0) {
      try {
        db.update(
            "insert into provider_usage(provider,usage_day,consumed) values(?,?,0)", provider, day);
      } catch (DuplicateKeyException race) {
        // Another request created today's row. All contenders reserve below.
      }
    }
    if (!increment(provider, day, limit)) throw new IOException("daily limit");
  }

  private boolean increment(String provider, String day, int limit) {
    return db.update(
            "update provider_usage set consumed=consumed+1 where provider=? and usage_day=? and"
                + " consumed<?",
            provider,
            day,
            limit)
        == 1;
  }
}
