package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.Trips.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.http.ResponseCookie;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;

@Service
class Identity {
  final Store db;
  final Guard guard;
  final Tools tools;

  Identity(Store db, Guard guard, Tools tools) {
    this.db = db;
    this.guard = guard;
    this.tools = tools;
  }

  boolean mail() {
    if (resendConfigured())
      return !tools.setting("RESEND_API_KEY").isBlank()
          && tools.setting("MAIL_FROM").matches("[^@\\s<>]+@[^@\\s<>]+[.][^@\\s<>]+");
    return !tools.setting("SMTP_HOST").isBlank() && !tools.setting("SMTP_FROM").isBlank();
  }

  private boolean resendConfigured() {
    return !tools.setting("RESEND_API_KEY").isBlank() || !tools.setting("MAIL_FROM").isBlank();
  }

  void sendVerification(String cid, String email, String code) {
    String subject = "佳期个人账号验证", message = "验证码 " + code + "，10 分钟内有效，请勿转发。";
    if (resendConfigured()) {
      try {
        var response =
            tools.call(
                "https://api.resend.com/emails",
                Map.of(
                    "Authorization", "Bearer " + tools.setting("RESEND_API_KEY"),
                    "Idempotency-Key", "jiaqi/" + cid),
                obj(
                    "from",
                    tools.setting("MAIL_FROM"),
                    "to",
                    List.of(email),
                    "subject",
                    subject,
                    "text",
                    message));
        if (response.path("id").asText("").isBlank()) throw new java.io.IOException();
        return;
      } catch (Exception e) {
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        throw new Problem(503, "DELIVERY", "邮件发送失败");
      }
    }
    sendSmtp(email, subject, message);
  }

  String issue(HttpServletResponse res, String owner, boolean verified) {
    String token = guard.token();
    String digest = hash(token);
    if (owner != null)
      db.update(
          "insert into jq_session values(?,?,?,?)",
          digest,
          owner,
          now().plusDays(30),
          verified ? now() : null);
    res.addHeader(
        "Set-Cookie",
        ResponseCookie.from(guard.secure ? "__Host-jiaqi" : "jiaqi", token)
            .httpOnly(true)
            .secure(guard.secure)
            .sameSite("Strict")
            .path("/")
            .maxAge(owner == null ? 0 : 2592000)
            .build()
            .toString());
    return digest;
  }

  ObjectNode user(String digest, boolean lock) {
    if (digest == null) throw new Problem(401, "EXPIRED", "会话已过期");
    var rows =
        db.rows(
            "select o.*,s.verified_at from jq_owner o join jq_session s on s.owner_id=o.id where"
                + " s.digest=? and s.expires_at>current_timestamp"
                + (lock ? " for update" : ""),
            digest);
    if (rows.isEmpty()) throw new Problem(401, "EXPIRED", "会话已过期，请重新登录");
    return rows.getFirst();
  }

  ObjectNode config(String digest, HttpServletResponse res) {
    ObjectNode u;
    try {
      u = user(digest, false);
    } catch (Problem e) {
      String uid = id();
      db.update("insert into jq_owner(id) values(?)", uid);
      String next = issue(res, uid, false);
      u = user(next, false);
      if (digest != null && db.count("select count(*) from outings where owner_id=?", digest) > 0) {
        db.update("update outings set owner_id=? where owner_id=?", next, digest);
      }
    }
    return obj(
        "apiVersion",
        2,
        "ownerId",
        oid(u),
        "email",
        str(u, "email"),
        "serverTime",
        now(),
        "city",
        "武汉",
        "zone",
        WH.getId(),
        "areas",
        Catalog.ALL.stream().map(Catalog.Place::area).distinct().toList(),
        "modes",
        List.of("WALK", "TRANSIT"),
        "maxDays",
        14,
        "maxStops",
        6,
        "providers",
        tools.agentCapabilities(),
        "semanticMemory",
        !tools.setting("BGE_DIR").isBlank(),
        "mapProvider",
        tools.agentCapabilities().get("map") ? "AMAP" : "OFF",
        "searchProvider",
        tools.searchProvider(),
        "modelProvider",
        tools.deepSeek() ? "DEEPSEEK" : "OFF",
        "requiredProviders",
        List.of("model", "map", "web"),
        "mail",
        mail(),
        "consents",
        consents(oid(u)));
  }

  ObjectNode consents(String user) {
    var c = obj("memory", false, "backgroundReview", false);
    for (var row : db.rows("select * from jq_consent where owner_id=?", user))
      c.put(str(row, "scope"), row.path("allowed").asBoolean());
    return c;
  }

