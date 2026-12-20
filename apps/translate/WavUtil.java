package dev.kayce.watch.translate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Encodes raw 16-bit mono PCM audio into standard RIFF/WAVE containers. */
final class WavUtil {
  private static final Pattern RATE_PATTERN = Pattern.compile("rate=(\\d+)");

  private WavUtil() {}

  static byte[] pcm16MonoToWav(byte[] pcmData, int sampleRate) {
    int channels = 1;
    int bitsPerSample = 16;
    int byteRate = sampleRate * channels * (bitsPerSample / 8);
    int blockAlign = channels * (bitsPerSample / 8);
    int dataSize = pcmData.length;
    int chunkSize = 36 + dataSize;

    ByteBuffer header = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
    header.put("RIFF".getBytes(StandardCharsets.US_ASCII));
    header.putInt(chunkSize);
    header.put("WAVE".getBytes(StandardCharsets.US_ASCII));
    header.put("fmt ".getBytes(StandardCharsets.US_ASCII));
    header.putInt(16); // PCM subchunk size
    header.putShort((short) 1); // PCM format
    header.putShort((short) channels);
    header.putInt(sampleRate);
    header.putInt(byteRate);
    header.putShort((short) blockAlign);
    header.putShort((short) bitsPerSample);
    header.put("data".getBytes(StandardCharsets.US_ASCII));
    header.putInt(dataSize);
    header.put(pcmData);
    return header.array();
  }

  /** Returns WAV bytes directly if already RIFF/WAVE, otherwise wraps raw L16 PCM as WAV. */
  static byte[] ensureWav(byte[] audioBytes, String mimeType) {
    if (audioBytes.length >= 4
        && audioBytes[0] == 'R'
        && audioBytes[1] == 'I'
        && audioBytes[2] == 'F'
        && audioBytes[3] == 'F') {
      return audioBytes;
    }
    int sampleRate = 24000;
    if (mimeType != null) {
      Matcher matcher = RATE_PATTERN.matcher(mimeType.toLowerCase(Locale.US));
      if (matcher.find()) {
        try {
          sampleRate = Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
          // Fall back to default 24000 Hz.
        }
      }
    }
    return pcm16MonoToWav(audioBytes, sampleRate);
  }
}
