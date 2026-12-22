package me.choicelab.jiaqi;

import static me.choicelab.jiaqi.Catalog.*;
import static me.choicelab.jiaqi.Store.*;
import static me.choicelab.jiaqi.TripAgent.*;

import ai.onnxruntime.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
final class LocalEmbeddings {
  static final String VERSION = "bge-small-zh-v1.5-q8-75c43b0:1";
  static final String MODEL = "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc";
  static final String VOCAB = "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26";
  private final OrtSession session;
  private final JsonNode vocab;
  private final Map<String, float[]> anchors = new TreeMap<>();

  static byte[] verified(Path file, String hash) throws Exception {
    byte[] bytes = Files.readAllBytes(file);
    if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(hash))
      throw new IllegalStateException("BGE file checksum mismatch");
    return bytes;
  }

  LocalEmbeddings(Tools tools) throws Exception {
    if (tools.setting("BGE_DIR").isEmpty()) {
      session = null;
      vocab = null;
      return;
    }
    var dir = Path.of(tools.setting("BGE_DIR"));
    vocab = JSON.readTree(verified(dir.resolve("tokenizer.json"), VOCAB)).at("/model/vocab");
    try (var opt = new OrtSession.SessionOptions()) {
      opt.setIntraOpNumThreads(2);
      opt.setInterOpNumThreads(1);
      session =
          OrtEnvironment.getEnvironment()
              .createSession(verified(dir.resolve("model_quantized.onnx"), MODEL), opt);
    }
    Map.of(
            "咖啡",
            "我喜欢在咖啡馆喝咖啡聊天",
            "书店",
            "我喜欢逛书店读书看小说",
            "美食",
            "我喜欢在餐厅吃美食尝小吃",
            "散步",
            "我喜欢在公园散步沿江走路",
            "拍照",
            "我喜欢拍照摄影打卡",
            "看展",
            "我喜欢在博物馆和美术馆看展览")
        .forEach((type, text) -> anchors.put(type, encode(text)));
  }

  boolean active() {
    return session != null;
  }

  @jakarta.annotation.PreDestroy
  void close() throws OrtException {
    if (active()) session.close();
  }

  // Chinese BERT basic tokenization followed by longest-prefix WordPiece.
  static long[] tokenize(String text, JsonNode vocab) {
    var ids = new ArrayList<Long>();
    ids.add(vocab.get("[CLS]").asLong());
    String normalized =
        Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}|\\p{C}", "");
    var m =
        java.util.regex.Pattern.compile("\\p{IsHan}|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+|\\S")
            .matcher(normalized);
    while (m.find() && ids.size() < 127) {
      var token = m.group();
      int mark = ids.size();
      for (int start = 0; start < token.length(); ) {
        int end = token.length();
        JsonNode piece = null;
        if (end <= 100)
          for (; end > start; end--) {
            piece = vocab.get((start == 0 ? "" : "##") + token.substring(start, end));
            if (piece != null) break;
          }
        if (piece == null) {
          ids.subList(mark, ids.size()).clear();
          ids.add(vocab.get("[UNK]").asLong());
          break;
        }
        ids.add(piece.asLong());
        start = end;
      }
    }
    long[] result = new long[Math.min(128, ids.size() + 1)];
    for (int i = 0; i < result.length - 1; i++) result[i] = ids.get(i);
    result[result.length - 1] = vocab.get("[SEP]").asLong();
    return result;
  }

  float[] encode(String text) {
    var env = OrtEnvironment.getEnvironment();
    long[] ids = tokenize(text, vocab), mask = new long[ids.length];
    Arrays.fill(mask, 1);
    try (var tokens = OnnxTensor.createTensor(env, new long[][] {ids});
        var attention = OnnxTensor.createTensor(env, new long[][] {mask});
        var type = OnnxTensor.createTensor(env, new long[1][ids.length]);
        var output =
            session.run(
                Map.of("input_ids", tokens, "attention_mask", attention, "token_type_ids", type))) {
      float[] cls = ((float[][][]) output.get(0).getValue())[0][0];
      double norm = Math.sqrt(dot(cls, cls));
      if (!(norm > 0) || !Double.isFinite(norm) || cls.length != 512)
        throw new IllegalStateException("Unexpected BGE output");
      for (int i = 0; i < cls.length; i++) cls[i] /= norm;
      return cls;
    } catch (OrtException e) {
      throw new IllegalStateException("Cannot encode preference", e);
    }
  }

  static double dot(float[] a, float[] b) {
    double sum = 0;
    for (int i = 0; i < a.length; i++) sum += a[i] * b[i];
    return sum;
  }

  String category(float[] embedding) {
    String best = "";
    double top = -1, next = -1;
    for (var e : anchors.entrySet()) {
      double score = dot(e.getValue(), embedding);
      if (score > top) {
        next = top;
        top = score;
        best = e.getKey();
      } else next = Math.max(next, score);
    }
    return top >= .55 && top - next >= .045 ? best : "";
  }

  static String pack(float[] a) {
    var buf = ByteBuffer.allocate(512 * 4);
    buf.asFloatBuffer().put(a);
    return Base64.getEncoder().encodeToString(buf.array());
  }

  static float[] unpack(String value) {
    var data = Base64.getDecoder().decode(value);
    if (data.length != 2048) throw new IllegalArgumentException("Invalid vector length");
    var vector = new float[512];
    ByteBuffer.wrap(data).asFloatBuffer().get(vector);
    if (!(Math.abs(dot(vector, vector) - 1) < .001))
      throw new IllegalArgumentException("Invalid vector norm");
    return vector;
  }
}
