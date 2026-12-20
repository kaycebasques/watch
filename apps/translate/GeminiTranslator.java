package dev.kayce.watch.translate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Translates English speech WAV audio into verbatim Brazilian Portuguese speech via Gemini REST
 * APIs:
 * 1. gemini-3.5-flash-lite: English audio -> verbatim Brazilian Portuguese text.
 * 2. gemini-3.8-flash-lite-tts: Brazilian Portuguese text -> pt-BR WAV audio.
 */
final class GeminiTranslator {
  private static final String BASE_URL =
      "https://generativelanguage.googleapis.com/v1beta/models/";
  private static final String TRANSLATE_MODEL = "gemini-3.5-flash-lite";
  private static final String TTS_MODEL = "gemini-3.8-flash-lite-tts";
  private static final String TTS_VOICE = "Kore";

  private static final int CONNECT_TIMEOUT_MS = 15000;
  private static final int READ_TIMEOUT_MS = 30000;

  interface ProgressListener {
    void onStatus(String status);
  }

  static final class Result {
    final String portugueseText;
    final byte[] wavAudio;

    Result(String portugueseText, byte[] wavAudio) {
      this.portugueseText = portugueseText;
      this.wavAudio = wavAudio;
    }
  }

  private final String apiKey;

  GeminiTranslator(String apiKey) {
    this.apiKey = apiKey;
  }

  Result translateEnglishAudioToBrazilianPortuguese(
      byte[] englishWavAudio, ProgressListener listener) throws IOException {
    if (apiKey == null || apiKey.trim().isEmpty()) {
      throw new IOException("Missing GEMINI_API_KEY (configure in .bazelrc.user)");
    }

    if (listener != null) {
      listener.onStatus("Translating...");
    }
    String portugueseText = translateAudioToText(englishWavAudio);
    if (portugueseText.isEmpty()) {
      throw new IOException("No speech detected");
    }

    if (Thread.currentThread().isInterrupted()) {
      throw new IOException("Cancelled");
    }

    if (listener != null) {
      listener.onStatus("Generating audio...");
    }
    byte[] portugueseWav = synthesizeBrazilianPortuguese(portugueseText);
    return new Result(portugueseText, portugueseWav);
  }

  private String translateAudioToText(byte[] englishWavAudio) throws IOException {
    try {
      String audioBase64 = Base64.getEncoder().encodeToString(englishWavAudio);

      JSONObject systemInstruction =
          new JSONObject()
              .put(
                  "parts",
                  new JSONArray()
                      .put(
                          new JSONObject()
                              .put(
                                  "text",
                                  "You are a verbatim speech translator. Listen to the English"
                                      + " audio and output ONLY the natural Brazilian Portuguese"
                                      + " translation of the exact word or phrase spoken. No"
                                      + " quotes, no explanations, no extra words. If there is no"
                                      + " intelligible speech, output an empty string.")));

      JSONObject audioPart =
          new JSONObject()
              .put(
                  "inlineData",
                  new JSONObject().put("mimeType", "audio/wav").put("data", audioBase64));
      JSONObject promptPart =
          new JSONObject()
              .put("text", "Translate this English audio into Brazilian Portuguese verbatim.");

      JSONObject request =
          new JSONObject()
              .put("systemInstruction", systemInstruction)
              .put(
                  "contents",
                  new JSONArray()
                      .put(
                          new JSONObject()
                              .put("parts", new JSONArray().put(audioPart).put(promptPart))))
              .put("generationConfig", new JSONObject().put("temperature", 0.1));

      JSONObject response = postGenerateContent(TRANSLATE_MODEL, request);
      JSONArray parts = extractFirstCandidateParts(response);
      StringBuilder text = new StringBuilder();
      for (int i = 0; i < parts.length(); i++) {
        JSONObject part = parts.getJSONObject(i);
        if (part.has("text")) {
          text.append(part.getString("text"));
        }
      }
      return text.toString().trim();
    } catch (JSONException e) {
      throw new IOException("Invalid translation JSON response: " + e.getMessage(), e);
    }
  }

