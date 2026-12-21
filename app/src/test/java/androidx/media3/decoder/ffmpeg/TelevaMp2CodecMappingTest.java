package androidx.media3.decoder.ffmpeg;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.media3.common.MimeTypes;
import org.junit.Test;

public final class TelevaMp2CodecMappingTest {
  @Test public void onlyLayerTwoGetsTheSoftwareDecoder() {
    assertEquals("mp2", FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG_L2));
    assertNull(FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG_L1));
    assertNull(FfmpegLibrary.getCodecName(MimeTypes.AUDIO_MPEG));
    assertNull(FfmpegLibrary.getCodecName(MimeTypes.AUDIO_AAC));
    assertNull(FfmpegLibrary.getCodecName(MimeTypes.AUDIO_AC3));
    assertNull(FfmpegLibrary.getCodecName(MimeTypes.VIDEO_H264));
  }
}