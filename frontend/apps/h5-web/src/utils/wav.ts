/**
 * 面试语音作答：把浏览器录音转为 DeepSeek ASR 可接受的 WAV
 * （16-bit PCM、单声道、16 kHz；官方限制 ≤8MiB、≤120 秒）。
 */

export const WAV_SAMPLE_RATE = 16000;
export const MAX_AUDIO_SECONDS = 120;

/** 将 [-1, 1] 的浮点采样编码为 16-bit PCM 单声道 WAV（44 字节 RIFF 头 + data）。 */
export function encodeWavPcm16(samples: Float32Array, sampleRate: number): ArrayBuffer {
  const dataSize = samples.length * 2;
  const buffer = new ArrayBuffer(44 + dataSize);
  const view = new DataView(buffer);
  const writeAscii = (offset: number, text: string): void => {
    for (let i = 0; i < text.length; i += 1) {
      view.setUint8(offset + i, text.charCodeAt(i));
    }
  };
  writeAscii(0, 'RIFF');
  view.setUint32(4, 36 + dataSize, true);
  writeAscii(8, 'WAVE');
  writeAscii(12, 'fmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeAscii(36, 'data');
  view.setUint32(40, dataSize, true);
  let offset = 44;
  for (let i = 0; i < samples.length; i += 1) {
    const clamped = Math.max(-1, Math.min(1, samples[i] ?? 0));
    const value = clamped < 0 ? clamped * 0x8000 : clamped * 0x7fff;
    view.setInt16(offset, Math.round(value), true);
    offset += 2;
  }
  return buffer;
}

/** 把 MediaRecorder 录出的音频（webm 等）解码、重采样为 16 kHz 单声道并编码为 WAV（最长 120 秒）。 */
export async function convertBlobToWav16k(blob: Blob): Promise<Blob> {
  const AudioCtx =
    window.AudioContext ||
    (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
  if (!AudioCtx || typeof OfflineAudioContext === 'undefined') {
    throw new Error('当前浏览器不支持音频转码');
  }
  const ctx = new AudioCtx();
  let decoded: AudioBuffer;
  try {
    decoded = await ctx.decodeAudioData(await blob.arrayBuffer());
  } finally {
    void ctx.close().catch(() => undefined);
  }
  if (!decoded || decoded.length <= 0) {
    throw new Error('录音为空');
  }
  const seconds = Math.min(decoded.duration, MAX_AUDIO_SECONDS);
  if (!(seconds > 0)) {
    throw new Error('录音为空');
  }
  const frames = Math.max(1, Math.ceil(seconds * WAV_SAMPLE_RATE));
  const offline = new OfflineAudioContext(1, frames, WAV_SAMPLE_RATE);
  const source = offline.createBufferSource();
  source.buffer = decoded;
  source.connect(offline.destination);
  source.start(0, 0, seconds);
  const rendered = await offline.startRendering();
  const wav = encodeWavPcm16(rendered.getChannelData(0), WAV_SAMPLE_RATE);
  return new Blob([wav], { type: 'audio/wav' });
}
