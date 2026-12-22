package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;
import static me.choicelab.jiaqi.Trips.str;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.*;
import java.util.*;

// Retrieve only explicit preferences or positively rated stops the owner chose to remember.
// The trip query is only embedded transiently. Only consented preference rows are indexed.
final class PreferenceRecall {
  record Match(
      String type, String source, String placeRef, int weight, String agreedAt, String retrieval) {}

  static Set<String> terms(String text) {
    var set = new HashSet<String>();
    for (int i = 1; i < text.length(); i++) set.add(text.substring(i - 1, i + 1));
    return set;
  }

  static List<Match> retrieve(List<ObjectNode> rows, JsonNode brief, OffsetDateTime clock) {
    return retrieve(rows, brief, clock, null);
  }

  static List<Match> retrieve(
      List<ObjectNode> rows, JsonNode brief, OffsetDateTime clock, LocalEmbeddings model) {
    String query =
        brief.path("area").asText()
            + brief.path("note").asText()
            + String.join("", strings(brief.path("preferences")));
    float[] topic = model == null ? null : model.encode(query);
    var tokens = terms(query);
    var candidates = new ArrayList<Match>();
    for (var row : rows) {
      String text = row.path("content").asText();
      long age = Math.max(0, Duration.between(time(row.path("agreedAt").asText()), clock).toDays());
      var hits = terms(text);
      hits.retainAll(tokens);
      boolean feedback = row.hasNonNull("sourceId");
      if (feedback && age > 180) continue;
      float[] vector = null;
      if (model != null && row.hasNonNull("vectorData"))
        vector = LocalEmbeddings.unpack(str(row, "vectorData"));
      boolean exact =
          TYPES.stream()
              .anyMatch(t -> text.equals(t) || text.equals("喜欢" + t) || text.equals("偏好" + t));
      String inferred = vector == null || exact ? "" : model.category(vector);
      int similarity =
          vector == null
              ? 0
              : (int) Math.round(Math.max(0, LocalEmbeddings.dot(topic, vector) - .35) * 40);
      for (var type : TYPES) {
        if (!text.equals(type)
            && !text.equals("喜欢" + type)
            && !text.equals("偏好" + type)
            && !type.equals(inferred)) continue;
        if (query.contains("不要" + type)
            || query.contains("不想" + type)
            || strings(brief.path("exclude")).contains(type)) continue;
        int weight =
            (int)
                Math.round(
                    ((feedback ? 35 : 55) + Math.min(3, hits.size()) * 10 + similarity)
                        * Math.pow(0.5, age / 90.0));
        if (weight > 0)
          candidates.add(
              new Match(
                  type,
                  feedback ? "FEEDBACK" : "OWNER",
                  row.path("stopKey").asText(""),
                  weight,
                  row.path("agreedAt").asText(),
                  vector == null ? "LEXICAL" : "BGE"));
      }
    }
    var byType = new LinkedHashMap<String, Match>();
    candidates.stream()
        .sorted(Comparator.comparingInt(Match::weight).reversed().thenComparing(Match::type))
        .forEach(m -> byType.putIfAbsent(m.type(), m));
    return byType.values().stream().limit(4).toList();
  }

  static Set<String> avoid(List<ObjectNode> rows) {
    Set<String> result = new TreeSet<>(), seen = new HashSet<>();
    for (var row : rows) {
      if (row.hasNonNull("sourceId")) continue;
      String content = str(row, "content");
      for (String type : TYPES) {
        if (seen.contains(type)) continue;
        if (content.equals("尽量避开" + type)) {
          result.add(type);
          seen.add(type);
        } else if (content.equals(type)
            || content.equals("喜欢" + type)
            || content.equals("偏好" + type)) seen.add(type);
      }
    }
    return result;
  }

  static boolean positive(String text) {
    return !text.matches("(?s).*(避开|不|没|无|拒绝|避免|讨厌|排斥|别去|她|他|对象|对方|伴侣|朋友|过敏|禁止|厌恶|不要|反感|忌).*");
  }

  static void load(Store db, String user, ObjectNode x, LocalEmbeddings embeddings) {
    var rows =
        db.rows(
            "select p.tag,p.content,p.source_id,p.agreed_at,cast(p.agreed_at as varchar) as"
                + " version_stamp,f.stop_key,e.vector_data from jq_preference p left join"
                + " jq_feedback f on f.id=p.source_id left join jq_outing o on o.id=f.outing_id"
                + " left join jq_preference_embedding e on e.owner_id=p.owner_id and e.tag=p.tag"
                + " and e.model_version=? where p.owner_id=? and (p.source_id is null or"
                + " o.owner_id=?) order by p.agreed_at desc,p.tag limit 100",
            LocalEmbeddings.VERSION,
            user,
            user);
    PersonalDefaults.apply(x, rows);
    rows.removeIf(row -> PersonalDefaults.TAGS.contains(str(row, "tag")));
    var avoided = avoid(rows);
    x.set("memoryAvoid", JSON.valueToTree(avoided));
    rows.removeIf(row -> !positive(str(row, "content")));
    LocalEmbeddings model = embeddings.active() ? embeddings : null;
    if (!rows.isEmpty() && model == null) throw new IllegalStateException("MEMORY_UNAVAILABLE");
    if (model != null) {
      var fresh = new ArrayList<ObjectNode>();
      try {
        for (var row : rows) {
          if (row.hasNonNull("vectorData")) {
            try {
              LocalEmbeddings.unpack(str(row, "vectorData"));
              continue;
            } catch (IllegalArgumentException corrupt) {
            }
          }
          row.put("vectorData", LocalEmbeddings.pack(model.encode(str(row, "content"))));
          fresh.add(row);
        }
      } catch (IllegalStateException failed) {
        throw new IllegalStateException("MEMORY_UNAVAILABLE", failed);
      }
      if (!fresh.isEmpty())
        db.tx.executeWithoutResult(
            tx -> {
              // Never hold a row lock during inference. Serialize with edits, account deletion and
              // consent changes.
              if (db.rows("select id from jq_owner where id=? for update", user).isEmpty()
                  || db.count(
                          "select count(*) from jq_consent where owner_id=? and scope='memory' and"
                              + " allowed=true",
                          user)
                      != 1) return;
              for (var row : fresh) {
                String tag = str(row, "tag");
                if (db.count(
                        "select count(*) from jq_preference where owner_id=? and tag=? and"
                            + " cast(agreed_at as varchar)=? and content=?",
                        user,
                        tag,
                        str(row, "versionStamp"),
                        str(row, "content"))
                    != 1) continue;
                db.update(
                    "delete from jq_preference_embedding where owner_id=? and tag=?", user, tag);
                db.update(
                    "insert into jq_preference_embedding(owner_id,tag,model_version,vector_data)"
                        + " values(?,?,?,?)",
                    user,
                    tag,
                    LocalEmbeddings.VERSION,
                    str(row, "vectorData"));
              }
            });
    }
    List<Match> matches = retrieve(rows, brief(x), now(), model);
    matches = matches.stream().filter(m -> !avoided.contains(m.type())).toList();
    x.set("memoryMatches", JSON.valueToTree(matches));
    x.set("memory", JSON.valueToTree(matches.stream().map(Match::type).toList()));
  }
}
