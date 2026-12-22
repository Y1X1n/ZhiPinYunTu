import { onBeforeUnmount, ref, type Ref } from 'vue';

export const WAV_SAMPLE_RATE = 16000;
export const MAX_AUDIO_SECONDS = 120;

export interface WavRecordingResult {
  blob: Blob;
  durationMs: number;
  sampleRate: number;
  autoStopped: boolean;
}

export interface UseWavRecorderOptions {
  maxSeconds?: number;
  onComplete?: (result: WavRecordingResult) => void;
  onError?: (error: Error) => void;
}

/** 将 [-1, 1] 浮点单声道采样编码为 16-bit PCM WAV（44 字节 RIFF 头）。 */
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

/** 线性插值重采样到 16kHz 单声道。 */
export function resampleLinear(input: Float32Array, inputRate: number, outputRate = WAV_SAMPLE_RATE): Float32Array {
  if (input.length === 0 || inputRate <= 0 || outputRate <= 0) return new Float32Array(0);
  if (inputRate === outputRate) return input;
  const outputLength = Math.max(1, Math.floor((input.length * outputRate) / inputRate));
  const out = new Float32Array(outputLength);
  const ratio = inputRate / outputRate;
  for (let i = 0; i < outputLength; i += 1) {
    const pos = i * ratio;
    const left = Math.floor(pos);
    const right = Math.min(left + 1, input.length - 1);
    const frac = pos - left;
    const lVal = input[left] ?? 0;
    const rVal = input[right] ?? lVal;
    out[i] = lVal + (rVal - lVal) * frac;
  }
  return out;
}

function mergeChunks(chunks: Float32Array[], totalFrames: number): Float32Array {
  const merged = new Float32Array(totalFrames);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.length;
  }
  return merged;
}

interface ActiveCapture {
  stream: MediaStream;
  context: AudioContext;
  source: MediaStreamAudioSourceNode;
  processor: ScriptProcessorNode;
  gain: GainNode;
  chunks: Float32Array[];
  totalFrames: number;
  inputSampleRate: number;
  startedAt: number;
  timerId: number | null;
  stopping: boolean;
  autoStopped: boolean;
}

function micErrorMessage(err: unknown): string {
  const obj = err as { name?: string; message?: string } | null;
  const name = obj?.name ?? '';
  if (name === 'NotAllowedError' || name === 'SecurityError') {
    return '麦克风权限被拒绝：请在浏览器设置中允许麦克风权限后重试，或直接使用文字提问';
  }
  if (name === 'NotFoundError' || name === 'DevicesNotFoundError') {
    return '未检测到可用麦克风设备：请检查录音设备连接，或直接使用文字提问';
  }
  const detail = err instanceof Error ? err.message : '';
  return detail ? `无法启动麦克风录音：${detail}` : '无法启动麦克风录音，请检查浏览器权限或改用文字输入';
}