  void change(String user, ObjectNode body) {
    var keys = body.fieldNames();
    while (keys.hasNext()) {
      String k = keys.next();
      check(
          Set.of("model", "map", "weather", "web", "memory", "backgroundReview").contains(k)
              && body.get(k).isBoolean(),
          "授权范围无效");
      db.update("delete from jq_consent where owner_id=? and scope=?", user, k);
      db.update(
          "insert into jq_consent(owner_id,scope,allowed) values(?,?,?)",
          user,
          k,
          body.get(k).asBoolean());
      if (k.equals("memory") && !body.get(k).asBoolean())
        db.update("delete from jq_preference_embedding where owner_id=?", user);
      if (k.equals("backgroundReview") && !body.get(k).asBoolean())
        db.update(
            "update jq_reminder set state='CANCELLED' where kind='REVIEW' and plan_id in(select"
                + " active_plan_id from jq_outing where owner_id=?)",
            user);
    }
    invalidate(user);
  }

  void invalidate(String user) {
    db.update("update jq_owner set consent_revision=consent_revision+1 where id=?", user);
    for (var o : db.rows("select id from jq_outing where owner_id=? for update", user))
      db.stale(oid(o));
  }

  ObjectNode challenge(String digest, ObjectNode body) {
    if (!mail()) throw new Problem(503, "MAIL_DISABLED", "未配置邮件投递");
    String email = required(body, "email", 254).toLowerCase(Locale.ROOT);
    check(email.matches("[a-z0-9._+%-]+@[a-z0-9.-]+[.][a-z]{2,}"), "请检查邮箱");
    if (db.count(
            "select count(*) from jq_challenge where (email=? or session_digest=?) and"
                + " expires_at>current_timestamp",
            email,
            digest)
        >= 3) throw new Problem(429, "RATE", "验证码请求过多");
    String cid = id(),
        code =
            String.format(Locale.ROOT, "%06d", new java.security.SecureRandom().nextInt(1000000));
    db.update(
        "insert into jq_challenge(id,session_digest,email,digest,expires_at) values(?,?,?,?,?)",
        cid,
        digest,
        email,
        hash(cid + code),
        now().plusMinutes(10));
    sendVerification(cid, email, code);
    return obj("challengeId", cid);
  }

  private void sendSmtp(String email, String subject, String message) {
    var smtp = new JavaMailSenderImpl();
    smtp.setHost(tools.setting("SMTP_HOST"));
    smtp.setPort(
        Integer.parseInt(
            tools.setting("SMTP_PORT").isEmpty() ? "587" : tools.setting("SMTP_PORT")));
    var props = smtp.getJavaMailProperties();
    for (String k : List.of("timeout", "connectiontimeout", "writetimeout"))
      props.put("mail.smtp." + k, "6000");
    props.put("mail.smtp.starttls.enable", "true");
    props.put("mail.smtp.starttls.required", "true");
    props.put("mail.smtp.ssl.checkserveridentity", "true");
    if (!tools.setting("SMTP_USER").isBlank()) {
      props.put("mail.smtp.auth", "true");
      smtp.setUsername(tools.setting("SMTP_USER"));
      smtp.setPassword(tools.setting("SMTP_PASSWORD"));
    }
    var msg = new SimpleMailMessage();
    msg.setFrom(tools.setting("SMTP_FROM"));
    msg.setTo(email);
    msg.setSubject(subject);
    msg.setText(message);
    try {
      smtp.send(msg);
    } catch (MailException e) {
      throw new Problem(503, "DELIVERY", "邮件发送失败");
    }
  }

  ObjectNode verify(String digest, ObjectNode u, ObjectNode b, HttpServletResponse res) {
    String cid = required(b, "challengeId", 36);
    var c =
        db.one(
            "select * from jq_challenge where id=? and session_digest=? and"
                + " expires_at>current_timestamp and attempts<5 for update",
            cid,
            digest);
    if (!hash(cid + required(b, "code", 6)).equals(str(c, "digest"))) {
      db.update("update jq_challenge set attempts=attempts+1 where id=?", cid);
      return obj("invalidCode", true);
    }
    String email = str(c, "email"), target = oid(u);
    var found = db.rows("select id from jq_owner where email=? for update", email);
    boolean bind = b.path("bindGuest").asBoolean();
    check(!u.hasNonNull("email") || email.equals(str(u, "email")), "请先退出原账号");
    if (found.isEmpty()) {
      if (bind) db.update("update jq_owner set email=? where id=?", email, target);
      else {
        target = id();
        db.update("insert into jq_owner(id,email) values(?,?)", target, email);
      }
    } else {
      target = oid(found.getFirst());
      if (bind && !target.equals(oid(u))) {
        invalidate(oid(u));
        db.update("update jq_outing set owner_id=? where owner_id=?", target, oid(u));
        db.update("update jq_wish set owner_id=? where owner_id=?", target, oid(u));
        db.update("delete from jq_idempotency where owner_id=?", oid(u));
      }
    }
    db.update("delete from jq_session where digest=?", digest);
    issue(res, target, true);
    return obj("ownerId", target);
  }
}
