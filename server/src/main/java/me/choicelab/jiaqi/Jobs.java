package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Planner.*;

import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
    "'${JIAQI_ROLE:all}' != 'api'")
class Jobs {
  private static final Logger log = LoggerFactory.getLogger(Jobs.class);
  static final long DAY = 86400000L;
  private final JdbcTemplate db;

  Jobs(JdbcTemplate db) {
    this.db = db;
  }

  @Scheduled(fixedDelay = 3600000)
  void cleanup() {
    long now = System.currentTimeMillis();
    db.update("delete from outings where created<?", now - 30 * DAY);
    db.update("update outings set share_key=null,expires=null where expires<?", now);
  }
}