export function useWavRecorder(options: UseWavRecorderOptions = {}): {
  isRecording: Ref<boolean>;
  elapsedSeconds: Ref<number>;
  startRecording: () => Promise<void>;
  stopRecording: () => Promise<void>;
  cancelRecording: () => Promise<void>;
} {
  const maxSeconds = options.maxSeconds ?? MAX_AUDIO_SECONDS;
  const isRecording = ref(false);
  const elapsedSeconds = ref(0);
  let active: ActiveCapture | null = null;

  function cleanupCapture(capture: ActiveCapture): void {
    if (capture.timerId !== null) {
      window.clearInterval(capture.timerId);
      capture.timerId = null;
    }
    capture.processor.onaudioprocess = null;
    try {
      capture.source.disconnect();
      capture.processor.disconnect();
      capture.gain.disconnect();
    } catch {
      // 已断开的节点忽略
    }
    capture.stream.getTracks().forEach((track) => track.stop());
  }

  async function finalizeCapture(capture: ActiveCapture, autoStopped: boolean): Promise<WavRecordingResult> {
    const chunks = capture.chunks;
    const totalFrames = capture.totalFrames;
    const inputRate = capture.inputSampleRate || capture.context.sampleRate;
    cleanupCapture(capture);
    if (capture.context.state !== 'closed') {
      await capture.context.close().catch(() => undefined);
    }
    const merged = mergeChunks(chunks, totalFrames);
    if (merged.length === 0) {
      throw new Error('未采集到有效语音，请靠近麦克风重试或改用文字输入');
    }
    const targetMaxFrames = Math.floor(WAV_SAMPLE_RATE * maxSeconds);
    const resampled = resampleLinear(merged, inputRate, WAV_SAMPLE_RATE);
    const finalSamples = resampled.length > targetMaxFrames ? resampled.slice(0, targetMaxFrames) : resampled;
    const wavBuffer = encodeWavPcm16(finalSamples, WAV_SAMPLE_RATE);
    const durationMs = Math.round((finalSamples.length / WAV_SAMPLE_RATE) * 1000);
    return {
      blob: new Blob([wavBuffer], { type: 'audio/wav' }),
      durationMs,
      sampleRate: WAV_SAMPLE_RATE,
      autoStopped,
    };
  }

  async function stopRecordingInternal(autoStopped: boolean): Promise<void> {
    const capture = active;
    if (!capture || capture.stopping) return;
    capture.stopping = true;
    active = null;
    isRecording.value = false;
    try {
      const result = await finalizeCapture(capture, autoStopped);
      elapsedSeconds.value = Math.min(maxSeconds, result.durationMs / 1000);
      options.onComplete?.(result);
    } catch (err) {
      options.onError?.(err instanceof Error ? err : new Error('录音编码失败，请重试'));
    }
  }

  async function startRecording(): Promise<void> {
    if (active) return;
    if (typeof navigator === 'undefined' || !navigator.mediaDevices?.getUserMedia) {
      throw new Error('当前浏览器不支持麦克风录音（需安全上下文与 mediaDevices 支持），请使用文字输入');
    }
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) {
      throw new Error('当前浏览器不支持 Web Audio 录音编码，请使用文字输入');
    }

    let stream: MediaStream | null = null;
    let context: AudioContext | null = null;
    try {
      stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          channelCount: 1,
          echoCancellation: true,
          noiseSuppression: true,
        },
        video: false,
      });
      context = new AudioCtx();
      if (context.state === 'suspended') {
        await context.resume().catch(() => undefined);
      }
      const source = context.createMediaStreamSource(stream);
      const processor = context.createScriptProcessor(4096, 1, 1);
      const gain = context.createGain();
      gain.gain.value = 0;

      const capture: ActiveCapture = {
        stream,
        context,
        source,
        processor,
        gain,
        chunks: [],
        totalFrames: 0,
        inputSampleRate: context.sampleRate,
        startedAt: performance.now(),
        timerId: null,
        stopping: false,
        autoStopped: false,
      };

      processor.onaudioprocess = (event: AudioProcessingEvent) => {
        if (capture.stopping) return;
        const channel = event.inputBuffer.getChannelData(0);
        capture.chunks.push(new Float32Array(channel));
        capture.totalFrames += channel.length;
      };

      source.connect(processor);
      processor.connect(gain);
      gain.connect(context.destination);

      capture.timerId = window.setInterval(() => {
        if (capture.stopping) return;
        const elapsed = (performance.now() - capture.startedAt) / 1000;
        elapsedSeconds.value = Math.min(maxSeconds, Math.floor(elapsed * 10) / 10);
        if (elapsed >= maxSeconds) {
          void stopRecordingInternal(true);
        }
      }, 200);

      active = capture;
      elapsedSeconds.value = 0;
      isRecording.value = true;
    } catch (err) {
      if (stream) stream.getTracks().forEach((track) => track.stop());
      if (context && context.state !== 'closed') await context.close().catch(() => undefined);
      isRecording.value = false;
      throw new Error(micErrorMessage(err));
    }
  }

  async function stopRecording(): Promise<void> {
    await stopRecordingInternal(false);
  }

  async function cancelRecording(): Promise<void> {
    const capture = active;
    if (!capture) return;
    capture.stopping = true;
    active = null;
    isRecording.value = false;
    cleanupCapture(capture);
    if (capture.context.state !== 'closed') {
      await capture.context.close().catch(() => undefined);
    }
    elapsedSeconds.value = 0;
  }

  onBeforeUnmount(() => {
    void cancelRecording();
  });

  return {
    isRecording,
    elapsedSeconds,
    startRecording,
    stopRecording,
    cancelRecording,
  };
}