  private byte[] synthesizeBrazilianPortuguese(String portugueseText) throws IOException {
    try {
      JSONObject speechConfig =
          new JSONObject()
              .put("languageCode", "pt-BR")
              .put(
                  "voiceConfig",
                  new JSONObject()
                      .put("prebuiltVoiceConfig", new JSONObject().put("voiceName", TTS_VOICE)));

      JSONObject generationConfig =
          new JSONObject()
              .put("responseModalities", new JSONArray().put("AUDIO"))
              .put("speechConfig", speechConfig);

      JSONObject request =
          new JSONObject()
              .put(
                  "contents",
                  new JSONArray()
                      .put(
                          new JSONObject()
                              .put(
                                  "parts",
                                  new JSONArray()
                                      .put(new JSONObject().put("text", portugueseText)))))
              .put("generationConfig", generationConfig);

      JSONObject response = postGenerateContent(TTS_MODEL, request);
      JSONArray parts = extractFirstCandidateParts(response);
      for (int i = 0; i < parts.length(); i++) {
        JSONObject part = parts.getJSONObject(i);
        if (part.has("inlineData")) {
          JSONObject inlineData = part.getJSONObject("inlineData");
          String mimeType = inlineData.optString("mimeType", "audio/wav");
          String data = inlineData.getString("data");
          byte[] rawAudio = Base64.getDecoder().decode(data);
          return WavUtil.ensureWav(rawAudio, mimeType);
        }
      }
      throw new IOException("No audio returned by Gemini TTS");
    } catch (JSONException e) {
      throw new IOException("Invalid TTS JSON response: " + e.getMessage(), e);
    }
  }

  private JSONObject postGenerateContent(String model, JSONObject payload)
      throws IOException, JSONException {
    URL url = new URL(BASE_URL + model + ":generateContent");
    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
    try {
      conn.setRequestMethod("POST");
      conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
      conn.setReadTimeout(READ_TIMEOUT_MS);
      conn.setDoOutput(true);
      conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      conn.setRequestProperty("x-goog-api-key", apiKey);

      byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
      conn.setFixedLengthStreamingMode(body.length);
      try (OutputStream out = conn.getOutputStream()) {
        out.write(body);
      }

      int status = conn.getResponseCode();
      InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
      String responseBody = stream != null ? readAllUtf8(stream) : "";

      if (status < 200 || status >= 300) {
        String message = extractErrorMessage(responseBody);
        throw new IOException("HTTP " + status + (message.isEmpty() ? "" : ": " + message));
      }
      return new JSONObject(responseBody);
    } finally {
      conn.disconnect();
    }
  }

  private static JSONArray extractFirstCandidateParts(JSONObject response)
      throws IOException, JSONException {
    JSONArray candidates = response.optJSONArray("candidates");
    if (candidates == null || candidates.length() == 0) {
      throw new IOException("Empty Gemini response");
    }
    JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
    if (content == null) {
      throw new IOException("Missing content in Gemini response");
    }
    JSONArray parts = content.optJSONArray("parts");
    if (parts == null || parts.length() == 0) {
      throw new IOException("Missing parts in Gemini response");
    }
    return parts;
  }

  private static String extractErrorMessage(String body) {
    if (body == null || body.isEmpty()) {
      return "";
    }
    try {
      JSONObject json = new JSONObject(body);
      JSONObject error = json.optJSONObject("error");
      if (error != null) {
        return error.optString("message", "");
      }
    } catch (JSONException ignored) {
      // Fall back to truncated raw response body.
    }
    return body.length() > 140 ? body.substring(0, 140) : body;
  }

  private static String readAllUtf8(InputStream in) throws IOException {
    try (InputStream input = in;
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buf = new byte[8192];
      int n;
      while ((n = input.read(buf)) != -1) {
        out.write(buf, 0, n);
      }
      return out.toString(StandardCharsets.UTF_8.name());
    }
  }
}
